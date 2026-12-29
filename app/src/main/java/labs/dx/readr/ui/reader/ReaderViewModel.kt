package labs.dx.readr.ui.reader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import labs.dx.core.domain.model.CloudVoicePreferences
import labs.dx.core.domain.model.PdfPageLayoutDebugInfo
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.model.ReadingPosition
import labs.dx.core.domain.repository.NarrationController
import labs.dx.core.domain.repository.OpenPdfResult
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.core.domain.repository.StorageRepository
import labs.dx.core.domain.repository.StorageResult
import labs.dx.core.domain.usecase.ObserveReadingProgressUseCase
import labs.dx.core.domain.usecase.OpenPdfDocumentUseCase
import labs.dx.core.domain.usecase.SaveReadingProgressUseCase
import labs.dx.core.domain.usecase.UpdatePdfHistoryCoverUseCase
import labs.dx.readr.ai.AskEngine
import labs.dx.readr.ai.AskModelStore
import labs.dx.readr.ai.OnDeviceSummarizer
import labs.dx.readr.onboarding.OnboardingRepository
import labs.dx.readr.playback.NarrationSessionManager
import labs.dx.tts.engine.PhononTtsEngine
import labs.dx.tts.engine.PocketTtsEngine
import labs.dx.tts.engine.TtsFeatures

