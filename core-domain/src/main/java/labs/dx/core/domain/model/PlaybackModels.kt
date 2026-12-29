package labs.dx.core.domain.model

data class ReadingPosition(
    val documentId: String,
    val globalWordIndex: Int,
    val pageIndex: Int,
    val sentenceIndex: Int,
    val paragraphIndex: Int,
    val updatedAtEpochMillis: Long
)

data class NarrationSettings(
    val speechRate: Float = 1.0f,
    val voiceName: String? = null,
    val localeTag: String? = null,
    val researchPaperMode: Boolean = false,
    val useCloudTts: Boolean = false,
    val storyMode: Boolean = false,
    val cloudVoice: CloudVoicePreferences = CloudVoicePreferences(),
    val pocketSpeakerId: String = "bria",
    val pocketLanguage: String = "english",
    val excludePageFurniture: Boolean = false,
    /** Recognise text on image-only pages with on-device OCR so they can be read aloud. */
    val ocrMode: Boolean = true,
    val phononLanguage: String = "en",
    val phononSpeaker: String = "Zoey"
)

data class CloudVoicePreferences(
    val gender: String = "male",
    val age: String = "30s",
    val region: CloudVoiceRegion = CloudVoiceRegion.African
) {
    val description: String
        get() = "a $gender voice in $age with ${region.promptValue} accent and casual speaker with medium intensity at conversational pace"
}

enum class CloudVoiceRegion(
    val displayName: String,
    val promptValue: String
) {
    American("American", "american"),
    European("European", "british"),
    African("African", "african"),
    Asian("Asian", "asian_american"),
    Indian("Indian", "Indian")
}

data class NarrationVoice(
    val voiceName: String,
    val displayName: String,
    val localeTag: String,
    val requiresNetwork: Boolean,
    val isInstalled: Boolean
)

data class PocketTtsSpeaker(
    val id: String,
    val displayName: String,
    val attribution: String? = null
)

data class PocketTtsLanguage(val id: String, val displayName: String, val available: Boolean)

data class PhononTtsVoice(
    /** Name passed to ptts_set_voice, e.g. Zoey. */
    val id: String,
    val displayName: String,
    val isDownloaded: Boolean,
    val isDownloading: Boolean = false,
    val errorMessage: String? = null
)

enum class HighlightMode {
    WORD,
    SENTENCE,
    CHUNK
}

data class NarrationHighlight(
    val word: PdfWord,
    val mode: HighlightMode
)

sealed interface PlaybackState {
    data object Idle : PlaybackState
    data object Preparing : PlaybackState
    data class Playing(val currentWordIndex: Int) : PlaybackState
    data class Paused(val currentWordIndex: Int) : PlaybackState
    data class Stopped(val currentWordIndex: Int) : PlaybackState
    data object Completed : PlaybackState
    data class Error(val error: ReaderError) : PlaybackState
}

sealed interface PocketTtsModelStatus {
    data object NotInstalled : PocketTtsModelStatus
    data object Downloading : PocketTtsModelStatus
    data class DownloadProgress(val downloadedBytes: Long, val totalBytes: Long?) : PocketTtsModelStatus
    data object Extracting : PocketTtsModelStatus
    data class DownloadingSpeaker(val displayName: String) : PocketTtsModelStatus
    data object Ready : PocketTtsModelStatus
    data class Failed(val message: String) : PocketTtsModelStatus
}

sealed interface PhononTtsModelStatus {
    data object NotInstalled : PhononTtsModelStatus
    data object Downloading : PhononTtsModelStatus
    data class DownloadProgress(val downloadedBytes: Long, val totalBytes: Long?) : PhononTtsModelStatus
    data object Importing : PhononTtsModelStatus
    data object Ready : PhononTtsModelStatus
    data class Failed(val message: String) : PhononTtsModelStatus
}
