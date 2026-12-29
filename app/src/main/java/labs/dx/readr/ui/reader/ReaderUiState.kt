package labs.dx.readr.ui.reader

import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.NarrationHighlight
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.PdfDocumentInfo
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.PhononTtsModelStatus
import labs.dx.core.domain.model.PhononTtsVoice
import labs.dx.core.domain.model.ReaderError

internal const val MaxGuideQuestionLength = 1024

data class ReaderUiState(
    /** Page being recognised by OCR, while it runs. */
    val ocrPage: Int? = null,
    val isLoading: Boolean = true,
    val display: ReaderDisplaySettings = ReaderDisplaySettings(),
    val annotations: List<ReaderAnnotation> = emptyList(),
    val highlightColor: HighlightColor = HighlightColor.Yellow,
    val document: DocumentDescriptor? = null,
    val documentInfo: PdfDocumentInfo? = null,
    val narrationInitializing: Boolean = false,
    val playbackState: PlaybackState = PlaybackState.Idle,
    val pocketTtsModelStatus: PocketTtsModelStatus = PocketTtsModelStatus.NotInstalled,
    val pocketDownloadedSpeakerIds: Set<String> = emptySet(),
    val phononTtsModelStatus: PhononTtsModelStatus = PhononTtsModelStatus.NotInstalled,
    val phononTtsVoices: List<PhononTtsVoice> = emptyList(),
    val currentHighlight: NarrationHighlight? = null,
    val voices: List<NarrationVoice> = emptyList(),
    val settings: NarrationSettings = NarrationSettings(),
    val savedWordIndex: Int = 0,
    val savedPageIndex: Int? = null,
    val totalWordCount: Int? = null,
    val isSummaryLoading: Boolean = false,
    val summaryText: String? = null,
    val summaryError: String? = null,
    /** What summarizing is doing now, e.g. downloading the model or the part being read. */
    val summaryProgress: String? = null,
    /** Whether this phone runs on-device summaries (Gemini Nano); null until checked. */
    val summarySupported: Boolean? = null,
    val auxiliaryNarration: NarrationSource? = null,
    val assistantModelName: String? = null,
    val assistantModelLoading: Boolean = false,
    /** Why this phone can't run Ask's model, or null when it can. */
    val assistantUnsupportedReason: String? = null,
    val assistantModelInstalled: Boolean = false,
    val assistantDownloading: Boolean = false,
    val assistantWaitingForWifi: Boolean = false,
    val assistantProgress: Float = 0f,
    val assistantProgressLabel: String? = null,
    val assistantReady: Boolean = false,
    val assistantBusy: Boolean = false,
    val assistantQuestion: String = "",
    val assistantLastQuestion: String = "",
    val assistantReply: String = "",
    val assistantError: String? = null,
    val assistantTemperature: Float = 0.35f,
    val assistantMaxTokens: Int = 256,
    val assistantTopK: Int = 40,
    val assistantStyle: String = "Explain clearly",
    val error: ReaderError? = null
)

enum class NarrationSource(val playingLabel: String) {
    DOCUMENT("Listening"),
    SUMMARY("Listening to summary"),
    GUIDE("Listening to answer")
}
