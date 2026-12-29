package labs.dx.tts.engine

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.NarrationVoice

@Singleton
class HybridTtsEngine @Inject constructor(
    private val androidEngine: AndroidTtsEngine,
    private val pocketEngine: PocketTtsEngine,
    private val phononEngine: PhononTtsEngine,
    private val cloudEngine: RumikCloudTtsEngine
) : TtsEngine {
    override val events: SharedFlow<TtsEvent> = MutableSharedFlow(extraBufferCapacity = 64)
    override val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus>
        get() = pocketEngine.pocketTtsModelStatus
    override val phononTtsModelStatus get() = phononEngine.phononTtsModelStatus
    override val phononTtsVoices get() = phononEngine.phononTtsVoices
    override val appliesSpeechRateLive: Boolean get() = activeEngine.appliesSpeechRateLive

    private val mutableEvents = events as MutableSharedFlow<TtsEvent>
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentSettings = NarrationSettings()
    private var activeEngine: TtsEngine = androidEngine

    init {
        androidEngine.events.onEach { event -> mutableEvents.emit(event) }.launchIn(scope)
        pocketEngine.events.onEach { event -> mutableEvents.emit(event) }.launchIn(scope)
        phononEngine.events.onEach { event -> mutableEvents.emit(event) }.launchIn(scope)
        cloudEngine.events.onEach { event -> mutableEvents.emit(event) }.launchIn(scope)
    }

    override suspend fun initialize(): TtsEngineInitResult {
        val selected = selectEngine(currentSettings)
        return when (val result = initializeWithFallback(selected)) {
            is EngineInit.Failure -> result.result
            is EngineInit.Success -> {
                activeEngine = result.engine
                result.result.withVisibleVoices(result.engine)
            }
        }
    }

    private suspend fun initializeWithFallback(selected: TtsEngine): EngineInit {
        return when (val result = selected.initialize()) {
            is TtsEngineInitResult.Failure -> {
                // The phone's voices stand in for Readr's voice only when this build offers them.
                if (TtsFeatures.systemVoices && selected === pocketEngine && currentSettings.voiceName != PocketTtsEngine.VoiceName) {
                    when (val androidResult = androidEngine.initialize()) {
                        is TtsEngineInitResult.Failure -> EngineInit.Failure(result)
                        is TtsEngineInitResult.Success -> EngineInit.Success(androidEngine, androidResult)
                    }
                } else {
                    EngineInit.Failure(result)
                }
            }
            is TtsEngineInitResult.Success -> {
                EngineInit.Success(selected, result)
            }
        }
    }

    override suspend fun applySettings(requested: NarrationSettings): Result<Unit> {
        // Settings saved on a phone that runs Phonon: use the default voice here instead.
        // Options hidden in this build (cloud voice, phone voices) map to Readr's voice.
        val settings = TtsFeatures.sanitize(
            if (requested.voiceName == PhononTtsEngine.VoiceName && !phononEngine.isSupportedOnThisDevice) {
                requested.copy(voiceName = null)
            } else {
                requested
            }
        )
        val previousSettings = currentSettings
        val previousEngine = activeEngine
        val selected = selectEngine(settings)
        if (selected !== activeEngine) {
            when (val result = selected.initialize()) {
                is TtsEngineInitResult.Failure -> {
                    // Like Pocket-TTS: Phonon downloads its model during initialize(), and a failed
                    // download leaves a Failed status with a retry action in narration settings.
                    return Result.failure(IllegalStateException(result.error.toDisplayMessage()))
                }
                is TtsEngineInitResult.Success -> Unit
            }
            if (selected !== activeEngine) {
                activeEngine.stop()
                activeEngine = selected
            }
        }
        val result = activeEngine.applySettings(settings)
        if (result.isFailure) {
            if (activeEngine !== previousEngine) {
                activeEngine.stop()
                activeEngine = previousEngine
            }
            currentSettings = previousSettings
            return result
        }
        currentSettings = settings
        return Result.success(Unit)
    }

    override suspend fun speak(request: TtsSpeakRequest): Result<Unit> {
        return activeEngine.speak(request)
    }

    override suspend fun stop() {
        activeEngine.stop()
    }

    override fun shutdown() {
        androidEngine.shutdown()
        pocketEngine.shutdown()
        cloudEngine.shutdown()
        phononEngine.shutdown()
        activeEngine = androidEngine
    }

    private fun selectEngine(settings: NarrationSettings): TtsEngine {
        if (settings.useCloudTts && TtsFeatures.cloudVoice) return cloudEngine
        // A book saved with Phonon on another phone falls back to the default voice here.
        val phonon = settings.voiceName == PhononTtsEngine.VoiceName
        if (phonon && phononEngine.isSupportedOnThisDevice) return phononEngine
        if (settings.voiceName == PocketTtsEngine.VoiceName) return pocketEngine
        if (!TtsFeatures.systemVoices) return pocketEngine
        return if ((settings.voiceName == null || phonon) && pocketEngine.isModelBundled()) {
            pocketEngine
        } else {
            androidEngine
        }
    }

    private suspend fun TtsEngineInitResult.Success.withVisibleVoices(engine: TtsEngine): TtsEngineInitResult.Success {
        if (engine === cloudEngine) return this
        val voices = buildList {
            add(pocketEngine.voice())
            if (phononEngine.isSupportedOnThisDevice) add(phononEngine.voice())
            if (!TtsFeatures.systemVoices) return@buildList
            val androidResult = if (engine === androidEngine) {
                this@withVisibleVoices
            } else {
                androidEngine.initialize()
            }
            if (androidResult is TtsEngineInitResult.Success) {
                addAll(androidResult.voices)
            }
        }.distinctBy { it.voiceName }
        return copy(voices = voices)
    }

    private fun ReaderError.toDisplayMessage(): String {
        return when (this) {
            is ReaderError.Unknown -> message
            ReaderError.CorruptedPdf -> "This PDF appears to be corrupted and could not be opened."
            ReaderError.DocumentNotFound -> "The selected document is no longer available."
            ReaderError.EncryptedPdf -> "Encrypted PDFs are not supported without the password."
            ReaderError.ImageOnlyPdf -> "This looks like a scanned PDF without extractable text."
            ReaderError.MissingTtsEngine -> "No on-device Text-to-Speech engine is available."
            ReaderError.StoragePermissionDenied -> "Read permission for the selected document was denied."
            ReaderError.UnsupportedDocumentFormat -> "This document format is recognized but cannot be rendered on this device yet."
            ReaderError.UnsupportedLanguage -> "The selected TTS language or voice is not supported on this device."
        }
    }

    private sealed interface EngineInit {
        data class Success(
            val engine: TtsEngine,
            val result: TtsEngineInitResult.Success
        ) : EngineInit

        data class Failure(val result: TtsEngineInitResult.Failure) : EngineInit
    }
}
