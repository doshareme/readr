package labs.dx.tts.engine

import android.media.AudioTrack
import android.media.PlaybackParams
import android.util.Log
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.PhononTtsModelStatus
import labs.dx.core.domain.model.PhononTtsVoice

data class TtsSpeakRequest(
    val utteranceId: String,
    val text: String,
    /**
     * True when this is the follow-up to the utterance now playing (sent after [TtsEvent.NeedsNext]).
     * Engines that support it play it straight after the current one, without a gap, instead of
     * interrupting. Engines that don't simply treat it as a normal request.
     */
    val enqueue: Boolean = false,
    /**
     * True when this text carries on the paragraph of the previous request. Engines that support
     * it (Pocket-TTS) condition on the audio they just produced, so the voice stays continuous
     * across the paragraph instead of restarting with every sentence.
     */
    val continuesParagraph: Boolean = false
)

sealed interface TtsEvent {
    data class Started(val utteranceId: String) : TtsEvent
    data class NeedsNext(val utteranceId: String) : TtsEvent
    data class Range(val utteranceId: String, val start: Int, val end: Int) : TtsEvent
    data class Done(val utteranceId: String) : TtsEvent
    data class Error(val utteranceId: String?, val error: ReaderError) : TtsEvent
    data object Stopped : TtsEvent
}

sealed interface TtsEngineInitResult {
    data class Success(
        val voices: List<NarrationVoice>,
        val supportsRangeCallbacks: Boolean
    ) : TtsEngineInitResult

    data class Failure(val error: ReaderError) : TtsEngineInitResult
}

interface TtsEngine {
    val events: SharedFlow<TtsEvent>
    val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus>
    val phononTtsModelStatus: StateFlow<PhononTtsModelStatus> get() = NoPhononModelStatus.state
    val phononTtsVoices: StateFlow<List<PhononTtsVoice>> get() = NoPhononModelStatus.voices

    /**
     * True when [applySettings] changes the speed of audio that is already playing. Otherwise a
     * new speed only applies from the next [speak] call, and the caller should restart speech.
     */
    val appliesSpeechRateLive: Boolean get() = false

    suspend fun initialize(): TtsEngineInitResult
    suspend fun applySettings(settings: NarrationSettings): Result<Unit>
    suspend fun speak(request: TtsSpeakRequest): Result<Unit>
    suspend fun stop()
    fun shutdown()
}

internal object NoPhononModelStatus {
    val state = MutableStateFlow<PhononTtsModelStatus>(PhononTtsModelStatus.NotInstalled)
    val voices = MutableStateFlow<List<PhononTtsVoice>>(emptyList())
}

internal object NoPocketModelStatus {
    val state = MutableStateFlow<PocketTtsModelStatus>(PocketTtsModelStatus.NotInstalled)
}

/** Changes playback speed while keeping pitch. Safe to call while the track is playing. */
internal fun AudioTrack.applySpeechRate(speed: Float) {
    runCatching { playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f) }
        .onFailure { Log.w("ReadrTts", "Unable to apply speech rate $speed", it) }
}
