package labs.dx.tts.engine

import labs.dx.core.domain.model.NarrationSettings
import labs.dx.tts.BuildConfig

/**
 * Which narration options this build offers. Set from gradle.properties (readr.cloudVoice,
 * readr.storyMode). Settings saved before an option was hidden are mapped onto what remains.
 */
object TtsFeatures {
    /** Rumik cloud narration. */
    val cloudVoice: Boolean = BuildConfig.CLOUD_VOICE_ENABLED

    /** Story Mode: cloud narration with ambient sounds. */
    val storyMode: Boolean = BuildConfig.STORY_MODE_ENABLED

    /**
     * The phone's own text-to-speech voices. Off: only Readr's voices (Pocket-TTS, and Phonon
     * where the processor runs it) are offered; each downloads its model when selected.
     */
    const val systemVoices: Boolean = false

    fun isInAppVoice(voiceName: String?): Boolean =
        voiceName == PocketTtsEngine.VoiceName ||
            (voiceName == PhononTtsEngine.VoiceName && PhononCpuSupport.isSupported)

    /** Maps settings onto the options this build offers. */
    fun sanitize(settings: NarrationSettings): NarrationSettings {
        var result = settings
        if (!cloudVoice && result.useCloudTts) result = result.copy(useCloudTts = false)
        if (!storyMode && result.storyMode) result = result.copy(storyMode = false)
        if (!result.useCloudTts && !systemVoices && !isInAppVoice(result.voiceName)) {
            result = result.copy(voiceName = PocketTtsEngine.VoiceName, localeTag = "en")
        }
        return result
    }
}
