package labs.dx.core.domain.repository

import kotlinx.coroutines.flow.StateFlow
import labs.dx.core.domain.model.NarrationHighlight
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.PhononTtsModelStatus
import labs.dx.core.domain.model.PhononTtsVoice
import labs.dx.core.domain.model.ReaderError

sealed interface TtsInitializationResult {
    data class Success(
        val voices: List<NarrationVoice>,
        val supportsRangeCallbacks: Boolean
    ) : TtsInitializationResult

    data class Failure(val error: ReaderError) : TtsInitializationResult
}

interface NarrationController {
    val playbackState: StateFlow<PlaybackState>
    val currentHighlight: StateFlow<NarrationHighlight?>
    val currentWordIndex: StateFlow<Int?>
    val availableVoices: StateFlow<List<NarrationVoice>>
    val settings: StateFlow<NarrationSettings>
    val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus>
    val phononTtsModelStatus: StateFlow<PhononTtsModelStatus>
    val phononTtsVoices: StateFlow<List<PhononTtsVoice>>

    suspend fun initialize(): TtsInitializationResult
    suspend fun prepare(session: PdfDocumentSession)
    suspend fun play(startWordIndex: Int)
    suspend fun pause()
    suspend fun resume()
    suspend fun stop()
    suspend fun seekToWord(globalWordIndex: Int, autoPlay: Boolean)
    suspend fun interruptAndPlayFromWord(globalWordIndex: Int)
    suspend fun updateSettings(settings: NarrationSettings)
    suspend fun retryPocketTtsModelInstall()
    suspend fun retryPhononTtsModelInstall()
    fun release()
}