@HiltViewModel
class ReaderViewModel @Inject constructor(
    app: Application,
    savedStateHandle: SavedStateHandle,
    private val storageRepository: StorageRepository,
    private val openPdfDocument: OpenPdfDocumentUseCase,
    private val observeReadingProgress: ObserveReadingProgressUseCase,
    private val saveReadingProgress: SaveReadingProgressUseCase,
    private val updatePdfHistoryCover: UpdatePdfHistoryCoverUseCase,
    private val narrationController: NarrationController,
    private val onboardingRepository: OnboardingRepository,
    private val summarizer: OnDeviceSummarizer,
    private val askModelStore: AskModelStore,
    private val phononTtsEngine: PhononTtsEngine,
    private val pocketTtsEngine: PocketTtsEngine,
    private val narrationManager: NarrationSessionManager
) : AndroidViewModel(app) {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val pageBitmapCache = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount + 1023) / 1024
        }
    }

    private var totalWordCountJob: Job? = null
    private var openDocumentJob: Job? = null
    private var readerClosed = false
    private var session: PdfDocumentSession? = null
    private var askEngine: AskEngine? = null
    private var assistantDownloadJob: Job? = null
    private var assistantAnswerJob: Job? = null
    private val assistantMutex = Mutex()
    private val assistantCleanupExecutor = Executors.newSingleThreadExecutor()
    private val assistantHistory = ArrayDeque<Pair<String, String>>()
    private val preparedNarrationSource: NarrationSource get() = narrationManager.source.value
    private val bookPreferences = BookPreferencesStore(app)
    private val annotationStore = AnnotationStore(app)
    /** Narration settings are saved to the book only after the book's own have been applied. */
    private var bookSettingsApplied = false
    private val documentUri: String = checkNotNull(savedStateHandle["uri"])
    init {
        val assistantPrefs = app.getSharedPreferences("reader_assistant", 0)
        _uiState.value = _uiState.value.copy(
            assistantTemperature = assistantPrefs.getFloat("temperature", 0.35f),
            assistantMaxTokens = assistantPrefs.getInt("max_tokens", 256),
            assistantTopK = assistantPrefs.getInt("top_k", 40),
            assistantStyle = assistantPrefs.getString("style", "Explain clearly") ?: "Explain clearly",
            phononTtsModelStatus = narrationController.phononTtsModelStatus.value,
            phononTtsVoices = narrationController.phononTtsVoices.value,
            pocketDownloadedSpeakerIds = PocketTtsEngine.Speakers
                .filter { pocketTtsEngine.isSpeakerSampleAvailable(it.id) }
                .mapTo(mutableSetOf()) { it.id }
        )
        narrationController.phononTtsModelStatus.onEach { status ->
            _uiState.value = _uiState.value.copy(phononTtsModelStatus = status)
        }.launchIn(viewModelScope)
        narrationController.phononTtsVoices.onEach { voices ->
            _uiState.value = _uiState.value.copy(phononTtsVoices = voices)
        }.launchIn(viewModelScope)
        // Ask now uses Qwen3.5 4B from Google Play; drop models imported for the old MediaPipe guide.
        File(app.filesDir, "reader-assistant.task").delete()
        assistantPrefs.edit().remove("has_model").remove("model_name").apply()
        _uiState.value = _uiState.value.copy(
            assistantModelName = AskModelStore.DisplayName,
            assistantUnsupportedReason = askModelStore.unsupportedReason(),
            assistantModelInstalled = askModelStore.isInstalled
        )
        initialize()
    }

    fun initialize() {
        if (openDocumentJob?.isActive == true) return
        openDocumentJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            when (val permission = storageRepository.persistReadPermission(documentUri)) {
                is StorageResult.Failure -> {
                    _uiState.value = _uiState.value.copy(isLoading = false, error = permission.error)
                    return@launch
                }
                is StorageResult.Success -> Unit
            }

            val document = when (val result = storageRepository.describeDocument(documentUri)) {
                is StorageResult.Success -> result.value
                is StorageResult.Failure -> {
                    _uiState.value = _uiState.value.copy(isLoading = false, error = result.error)
                    return@launch
                }
            }

            val reusingNarratedBook = narrationManager.document?.documentId == document.documentId
            val book = bookPreferences.load(document.documentId)
            _uiState.value = _uiState.value.copy(display = book.display)
            when (val openResult = narrationManager.openBook(document) { openPdfDocument(document) }) {
                is OpenPdfResult.Failure -> {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        document = document,
                        error = openResult.error
                    )
                }
                is OpenPdfResult.Success -> {
                    session = openResult.session
                    if (!reusingNarratedBook) {
                        val narration = book.narration ?: narrationController.settings.value
                        openResult.session.setResearchPaperMode(narration.researchPaperMode)
                        openResult.session.setExcludePageFurniture(narration.excludePageFurniture)
                        openResult.session.setOcrEnabled(narration.ocrMode)
                    }
                    openResult.session.ocrPageInProgress
                        .onEach { page -> _uiState.value = _uiState.value.copy(ocrPage = page) }
                        .launchIn(viewModelScope)
                    openResult.session.requestPageAnalysis(pageIndex = 0, urgent = true)
                    openResult.session.prefetchPageAnalysis(anchorPageIndex = 0)
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        document = document,
                        documentInfo = openResult.session.documentInfo,
                        narrationInitializing = openResult.session.documentInfo.hasExtractableText
                    )
                    observeProgress(document.documentId)
                    loadAnnotations(document.documentId)
                    if (openResult.session.documentInfo.hasExtractableText) {
                        bindTotalWordCount(openResult.session)
                        when (val ttsResult = narrationController.initialize()) {
                            is labs.dx.core.domain.repository.TtsInitializationResult.Failure -> {
                                _uiState.value = _uiState.value.copy(error = ttsResult.error)
                            }
                            is labs.dx.core.domain.repository.TtsInitializationResult.Success -> {
                                val firstLocalVoice = ttsResult.voices.firstOrNull { !it.requiresNetwork && it.isInstalled }
                                // The book's saved settings, or the defaults for new books; while
                                // this book is already being narrated, keep what is playing.
                                val baseSettings = TtsFeatures.sanitize(
                                    when {
                                        reusingNarratedBook -> narrationController.settings.value
                                        book.narration != null -> book.narration
                                        else -> narrationController.settings.value.copy(
                                            cloudVoice = onboardingRepository.voicePreferences.value
                                        )
                                    }
                                )
                                val normalizedSettings = if (
                                    !baseSettings.useCloudTts &&
                                    baseSettings.voiceName == null &&
                                    firstLocalVoice != null
                                ) {
                                    baseSettings.copy(
                                        voiceName = firstLocalVoice.voiceName,
                                        localeTag = firstLocalVoice.localeTag
                                    )
                                } else {
                                    baseSettings
                                }
                                narrationController.updateSettings(normalizedSettings)
                                _uiState.value = _uiState.value.copy(
                                    voices = ttsResult.voices,
                                    settings = normalizedSettings
                                )
                            }
                        }
                    }
                    bindPlaybackState()
                    bookSettingsApplied = true
                    saveBookSettings()
                    narrationController.settings.onEach { saveBookSettings() }.launchIn(viewModelScope)
                    _uiState.value = _uiState.value.copy(narrationInitializing = false)
                    saveDocumentCover(document.documentId, openResult.session)
                }
            }
        }
    }

    suspend fun loadPageInfo(pageIndex: Int): PdfPageInfo? = try {
        session?.getPageInfo(pageIndex)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun loadPageLayoutDebugInfo(pageIndex: Int): PdfPageLayoutDebugInfo? {
        return session?.getPageLayoutDebugInfo(pageIndex)
    }

    suspend fun loadPageBitmap(pageIndex: Int, widthPx: Int): Bitmap? {
        val activeSession = session ?: return null
        val effectiveWidth = widthPx.coerceIn(480, 1600)
        val cacheKey = "$pageIndex-$effectiveWidth"
        pageBitmapCache.get(cacheKey)?.let { return it }
        // Pages that only flash past during a fast fling leave (and cancel) before this ends,
        // so they never take the renderer away from the page the scroll stops on.
        delay(80)
        activeSession.prefetchPageAnalysis(anchorPageIndex = pageIndex)
        // Rendering belongs to the visible page so it stops queuing work when the page leaves.
        val bitmap = try {
            activeSession.renderPage(pageIndex, effectiveWidth)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("ReadrReader", "Couldn't render page $pageIndex", error)
            return null
        }
        if (session !== activeSession) return null
        pageBitmapCache.put(cacheKey, bitmap)
        return bitmap
    }

    suspend fun loadWords(pageIndex: Int): List<PdfWord> {
        return session?.getWordsForPage(pageIndex).orEmpty()
    }

    private val _search = MutableStateFlow(DocumentSearch())
    /** Search through the document's text; in OCR mode scanned pages are recognised as it goes. */
    val search: StateFlow<DocumentSearch> = _search.asStateFlow()
    private var searchJob: Job? = null

    fun search(query: String) {
        searchJob?.cancel()
        val activeSession = session
        if (!isSearchable(query) || activeSession == null) {
            _search.value = DocumentSearch(query = query)
            return
        }
        searchJob = viewModelScope.launch(Dispatchers.Default) {
            // Let typing settle before walking the pages.
            delay(SearchDebounceMs)
            val pageCount = activeSession.documentInfo.pageCount
            var result = DocumentSearch(query = query, searching = true, pageCount = pageCount)
            _search.value = result
            val hits = ArrayList<SearchHit>()
            var pagesWithoutText = 0
            var truncated = false
            var lastPublished = 0L
            for (page in 0 until pageCount) {
                val words = try {
                    activeSession.getWordsForPage(page)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                if (words.isEmpty()) pagesWithoutText++
                val before = hits.size
                for (range in findMatches(words, query)) {
                    if (hits.size >= MaxSearchHits) {
                        truncated = true
                        break
                    }
                    hits += searchHit(page, words, range)
                }
                // Publish new matches straight away, progress at most every 100 ms.
                val now = System.currentTimeMillis()
                if (hits.size != before || now - lastPublished > 100) {
                    lastPublished = now
                    result = result.copy(hits = hits.toList(), pagesSearched = page + 1, pagesWithoutText = pagesWithoutText)
                    _search.value = result
                }
                if (truncated) break
            }
            _search.value = result.copy(
                hits = hits.toList(),
                searching = false,
                pagesSearched = pageCount,
                pagesWithoutText = pagesWithoutText,
                truncated = truncated
            )
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _search.value = DocumentSearch()
    }

    /** The text changed under the search (OCR or furniture settings): search again. */
    private fun refreshSearch() {
        val query = _search.value.query
        if (isSearchable(query)) search(query) else _search.value = DocumentSearch(query = query)
    }

    fun onPlayPauseTapped() {
        viewModelScope.launch {
            val restoredDocumentPlayback = prepareDocumentNarrationIfNeeded()
            if (restoredDocumentPlayback) {
                narrationController.play(_uiState.value.savedWordIndex)
                return@launch
            }
            when (val playbackState = _uiState.value.playbackState) {
                is PlaybackState.Playing -> narrationController.pause()
                is PlaybackState.Preparing -> narrationController.stop()
                is PlaybackState.Paused -> narrationController.resume()
                is PlaybackState.Stopped -> narrationController.play(_uiState.value.savedWordIndex)
                is PlaybackState.Completed -> narrationController.play(0)
                else -> narrationController.play(_uiState.value.savedWordIndex)
            }
        }
    }

    fun onStopTapped() {
        viewModelScope.launch {
            narrationController.stop()
            _uiState.value = _uiState.value.copy(auxiliaryNarration = null)
        }
    }

    fun onAuxiliaryPlayPauseTapped() {
        viewModelScope.launch {
            if (_uiState.value.auxiliaryNarration == null) return@launch
            when (_uiState.value.playbackState) {
                PlaybackState.Preparing -> narrationController.stop()
                is PlaybackState.Playing -> narrationController.pause()
                is PlaybackState.Paused -> narrationController.resume()
                else -> Unit
            }
        }
    }

    fun onSeekSentence(direction: Int) {
        seekByBoundary(direction, useParagraphs = false)
    }

    fun onSeekParagraph(direction: Int) {
        seekByBoundary(direction, useParagraphs = true)
    }

    fun onWordDoubleTapped(pageIndex: Int, normalizedTapX: Float, normalizedTapY: Float) {
        viewModelScope.launch {
            prepareDocumentNarrationIfNeeded()
            val pageInfo = session?.getPageInfo(pageIndex) ?: return@launch
            val pdfX = normalizedTapX * pageInfo.widthPoints
            val pdfY = normalizedTapY * pageInfo.heightPoints
            val word = session?.findWordAt(pageIndex, pdfX, pdfY) ?: return@launch
            session?.requestPageAnalysis(pageIndex = word.pageIndex, urgent = true, resetQueue = true)
            session?.prefetchPageAnalysis(anchorPageIndex = word.pageIndex)
            narrationController.interruptAndPlayFromWord(word.globalWordIndex)
        }
    }

    fun onListenFromPage(pageIndex: Int) {
        viewModelScope.launch {
            val activeSession = session ?: return@launch
            val word = activeSession.getWordsForPage(pageIndex).firstOrNull()
            if (word == null) {
                _uiState.value = _uiState.value.copy(
                    error = ReaderError.Unknown(
                        if (_uiState.value.settings.ocrMode) "No text was found on this page."
                        else "This page has no readable text. Turn on OCR mode in Reading options to recognise scanned pages."
                    )
                )
                return@launch
            }
            _uiState.value = _uiState.value.copy(error = null)
            prepareDocumentNarrationIfNeeded()
            narrationController.interruptAndPlayFromWord(word.globalWordIndex)
        }
    }

    fun updateDisplay(transform: (ReaderDisplaySettings) -> ReaderDisplaySettings) {
        val updated = transform(_uiState.value.display).let {
            it.copy(zoom = it.zoom.coerceIn(ReaderDisplaySettings.MinZoom, ReaderDisplaySettings.MaxZoom))
        }
        if (updated == _uiState.value.display) return
        _uiState.value = _uiState.value.copy(display = updated)
        saveBookSettings()
    }

    private fun currentBookSettings(): BookSettings = BookSettings(
        display = _uiState.value.display,
        narration = narrationController.settings.value.takeIf { bookSettingsApplied }
            ?: bookPreferences.load(_uiState.value.document?.documentId.orEmpty()).narration,
    )

    private fun saveBookSettings() {
        val documentId = _uiState.value.document?.documentId ?: return
        if (!bookSettingsApplied) return
        bookPreferences.save(documentId, currentBookSettings())
    }

    /** Makes this book's settings the starting point for books opened for the first time. */
    fun saveSettingsAsDefault() {
        bookPreferences.saveDefaults(currentBookSettings().copy(display = _uiState.value.display.copy(zoom = 1f)))
    }

    /** Replaces this book's settings with the defaults. */
    fun resetSettingsToDefault() {
        val defaults = bookPreferences.defaults()
        _uiState.value = _uiState.value.copy(display = defaults.display)
        val narration = defaults.narration
        viewModelScope.launch {
            if (narration != null) {
                val current = narrationController.settings.value
                val layoutChanged = narration.researchPaperMode != current.researchPaperMode ||
                    narration.excludePageFurniture != current.excludePageFurniture ||
                    narration.ocrMode != current.ocrMode
                if (layoutChanged) {
                    // Reading order changes, so the position in it starts over (as when toggled).
                    prepareDocumentNarrationIfNeeded()
                    narrationController.stop()
                    session?.setResearchPaperMode(narration.researchPaperMode)
                    session?.setExcludePageFurniture(narration.excludePageFurniture)
                    session?.setOcrEnabled(narration.ocrMode)
                    session?.let(::bindTotalWordCount)
                }
                narrationController.updateSettings(narration)
                _uiState.value = _uiState.value.copy(settings = narrationController.settings.value)
            }
            saveBookSettings()
        }
    }

    private fun loadAnnotations(documentId: String) {
        viewModelScope.launch {
            val saved = annotationStore.load(documentId)
            _uiState.value = _uiState.value.copy(annotations = saved.sortedWith(compareBy({ it.pageIndex }, { it.rects.firstOrNull()?.top ?: 0f })))
        }
    }

    fun addAnnotation(selection: PageSelection, note: String = "", color: HighlightColor = _uiState.value.highlightColor) {
        if (selection.words.isEmpty()) return
        val annotation = ReaderAnnotation(
            id = java.util.UUID.randomUUID().toString(),
            pageIndex = selection.pageIndex,
            text = selection.text,
            rects = selection.words.lineRects(),
            color = color,
            note = note.trim(),
            createdAtMillis = System.currentTimeMillis(),
        )
        saveAnnotations(_uiState.value.annotations + annotation)
    }

    fun updateAnnotation(id: String, color: HighlightColor, note: String) {
        saveAnnotations(_uiState.value.annotations.map { if (it.id == id) it.copy(color = color, note = note.trim()) else it })
        _uiState.value = _uiState.value.copy(highlightColor = color)
    }

    fun deleteAnnotation(id: String) {
        saveAnnotations(_uiState.value.annotations.filterNot { it.id == id })
    }

    private fun saveAnnotations(annotations: List<ReaderAnnotation>) {
        val sorted = annotations.sortedWith(compareBy({ it.pageIndex }, { it.rects.firstOrNull()?.top ?: 0f }))
        _uiState.value = _uiState.value.copy(annotations = sorted)
        val documentId = _uiState.value.document?.documentId ?: return
        viewModelScope.launch { annotationStore.save(documentId, sorted) }
    }

    /**
     * Moves the listening position to [fraction] of the document, from the progress bar. While
     * narrating it continues from there; otherwise that becomes where Play starts. Returns the
     * page of the new position through [onPage] so the reader can show it.
     */
    fun seekToFraction(fraction: Float, onPage: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val total = _uiState.value.totalWordCount?.takeIf { it > 0 } ?: return@launch
            val documentId = _uiState.value.document?.documentId ?: return@launch
            val target = (fraction.coerceIn(0f, 1f) * (total - 1)).roundToInt()
            prepareDocumentNarrationIfNeeded()
            val word = session?.getWordByGlobalIndex(target) ?: return@launch
            onPage(word.pageIndex)
            val playback = _uiState.value.playbackState
            val narrating = _uiState.value.auxiliaryNarration == null &&
                (playback is PlaybackState.Playing || playback == PlaybackState.Preparing)
            if (narrating) {
                narrationManager.playFromWord(word.globalWordIndex)
                return@launch
            }
            // A paused utterance would resume where it was, so let Play start fresh from here.
            if (playback is PlaybackState.Paused || playback == PlaybackState.Completed) narrationController.stop()
            _uiState.value = _uiState.value.copy(savedWordIndex = word.globalWordIndex, savedPageIndex = word.pageIndex)
            saveReadingProgress(
                ReadingPosition(
                    documentId = documentId,
                    globalWordIndex = word.globalWordIndex,
                    pageIndex = word.pageIndex,
                    sentenceIndex = word.sentenceIndex,
                    paragraphIndex = word.paragraphIndex,
                    updatedAtEpochMillis = System.currentTimeMillis()
                )
            )
        }
    }

    fun onListenFromWord(globalWordIndex: Int) {
        viewModelScope.launch {
            prepareDocumentNarrationIfNeeded()
            narrationManager.playFromWord(globalWordIndex)
        }
    }

    fun updateSpeechRate(rate: Float) {
        viewModelScope.launch {
            narrationController.updateSettings(_uiState.value.settings.copy(speechRate = rate))
            _uiState.value = _uiState.value.copy(settings = narrationController.settings.value)
        }
    }

    fun updateVoice(voiceName: String) {
        viewModelScope.launch {
            val voice = _uiState.value.voices.firstOrNull { it.voiceName == voiceName } ?: return@launch
            narrationController.updateSettings(
                _uiState.value.settings.copy(
                    voiceName = voice.voiceName,
                    localeTag = voice.localeTag
                )
            )
        }
    }

    fun updatePocketSpeaker(speakerId: String) {
        viewModelScope.launch {
            val updatedSettings = _uiState.value.settings.copy(pocketSpeakerId = speakerId)
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(
                settings = narrationController.settings.value,
                pocketDownloadedSpeakerIds = PocketTtsEngine.Speakers
                    .filter { pocketTtsEngine.isSpeakerSampleAvailable(it.id) }
                    .mapTo(mutableSetOf()) { it.id }
            )
        }
    }

    fun updatePocketLanguage(languageId: String) {
        viewModelScope.launch {
            val updatedSettings = _uiState.value.settings.copy(pocketLanguage = languageId)
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(settings = narrationController.settings.value)
        }
    }

    fun retryPocketTtsModelInstall() {
        viewModelScope.launch { narrationController.retryPocketTtsModelInstall() }
    }

    fun retryPhononTtsModelInstall() {
        viewModelScope.launch {
            narrationController.retryPhononTtsModelInstall()
            _uiState.value = _uiState.value.copy(
                settings = narrationController.settings.value,
                voices = narrationController.availableVoices.value
            )
        }
    }

    fun importPhononModel(uri: Uri) {
        viewModelScope.launch {
            val import = phononTtsEngine.importModelTree(uri)
            if (import.isSuccess) {
                narrationController.initialize()
                _uiState.value = _uiState.value.copy(
                    voices = narrationController.availableVoices.value,
                    phononTtsVoices = narrationController.phononTtsVoices.value
                )
            }
        }
    }

    fun updatePhononSpeaker(speaker: String) {
        viewModelScope.launch {
            val settings = _uiState.value.settings.copy(phononSpeaker = speaker)
            narrationController.updateSettings(settings)
            _uiState.value = _uiState.value.copy(settings = narrationController.settings.value)
        }
    }

    fun updateCloudTts(enabled: Boolean) {
        viewModelScope.launch {
            val updatedSettings = _uiState.value.settings.copy(
                useCloudTts = enabled,
                storyMode = enabled && _uiState.value.settings.storyMode,
                voiceName = null,
                localeTag = null
            )
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(settings = updatedSettings)
        }
    }

    fun updateCloudVoice(voice: CloudVoicePreferences) {
        viewModelScope.launch {
            narrationController.updateSettings(_uiState.value.settings.copy(cloudVoice = voice))
            _uiState.value = _uiState.value.copy(settings = narrationController.settings.value)
            if (narrationController.settings.value.cloudVoice == voice) {
                onboardingRepository.complete(voice)
            }
        }
    }

    fun updateResearchPaperMode(enabled: Boolean) {
        viewModelScope.launch {
            prepareDocumentNarrationIfNeeded()
            session?.setResearchPaperMode(enabled)
            val updatedSettings = _uiState.value.settings.copy(researchPaperMode = enabled)
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(
                settings = updatedSettings,
                savedWordIndex = 0,
                currentHighlight = null,
                playbackState = PlaybackState.Stopped(0)
            )
            narrationController.stop()
            session?.requestPageAnalysis(pageIndex = 0, urgent = enabled, resetQueue = enabled)
            refreshSearch()
        }
    }

    fun updateOcrMode(enabled: Boolean) {
        viewModelScope.launch {
            prepareDocumentNarrationIfNeeded()
            narrationController.stop()
            session?.setOcrEnabled(enabled)
            val updatedSettings = _uiState.value.settings.copy(ocrMode = enabled)
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(
                settings = updatedSettings,
                savedWordIndex = 0,
                currentHighlight = null,
                playbackState = PlaybackState.Stopped(0),
                // The number of readable words changes; count again.
                totalWordCount = null
            )
            session?.let(::bindTotalWordCount)
            refreshSearch()
        }
    }

    fun updateExcludePageFurniture(enabled: Boolean) {
        viewModelScope.launch {
            prepareDocumentNarrationIfNeeded()
            session?.setExcludePageFurniture(enabled)
            narrationController.stop()
            val updatedSettings = _uiState.value.settings.copy(excludePageFurniture = enabled)
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(
                settings = updatedSettings,
                savedWordIndex = 0,
                currentHighlight = null,
                playbackState = PlaybackState.Stopped(0)
            )
            refreshSearch()
        }
    }

    fun updateStoryMode(enabled: Boolean) {
        viewModelScope.launch {
            val updatedSettings = _uiState.value.settings.copy(
                storyMode = enabled,
                useCloudTts = if (enabled) true else _uiState.value.settings.useCloudTts,
                voiceName = if (enabled) null else _uiState.value.settings.voiceName,
                localeTag = if (enabled) null else _uiState.value.settings.localeTag
            )
            narrationController.updateSettings(updatedSettings)
            _uiState.value = _uiState.value.copy(settings = updatedSettings)
        }
    }

    /** Checks once whether this phone can summarize on device, for the Summary panel. */
    fun checkSummarySupport() {
        if (_uiState.value.summarySupported != null) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(summarySupported = summarizer.isSupported())
        }
    }

    private fun OnDeviceSummarizer.Progress.label(): String = when (this) {
        is OnDeviceSummarizer.Progress.Downloading -> {
            val mb = downloadedBytes / 1_000_000
            val total = totalBytes?.let { " of ${it / 1_000_000} MB" } ?: " MB"
            "Downloading the summary model · $mb$total"
        }
        is OnDeviceSummarizer.Progress.Summarizing ->
            if (parts == 1) "Summarizing" else "Summarizing part $part of $parts"
        OnDeviceSummarizer.Progress.Combining -> "Combining the parts into a brief"
    }

    fun onSummarizeTapped() {
        if (_uiState.value.isSummaryLoading) return
        viewModelScope.launch {
            val activeSession = session ?: return@launch
            _uiState.value = _uiState.value.copy(
                isSummaryLoading = true,
                summaryError = null,
                summaryProgress = null
            )
            val text = extractDocumentText(activeSession)
            val result = summarizer.summarize(text) { progress ->
                _uiState.value = _uiState.value.copy(summaryProgress = progress.label())
            }
            _uiState.value = if (result.isSuccess) {
                _uiState.value.copy(
                    isSummaryLoading = false,
                    summaryProgress = null,
                    summaryText = result.getOrThrow(),
                    summaryError = null
                )
            } else {
                _uiState.value.copy(
                    isSummaryLoading = false,
                    summaryProgress = null,
                    summaryError = result.exceptionOrNull()?.message ?: "Unable to summarize this document."
                )
            }
        }
    }

    fun onPlaySummaryTapped() {
        viewModelScope.launch {
            val text = _uiState.value.summaryText?.takeIf { it.isNotBlank() } ?: return@launch
            val document = _uiState.value.document ?: return@launch
            _uiState.value = _uiState.value.copy(auxiliaryNarration = NarrationSource.SUMMARY)
            narrationManager.playAuxiliary(NarrationSource.SUMMARY, SummaryDocumentSession(document, text))
        }
    }

    /** Loads Ask's model when its panel opens, if it is installed and not loaded yet. */
    fun prepareAssistant() {
        val state = _uiState.value
        if (state.assistantUnsupportedReason != null || !askModelStore.isInstalled) return
        if (askEngine != null || state.assistantModelLoading) return
        viewModelScope.launch { loadAssistantModel() }
    }

    /** Downloads Ask's model (from Google Play when installed from Play), then loads it. */
    fun downloadAssistantModel() {
        if (assistantDownloadJob?.isActive == true || _uiState.value.assistantUnsupportedReason != null) return
        assistantDownloadJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                assistantDownloading = true,
                assistantProgress = 0f,
                assistantProgressLabel = "Starting download",
                assistantWaitingForWifi = false,
                assistantError = null
            )
            val result = runCatching {
                askModelStore.install { progress ->
                    _uiState.value = when (progress) {
                        is AskModelStore.Progress.Downloading -> _uiState.value.copy(
                            assistantWaitingForWifi = false,
                            assistantProgress = (progress.downloadedBytes.toFloat() / progress.totalBytes).coerceIn(0f, 1f),
                            assistantProgressLabel = "Downloading ${AskModelStore.DisplayName} · " +
                                "${progress.downloadedBytes / 1_000_000} of ${progress.totalBytes / 1_000_000} MB"
                        )
                        AskModelStore.Progress.WaitingForWifi -> _uiState.value.copy(
                            assistantWaitingForWifi = true,
                            assistantProgressLabel = "Waiting for Wi-Fi"
                        )
                        AskModelStore.Progress.Verifying -> _uiState.value.copy(
                            assistantWaitingForWifi = false,
                            assistantProgress = 1f,
                            assistantProgressLabel = "Checking the model"
                        )
                    }
                }
            }
            if (result.exceptionOrNull() is CancellationException) return@launch
            _uiState.value = _uiState.value.copy(
                assistantDownloading = false,
                assistantWaitingForWifi = false,
                assistantModelInstalled = askModelStore.isInstalled,
                assistantError = result.exceptionOrNull()?.let { it.message ?: "The model download failed. Try again." }
            )
            if (result.isSuccess) loadAssistantModel()
        }
    }

    /** Stops the download; the next one resumes where this stopped. */
    fun cancelAssistantDownload() {
        assistantDownloadJob?.cancel()
        assistantDownloadJob = null
        _uiState.value = _uiState.value.copy(
            assistantDownloading = false,
            assistantWaitingForWifi = false,
            assistantProgress = 0f
        )
    }

    /** Lets Google Play download the model over mobile data. */
    fun allowAssistantDownloadOnMobileData(activity: android.app.Activity) {
        askModelStore.confirmMobileData(activity)
    }

    fun removeAssistantModel() {
        if (_uiState.value.assistantBusy || _uiState.value.assistantModelLoading || _uiState.value.assistantDownloading) return
        val engine = askEngine
        askEngine = null
        assistantCleanupExecutor.execute { runCatching { engine?.close() } }
        askModelStore.remove()
        assistantHistory.clear()
        _uiState.value = _uiState.value.copy(
            assistantModelInstalled = false,
            assistantReady = false,
            assistantReply = "",
            assistantLastQuestion = "",
            assistantError = null
        )
    }

    private suspend fun loadAssistantModel() {
        _uiState.value = _uiState.value.copy(assistantModelLoading = true, assistantError = null)
        val result = runCatching {
            assistantMutex.withLock {
                if (askEngine == null) {
                    val engine = AskEngine(askModelStore.modelFile.absolutePath, getApplication<Application>().cacheDir.path)
                    try {
                        engine.load()
                    } catch (error: Throwable) {
                        runCatching { engine.close() }
                        throw error
                    }
                    askEngine = engine
                }
            }
        }
        if (result.exceptionOrNull() is CancellationException) return
        _uiState.value = _uiState.value.copy(
            assistantModelLoading = false,
            assistantReady = result.isSuccess,
            assistantError = result.exceptionOrNull()?.let { "Couldn’t load ${AskModelStore.DisplayName}: ${it.message}" }
        )
    }

    fun updateAssistantQuestion(question: String) {
        _uiState.value = _uiState.value.copy(assistantQuestion = question.take(MaxGuideQuestionLength))
    }

    fun updateAssistantTemperature(value: Float) {
        _uiState.value = _uiState.value.copy(assistantTemperature = value)
        getApplication<Application>().getSharedPreferences("reader_assistant", 0).edit().putFloat("temperature", value).apply()
    }

    fun updateAssistantMaxTokens(value: Int) {
        _uiState.value = _uiState.value.copy(assistantMaxTokens = value)
        getApplication<Application>().getSharedPreferences("reader_assistant", 0).edit().putInt("max_tokens", value).apply()
    }

    fun updateAssistantTopK(value: Int) {
        _uiState.value = _uiState.value.copy(assistantTopK = value)
        getApplication<Application>().getSharedPreferences("reader_assistant", 0).edit().putInt("top_k", value).apply()
    }

    fun updateAssistantStyle(value: String) {
        _uiState.value = _uiState.value.copy(assistantStyle = value)
        getApplication<Application>().getSharedPreferences("reader_assistant", 0).edit().putString("style", value).apply()
    }

    fun onPlayAssistantReply() {
        viewModelScope.launch {
            val text = _uiState.value.assistantReply.takeIf { it.isNotBlank() } ?: return@launch
            val document = _uiState.value.document ?: return@launch
            _uiState.value = _uiState.value.copy(auxiliaryNarration = NarrationSource.GUIDE)
            narrationManager.playAuxiliary(NarrationSource.GUIDE, SummaryDocumentSession(document, text))
        }
    }

    fun askAssistant(
        question: String = _uiState.value.assistantQuestion,
        visiblePageIndex: Int? = null
    ) {
        val promptQuestion = question.trim().take(MaxGuideQuestionLength)
        val engine = askEngine
        if (promptQuestion.isBlank() || engine == null || !_uiState.value.assistantReady ||
            _uiState.value.assistantBusy || _uiState.value.assistantModelLoading
        ) return
        assistantAnswerJob = viewModelScope.launch {
            val activeSession = session ?: return@launch
            val pageIndex = visiblePageIndex
                ?: _uiState.value.currentHighlight?.word?.pageIndex
                ?: activeSession.getWordByGlobalIndex(_uiState.value.savedWordIndex)?.pageIndex ?: 0
            val passage = activeSession.getWordsForPage(pageIndex).joinToString(" ") { it.text }.take(5000)
            if (passage.isBlank()) {
                _uiState.value = _uiState.value.copy(assistantError = "There is no readable text on this page.")
                return@launch
            }
            _uiState.value = _uiState.value.copy(
                assistantBusy = true,
                assistantQuestion = "",
                assistantLastQuestion = promptQuestion,
                assistantReply = "",
                assistantError = null
            )
            val state = _uiState.value
            val system = "You are a thoughtful reading companion. ${state.assistantStyle}. " +
                "Use only the passage as evidence; say when it does not answer the question. " +
                "Keep the reply concise and natural to hear aloud, in plain sentences without markdown."
            val previousTurns = assistantHistory.takeLast(2)
                .joinToString("\n") { (q, a) -> "Reader: $q\nGuide: ${a.take(1200)}" }
            val prompt = buildString {
                if (previousTurns.isNotBlank()) append("Previous conversation:\n").append(previousTurns).append("\n\n")
                append("Passage (page ${pageIndex + 1}):\n").append(passage).append("\n\n")
                append("Question: ").append(promptQuestion)
            }
            try {
                engine.answer(system, prompt, state.assistantTemperature, state.assistantTopK, state.assistantMaxTokens)
                    .collect { piece ->
                        _uiState.value = _uiState.value.copy(assistantReply = _uiState.value.assistantReply + piece)
                    }
                val reply = _uiState.value.assistantReply.trim()
                if (reply.isNotBlank()) {
                    assistantHistory.addLast(promptQuestion to reply)
                    while (assistantHistory.size > 4) assistantHistory.removeFirst()
                }
                _uiState.value = _uiState.value.copy(assistantBusy = false, assistantReply = reply)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(
                    assistantBusy = false,
                    assistantError = error.message ?: "The on-device model could not answer."
                )
            }
        }
    }

    /** Stops the answer being written. */
    fun stopAssistantAnswer() {
        assistantAnswerJob?.cancel()
        _uiState.value = _uiState.value.copy(assistantBusy = false)
    }

    override fun onCleared() {
        val answer = assistantAnswerJob
        val engine = askEngine
        askEngine = null
        super.onCleared()
        clearReaderMemory()
        // Close the engine only after a running answer has stopped and closed its conversation.
        assistantCleanupExecutor.execute {
            runBlocking { answer?.cancelAndJoin() }
            runCatching { engine?.close() }
        }
        assistantCleanupExecutor.shutdown()
    }

    private fun observeProgress(documentId: String) {
        observeReadingProgress(documentId)
            .onEach { progress ->
                val wordIndex = progress?.globalWordIndex ?: 0
                _uiState.value = _uiState.value.copy(savedWordIndex = wordIndex, savedPageIndex = progress?.pageIndex ?: 0)
            }
            .launchIn(viewModelScope)
    }

    private fun bindTotalWordCount(activeSession: PdfDocumentSession) {
        totalWordCountJob?.cancel()
        totalWordCountJob = viewModelScope.launch {
            val total = try {
                withContext(Dispatchers.Default) { activeSession.getTotalWordCount() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            if (session === activeSession) {
                _uiState.value = _uiState.value.copy(totalWordCount = total)
            }
        }
    }

    private fun bindPlaybackState() {
        narrationController.playbackState
            .combine(narrationController.currentHighlight) { playback, highlight -> playback to highlight }
            .combine(narrationController.pocketTtsModelStatus) { playbackAndHighlight, modelStatus ->
                Triple(playbackAndHighlight.first, playbackAndHighlight.second, modelStatus)
            }
            .onEach { (playback, highlight, modelStatus) ->
                val source = preparedNarrationSource
                val documentHighlight = highlight.takeIf { source == NarrationSource.DOCUMENT }
                val auxiliary = source.takeIf {
                    it != NarrationSource.DOCUMENT &&
                        (playback is PlaybackState.Playing || playback is PlaybackState.Paused || playback is PlaybackState.Preparing)
                }
                _uiState.value = _uiState.value.copy(
                    playbackState = if (source != NarrationSource.DOCUMENT && playback == PlaybackState.Completed) {
                        PlaybackState.Idle
                    } else {
                        playback
                    },
                    pocketTtsModelStatus = modelStatus,
                    pocketDownloadedSpeakerIds = PocketTtsEngine.Speakers
                        .filter { pocketTtsEngine.isSpeakerSampleAvailable(it.id) }
                        .mapTo(mutableSetOf()) { it.id },
                    currentHighlight = documentHighlight,
                    settings = narrationController.settings.value,
                    voices = narrationController.availableVoices.value,
                    auxiliaryNarration = auxiliary
                )
                val currentWord = documentHighlight?.word ?: return@onEach
                // Reading progress is saved by NarrationSessionManager, also in the background.
                session?.requestPageAnalysis(pageIndex = currentWord.pageIndex, urgent = true)
                session?.prefetchPageAnalysis(anchorPageIndex = currentWord.pageIndex)
            }
            .launchIn(viewModelScope)
    }

    private suspend fun prepareDocumentNarrationIfNeeded(): Boolean {
        val prepared = narrationManager.prepareDocumentIfNeeded()
        if (prepared) {
            _uiState.value = _uiState.value.copy(currentHighlight = null, auxiliaryNarration = null)
        }
        return prepared
    }

    private suspend fun extractDocumentText(activeSession: PdfDocumentSession): String = withContext(Dispatchers.Default) {
        buildString {
            for (pageIndex in 0 until activeSession.documentInfo.pageCount) {
                val words = activeSession.getWordsForPage(pageIndex)
                if (words.isEmpty()) continue
                if (isNotEmpty()) append("\n\n")
                var lastParagraph: Int? = null
                words.forEachIndexed { index, word ->
                    if (lastParagraph != null && word.paragraphIndex != lastParagraph) {
                        append("\n\n")
                    } else if (index > 0) {
                        append(' ')
                    }
                    append(word.text)
                    lastParagraph = word.paragraphIndex
                }
            }
        }
    }

    private suspend fun saveDocumentCover(documentId: String, session: PdfDocumentSession) {
        withContext(Dispatchers.IO) {
            val coversDir = File(getApplication<Application>().filesDir, "document-covers")
            coversDir.mkdirs()
            val file = File(coversDir, "$documentId.png")
            if (file.isFile && file.length() > 0) {
                updatePdfHistoryCover(documentId, file.absolutePath)
                return@withContext
            }
            val bitmap = try {
                session.renderPage(0, 420)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withContext
            }
            try {
                file.outputStream().use { output ->
                    bitmap.compress(CompressFormat.PNG, 92, output)
                }
                updatePdfHistoryCover(documentId, file.absolutePath)
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun clearReaderMemory() {
        if (readerClosed) return
        readerClosed = true
        openDocumentJob?.cancel()
        openDocumentJob = null
        totalWordCountJob?.cancel()
        totalWordCountJob = null
        pageBitmapCache.evictAll()
        session = null
        // The manager owns the document session: it keeps it (and narration) running in the
        // background, or closes it now when nothing is playing. Narration engines stay alive.
        narrationManager.readerClosed()
    }

    private fun seekByBoundary(direction: Int, useParagraphs: Boolean) {
        viewModelScope.launch {
            if (prepareDocumentNarrationIfNeeded()) Unit
            val fallback = _uiState.value.currentHighlight?.word?.globalWordIndex ?: _uiState.value.savedWordIndex
            narrationManager.seekByBoundary(direction, useParagraphs, fallback)
        }
    }
}

private const val SearchDebounceMs = 250L
