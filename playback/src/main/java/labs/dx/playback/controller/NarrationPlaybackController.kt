package labs.dx.playback.controller

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import labs.dx.core.domain.model.HighlightMode
import labs.dx.core.domain.model.NarrationHighlight
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.repository.NarrationController
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.core.domain.repository.TtsInitializationResult
import labs.dx.tts.engine.TtsEngine
import labs.dx.tts.engine.TtsEngineInitResult
import labs.dx.tts.engine.TtsEvent
import labs.dx.tts.engine.TtsSpeakRequest
import labs.dx.tts.engine.PhononTtsEngine
import labs.dx.tts.engine.PocketTtsEngine

@Singleton
class NarrationPlaybackController @Inject constructor(
    private val ttsEngine: TtsEngine
) : NarrationController {

    override val playbackState: StateFlow<PlaybackState> get() = _playbackState.asStateFlow()
    override val currentHighlight: StateFlow<NarrationHighlight?> get() = _currentHighlight.asStateFlow()
    override val currentWordIndex: StateFlow<Int?> get() = _currentWordIndex.asStateFlow()
    override val availableVoices: StateFlow<List<NarrationVoice>> get() = _availableVoices.asStateFlow()
    override val settings: StateFlow<NarrationSettings> get() = _settings.asStateFlow()
    override val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus> get() = ttsEngine.pocketTtsModelStatus
    override val phononTtsModelStatus get() = ttsEngine.phononTtsModelStatus
    override val phononTtsVoices get() = ttsEngine.phononTtsVoices

    private val _playbackState = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    private val _currentHighlight = MutableStateFlow<NarrationHighlight?>(null)
    private val _currentWordIndex = MutableStateFlow<Int?>(null)
    private val _availableVoices = MutableStateFlow(emptyList<NarrationVoice>())
    private val _settings = MutableStateFlow(NarrationSettings())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playbackMutex = Mutex()
    private var session: PdfDocumentSession? = null
    private var activeChunk: UtteranceChunk? = null
    /** Chunks already handed to the engine to play after [activeChunk], in order. */
    private val queuedChunks = ArrayDeque<UtteranceChunk>()
    private var lastStableWordIndex: Int = 0
    private var supportsRangeCallbacks: Boolean = false
    private var eventJob: Job? = null
    private var nextParagraphPrefetchJob: Job? = null
    private var suppressNextStoppedEvent: Boolean = false
    private var pendingPocketSettings: NarrationSettings? = null
    private var pendingPhononSettings: NarrationSettings? = null
    /** Word-level highlight for engines that only report chunk or sentence progress. */
    private val wordEstimator = WordTimingEstimator()
    private var wordTickerJob: Job? = null

    override suspend fun initialize(): TtsInitializationResult {
        if (eventJob == null) {
            eventJob = ttsEngine.events.onEach(::handleTtsEvent).launchIn(scope)
        }
        return when (val result = ttsEngine.initialize()) {
            is TtsEngineInitResult.Success -> {
                supportsRangeCallbacks = result.supportsRangeCallbacks
                _availableVoices.value = result.voices
                TtsInitializationResult.Success(result.voices, result.supportsRangeCallbacks)
            }
            is TtsEngineInitResult.Failure -> {
                _playbackState.value = PlaybackState.Error(result.error)
                TtsInitializationResult.Failure(result.error)
            }
        }
    }

    override suspend fun prepare(session: PdfDocumentSession) {
        playbackMutex.withLock {
            this.session = session
            stopWordTracking()
            activeChunk = null
            queuedChunks.clear()
            _currentHighlight.value = null
            _currentWordIndex.value = null
            lastStableWordIndex = 0
            nextParagraphPrefetchJob?.cancel()
            nextParagraphPrefetchJob = null
            _playbackState.value = PlaybackState.Idle
        }
    }

    override suspend fun play(startWordIndex: Int) {
        playbackMutex.withLock {
            val activeSession = session ?: run {
                _playbackState.value = PlaybackState.Error(ReaderError.Unknown("PDF session was not prepared"))
                return
            }
            val chunk = buildChunk(startWordIndex) { index ->
                activeSession.getWordByGlobalIndex(index)
            } ?: run {
                _playbackState.value = PlaybackState.Completed
                return
            }
            lastStableWordIndex = chunk.words.first().globalWordIndex
            stopWordTracking()
            activeChunk = chunk
            queuedChunks.clear()
            _currentWordIndex.value = lastStableWordIndex
            _currentHighlight.value = NarrationHighlight(chunk.words.first(), HighlightMode.CHUNK)
            _playbackState.value = PlaybackState.Preparing
            val speakResult = ttsEngine.speak(TtsSpeakRequest(chunk.utteranceId, chunk.text))
            if (speakResult.isFailure) {
                _playbackState.value = PlaybackState.Error(
                    speakResult.exceptionOrNull().toReaderError("Unable to start TTS")
                )
            } else {
                prefetchNextParagraph(chunk.words.last().globalWordIndex + 1)
            }
        }
    }

    override suspend fun pause() {
        playbackMutex.withLock {
            stopWordTracking()
            ttsEngine.stop()
            nextParagraphPrefetchJob?.cancel()
            queuedChunks.clear()
            _playbackState.value = PlaybackState.Paused(lastStableWordIndex)
        }
    }

    override suspend fun resume() {
        play(lastStableWordIndex)
    }

    override suspend fun stop() {
        playbackMutex.withLock {
            stopWordTracking()
            ttsEngine.stop()
            nextParagraphPrefetchJob?.cancel()
            queuedChunks.clear()
            _playbackState.value = PlaybackState.Stopped(lastStableWordIndex)
        }
    }

    override suspend fun seekToWord(globalWordIndex: Int, autoPlay: Boolean) {
        playbackMutex.withLock {
            lastStableWordIndex = globalWordIndex
            stopWordTracking()
            ttsEngine.stop()
            nextParagraphPrefetchJob?.cancel()
            queuedChunks.clear()
            val word = session?.getWordByGlobalIndex(globalWordIndex)
            _currentWordIndex.value = globalWordIndex
            _currentHighlight.value = word?.let { NarrationHighlight(it, HighlightMode.CHUNK) }
            _playbackState.value = PlaybackState.Paused(globalWordIndex)
        }
        if (autoPlay) play(globalWordIndex)
    }

    override suspend fun interruptAndPlayFromWord(globalWordIndex: Int) {
        playbackMutex.withLock {
            lastStableWordIndex = globalWordIndex
            suppressNextStoppedEvent = true
            stopWordTracking()
            ttsEngine.stop()
            nextParagraphPrefetchJob?.cancel()
            nextParagraphPrefetchJob = null
            activeChunk = null
            queuedChunks.clear()
            val word = session?.getWordByGlobalIndex(globalWordIndex)
            _currentWordIndex.value = globalWordIndex
            _currentHighlight.value = word?.let { NarrationHighlight(it, HighlightMode.CHUNK) }
            _playbackState.value = PlaybackState.Paused(globalWordIndex)
        }
        play(globalWordIndex)
    }

    override suspend fun updateSettings(settings: NarrationSettings) {
        val previousSettings = _settings.value
        val engineModeChanged = previousSettings.useCloudTts != settings.useCloudTts
        val voiceChanged = previousSettings.voiceName != settings.voiceName
        val pocketLanguageChanged = previousSettings.pocketLanguage != settings.pocketLanguage
        if (settings.voiceName == PocketTtsEngine.VoiceName) pendingPocketSettings = settings
        if (settings.voiceName == PhononTtsEngine.VoiceName) pendingPhononSettings = settings
        if (voiceChanged) _playbackState.value = PlaybackState.Preparing
        val result = ttsEngine.applySettings(settings)
        if (result.isFailure) {
            _settings.value = previousSettings
            _playbackState.value = PlaybackState.Error(
                result.exceptionOrNull().toReaderError("Unable to update Text-to-Speech settings")
            )
            return
        }
        _settings.value = settings
        if (previousSettings.speechRate != settings.speechRate) {
            wordEstimator.updateRate(settings.speechRate, monotonicMs())
            // Engines that set speed per request would keep the old speed until the next chunk,
            // which can be a minute away. Restart from the word being spoken so the new speed
            // applies at once. Engines with live speed have already changed the audio playing.
            val onlyRateChanged = previousSettings.copy(speechRate = settings.speechRate) == settings
            if (onlyRateChanged && !ttsEngine.appliesSpeechRateLive && _playbackState.value is PlaybackState.Playing) {
                interruptAndPlayFromWord(lastStableWordIndex)
            }
        }
        if (settings.voiceName == PocketTtsEngine.VoiceName) pendingPocketSettings = null
        if (settings.voiceName == PhononTtsEngine.VoiceName) pendingPhononSettings = null
        if (engineModeChanged || voiceChanged || pocketLanguageChanged) {
            when (val initResult = ttsEngine.initialize()) {
                is TtsEngineInitResult.Failure -> {
                    _playbackState.value = PlaybackState.Error(initResult.error)
                }
                is TtsEngineInitResult.Success -> {
                    supportsRangeCallbacks = initResult.supportsRangeCallbacks
                    _availableVoices.value = initResult.voices
                    if (voiceChanged) _playbackState.value = PlaybackState.Stopped(lastStableWordIndex)
                }
            }
        }
    }

    override suspend fun retryPocketTtsModelInstall() {
        val retrySettings = pendingPocketSettings
            ?: _settings.value.copy(
                voiceName = PocketTtsEngine.VoiceName,
                localeTag = "en",
                useCloudTts = false,
            )
        updateSettings(retrySettings)
    }

    override suspend fun retryPhononTtsModelInstall() {
        val retrySettings = pendingPhononSettings
            ?: _settings.value.copy(
                voiceName = PhononTtsEngine.VoiceName,
                localeTag = "en",
                useCloudTts = false,
            )
        updateSettings(retrySettings)
    }

    private fun Throwable?.toReaderError(prefix: String): ReaderError.Unknown {
        val detail = this?.message?.takeIf { it.isNotBlank() }
        val message = if (detail == null) prefix else "$prefix: $detail"
        return ReaderError.Unknown(message, this)
    }

    override fun release() {
        stopWordTracking()
        scope.launch {
            ttsEngine.stop()
        }
        nextParagraphPrefetchJob?.cancel()
        session = null
        activeChunk = null
        queuedChunks.clear()
        ttsEngine.shutdown()
    }

    private fun handleTtsEvent(event: TtsEvent) {
        scope.launch {
            when (event) {
                is TtsEvent.Started -> {
                    if (activeChunk?.utteranceId != event.utteranceId &&
                        queuedChunks.any { it.utteranceId == event.utteranceId }
                    ) {
                        while (queuedChunks.isNotEmpty()) {
                            val nextChunk = queuedChunks.removeFirst()
                            if (nextChunk.utteranceId == event.utteranceId) {
                                activeChunk = nextChunk
                                break
                            }
                        }
                    }
                    val firstWord = activeChunk
                        ?.takeIf { it.utteranceId == event.utteranceId }
                        ?.words
                        ?.firstOrNull()
                        ?: return@launch
                    lastStableWordIndex = firstWord.globalWordIndex
                    _currentHighlight.value = NarrationHighlight(
                        firstWord,
                        if (supportsRangeCallbacks) HighlightMode.CHUNK else HighlightMode.WORD
                    )
                    _currentWordIndex.value = firstWord.globalWordIndex
                    _playbackState.value = PlaybackState.Playing(firstWord.globalWordIndex)
                    // A queued chunk starting means the previous one was heard in full.
                    if (!supportsRangeCallbacks) startWordTracking(activeChunk?.words.orEmpty(), previousCompleted = true)
                }

                is TtsEvent.NeedsNext -> {
                    // The engine asks for the chunk after the newest one it has (playing or queued).
                    val newest = queuedChunks.lastOrNull() ?: activeChunk
                    val chunk = newest?.takeIf { it.utteranceId == event.utteranceId } ?: return@launch
                    queueNextChunkAfter(chunk)
                }

                is TtsEvent.Range -> {
                    val chunk = activeChunk ?: return@launch
                    if (chunk.utteranceId != event.utteranceId) return@launch
                    val index = chunk.offsets.indexOfFirst { event.start in it || event.end in it || event.start == it.first }
                    val word = chunk.words.getOrNull(index.takeIf { it >= 0 } ?: 0) ?: return@launch
                    lastStableWordIndex = word.globalWordIndex
                    if (!supportsRangeCallbacks) {
                        // Sentence/clause progress (Pocket-TTS): estimate words within it.
                        val segment = chunk.words.filterIndexed { i, _ ->
                            val range = chunk.offsets[i]
                            range.last >= event.start && range.first < maxOf(event.end, event.start + 1)
                        }.ifEmpty { listOf(word) }
                        startWordTracking(segment, previousCompleted = true)
                        _playbackState.value = PlaybackState.Playing(word.globalWordIndex)
                        return@launch
                    }
                    _currentHighlight.value = NarrationHighlight(
                        word = word,
                        mode = if (supportsRangeCallbacks) HighlightMode.WORD else HighlightMode.CHUNK
                    )
                    _currentWordIndex.value = word.globalWordIndex
                    _playbackState.value = PlaybackState.Playing(word.globalWordIndex)
                }

                is TtsEvent.Done -> {
                    if (activeChunk?.utteranceId == event.utteranceId) stopWordTracking(completed = true)
                    val nextWordIndex = activeChunk?.words?.lastOrNull()?.globalWordIndex?.plus(1)
                    if (queuedChunks.isNotEmpty()) {
                        return@launch
                    }
                    activeChunk = null
                    if (nextWordIndex == null) {
                        _playbackState.value = PlaybackState.Completed
                        return@launch
                    }
                    val nextWord = session?.getWordByGlobalIndex(nextWordIndex)
                    if (nextWord == null) {
                        _playbackState.value = PlaybackState.Completed
                    } else {
                        play(nextWord.globalWordIndex)
                    }
                }

                is TtsEvent.Error -> {
                    stopWordTracking()
                    _playbackState.value = PlaybackState.Error(event.error)
                }

                TtsEvent.Stopped -> {
                    if (suppressNextStoppedEvent) {
                        suppressNextStoppedEvent = false
                        return@launch
                    }
                    stopWordTracking()
                    if (_playbackState.value !is PlaybackState.Paused && _playbackState.value !is PlaybackState.Stopped) {
                        _playbackState.value = PlaybackState.Paused(lastStableWordIndex)
                    }
                }
            }
        }
    }

    private fun startWordTracking(words: List<PdfWord>, previousCompleted: Boolean) {
        val now = monotonicMs()
        wordEstimator.finish(now, completed = previousCompleted)
        if (words.isEmpty()) {
            wordTickerJob?.cancel()
            return
        }
        wordEstimator.begin(words, now, _settings.value.speechRate)
        if (wordTickerJob?.isActive == true) return
        wordTickerJob = scope.launch {
            while (isActive && wordEstimator.isActive) {
                val word = wordEstimator.wordAt(monotonicMs())
                if (word != null && word.globalWordIndex != _currentWordIndex.value) {
                    _currentHighlight.value = NarrationHighlight(word, HighlightMode.WORD)
                    _currentWordIndex.value = word.globalWordIndex
                }
                delay(WordTickMs)
            }
        }
    }

    private fun stopWordTracking(completed: Boolean = false) {
        wordEstimator.finish(monotonicMs(), completed)
        wordTickerJob?.cancel()
        wordTickerJob = null
    }

    private fun prefetchNextParagraph(startWordIndex: Int) {
        val activeSession = session ?: return
        nextParagraphPrefetchJob?.cancel()
        nextParagraphPrefetchJob = scope.launch(Dispatchers.Default) {
            buildChunk(startWordIndex) { index ->
                activeSession.getWordByGlobalIndex(index)
            }
        }
    }

    /** Only engines that play queued speech gaplessly (cloud, Pocket-TTS) emit NeedsNext. */
    private suspend fun queueNextChunkAfter(chunk: UtteranceChunk) {
        val activeSession = session ?: return
        val nextChunk = buildChunk(chunk.words.last().globalWordIndex + 1) { index ->
            activeSession.getWordByGlobalIndex(index)
        } ?: return
        queuedChunks.addLast(nextChunk)
        val speakResult = ttsEngine.speak(
            TtsSpeakRequest(
                utteranceId = nextChunk.utteranceId,
                text = nextChunk.text,
                enqueue = true,
                continuesParagraph = nextChunk.words.first().paragraphIndex == chunk.words.last().paragraphIndex,
            )
        )
        if (speakResult.isFailure) {
            queuedChunks.remove(nextChunk)
            _playbackState.value = PlaybackState.Error(
                speakResult.exceptionOrNull().toReaderError("Unable to queue TTS")
            )
        } else {
            prefetchNextParagraph(nextChunk.words.last().globalWordIndex + 1)
        }
    }

    private suspend fun buildChunk(startWordIndex: Int, wordProvider: suspend (Int) -> PdfWord?): UtteranceChunk? {
        val settings = _settings.value
        val chunker = when {
            settings.useCloudTts -> UtteranceChunker(maxChars = 600, maxWords = 150)
            // Pocket-TTS: one paragraph per request, so the engine has the paragraph's text as
            // context; it then cuts and streams it sentence by sentence (and at ", and" clauses,
            // list items and table cells, marked here as line breaks), carrying the voice across
            // the paragraph. Very long paragraphs are cut at a sentence end and continue.
            settings.voiceName == PocketTtsEngine.VoiceName -> UtteranceChunker(
                maxChars = 1_200,
                maxWords = 240,
                stopAtParagraphBoundary = true,
                splitAtClauses = true,
                layoutBreaks = true,
            )
            else -> UtteranceChunker(maxChars = 1_400, maxWords = 280, stopAtParagraphBoundary = false)
        }
        return chunker.buildChunk(startWordIndex, wordProvider)
    }

    private companion object {
        const val WordTickMs = 50L

        /** Monotonic clock in ms (System.nanoTime also works in JVM unit tests). */
        fun monotonicMs(): Long = System.nanoTime() / 1_000_000
    }
}
