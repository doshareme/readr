package labs.dx.readr.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.repository.NarrationController
import labs.dx.readr.ui.reader.BookPreferencesStore
import labs.dx.tts.engine.PocketTtsEngine
import labs.dx.tts.engine.TtsFeatures
import labs.dx.readr.ui.reader.BookSettings
import labs.dx.readr.ui.reader.ReaderDisplaySettings
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import labs.dx.core.domain.model.CloudVoicePreferences
import labs.dx.core.domain.model.PdfHistoryEntry
import labs.dx.core.domain.repository.StorageRepository
import labs.dx.core.domain.repository.StorageResult
import labs.dx.core.domain.usecase.ObservePdfHistoryUseCase
import labs.dx.core.domain.usecase.RecordPdfSelectionUseCase
import labs.dx.core.domain.usecase.RemovePdfHistoryEntryUseCase
import labs.dx.core.domain.usecase.SetPdfPinnedUseCase
import labs.dx.readr.onboarding.OnboardingRepository
import labs.dx.readr.playback.NarrationSessionManager
import labs.dx.readr.playback.NowPlaying

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val storageRepository: StorageRepository,
    private val observePdfHistory: ObservePdfHistoryUseCase,
    private val recordPdfSelection: RecordPdfSelectionUseCase,
    private val removePdfHistoryEntry: RemovePdfHistoryEntryUseCase,
    private val setPdfPinned: SetPdfPinnedUseCase,
    private val onboardingRepository: OnboardingRepository,
    private val narrationManager: NarrationSessionManager,
    private val narrationController: NarrationController,
    private val intake: labs.dx.readr.intake.DocumentIntake,
    @ApplicationContext context: Context
) : ViewModel() {

    private val bookPreferences = BookPreferencesStore(context)
    private val _defaults = MutableStateFlow(loadDefaults())

    /** Settings new books open with; shown and edited in the library's settings. */
    val defaults: StateFlow<BookSettings> = _defaults.asStateFlow()

    private fun loadDefaults(): BookSettings {
        val stored = bookPreferences.defaults()
        // Until narration defaults are chosen, new books use the current voice and speed.
        val narration = (stored.narration ?: narrationController.settings.value.copy(
            cloudVoice = onboardingRepository.voicePreferences.value
        )).let {
            // No voice chosen yet: the default is Readr's on-device voice.
            if (!it.useCloudTts && it.voiceName == null) it.copy(voiceName = PocketTtsEngine.VoiceName, localeTag = "en") else it
        }.let(TtsFeatures::sanitize)
        return stored.copy(display = stored.display.copy(zoom = 1f), narration = narration)
    }

    fun refreshDefaults() {
        _defaults.value = loadDefaults()
    }

    fun updateDefaultDisplay(transform: (ReaderDisplaySettings) -> ReaderDisplaySettings) {
        saveDefaults(_defaults.value.copy(display = transform(_defaults.value.display).copy(zoom = 1f)))
    }

    fun updateDefaultNarration(transform: (NarrationSettings) -> NarrationSettings) {
        val current = _defaults.value.narration ?: NarrationSettings()
        saveDefaults(_defaults.value.copy(narration = transform(current)))
    }

    /** Restores Readr's built-in display settings; narration keeps the current voice. */
    fun restoreBuiltInDefaults() {
        saveDefaults(BookSettings(ReaderDisplaySettings(), _defaults.value.narration))
    }

    /** Makes every book in the library use the defaults, dropping their own settings. */
    fun applyDefaultsToAllBooks() {
        bookPreferences.clearAllBooks()
    }

    private fun saveDefaults(settings: BookSettings) {
        _defaults.value = settings
        bookPreferences.saveDefaults(settings)
    }

    /** Narration still running after its reader closed, for the now-playing bar. */
    val nowPlaying: StateFlow<NowPlaying?> = narrationManager.nowPlaying

    fun onNowPlayingPlayPause() = narrationManager.playPause()
    fun onNowPlayingStop() = narrationManager.stop()
    fun onNowPlayingNext() = narrationManager.nextParagraph()
    fun onNowPlayingPrevious() = narrationManager.previousParagraph()

    private val _uiState = MutableStateFlow(HomeUiState(loading = true))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        observePdfHistory()
            .combine(onboardingRepository.isCompleted) { history, completed ->
                HomeUiState(
                    showOnboarding = !completed,
                    history = history,
                    continueEntry = history.maxByOrNull { it.lastOpenedAtEpochMillis }
                )
            }
            .onEach { state ->
                _uiState.value = state
            }
            .launchIn(viewModelScope)
    }

    fun onDocumentSelected(uriString: String) {
        viewModelScope.launch {
            val document = when (val result = storageRepository.describeDocument(uriString)) {
                is StorageResult.Success -> result.value
                is StorageResult.Failure -> return@launch
            }
            recordPdfSelection(document)
        }
    }

    fun onHistoryOpened(entry: PdfHistoryEntry) {
        viewModelScope.launch {
            recordPdfSelection(entry.document)
        }
    }

    fun onRemoveHistory(documentId: String) {
        val uri = _uiState.value.history.firstOrNull { it.document.documentId == documentId }?.document?.uriString
        viewModelScope.launch {
            removePdfHistoryEntry(documentId)
            // Copies Readr made of shared or downloaded files go with their library entry.
            uri?.let(intake::deleteImportedCopy)
        }
    }

    fun onPinnedChanged(documentId: String, pinned: Boolean) {
        viewModelScope.launch {
            setPdfPinned(documentId, pinned)
        }
    }

    fun completeOnboarding(voicePreferences: CloudVoicePreferences = onboardingRepository.voicePreferences.value) {
        onboardingRepository.complete(voicePreferences)
    }
}
