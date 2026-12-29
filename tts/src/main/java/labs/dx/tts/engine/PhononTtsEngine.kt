package labs.dx.tts.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.PhononTtsModelStatus
import labs.dx.core.domain.model.PhononTtsVoice
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.ReaderError
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Phonon 31M English runtime. Mirrors [PocketTtsEngine]: the model downloads on first use (pinned
 * Hugging Face revision, checksum-verified, staged then swapped in), voices download on demand,
 * and audio streams through a bounded PCM queue to a prebuffered AudioTrack. Importing a local
 * checkpoint folder is still supported for offline installs.
 */
@Singleton
class PhononTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelPacks: ModelPackInstaller,
) : TtsEngine {
    override val events: SharedFlow<TtsEvent> = MutableSharedFlow(extraBufferCapacity = 32)
    override val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus> get() = NoPocketModelStatus.state
    override val appliesSpeechRateLive: Boolean get() = true
    private val mutableEvents get() = events as MutableSharedFlow<TtsEvent>
    private val mutableModelStatus = MutableStateFlow<PhononTtsModelStatus>(PhononTtsModelStatus.NotInstalled)
    override val phononTtsModelStatus: StateFlow<PhononTtsModelStatus> get() = mutableModelStatus
    private val mutableVoices = MutableStateFlow<List<PhononTtsVoice>>(emptyList())
    override val phononTtsVoices: StateFlow<List<PhononTtsVoice>> get() = mutableVoices

    private val modelDir = File(context.filesDir, "phonon-31m-en")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelMutex = Mutex()
    private val voiceDownloadMutex = Mutex()
    private val playbackMutex = Mutex()
    private var runtime: PhononTTS? = null
    private var settings = NarrationSettings(voiceName = VoiceName, phononSpeaker = DefaultSpeaker)
    private var playbackJob: Job? = null
    private var stopFlag: AtomicBoolean? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var liveSpeed = 1f
    private var downloadingVoiceId: String? = null
    // Native calls must come from one thread at a time (see PhononTTS).
    private val nativeLock = Any()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    init {
        refreshVoiceOptions()
        if (validModel(modelDir)) mutableModelStatus.value = PhononTtsModelStatus.Ready
    }

    /** Import a folder selected with ACTION_OPEN_DOCUMENT_TREE. Uses staging + swap so an
     * interrupted or invalid import can never replace a working checkpoint. */
    suspend fun importModelTree(treeUri: Uri): Result<Unit> {
        stop()
        return withContext(Dispatchers.IO) {
        modelMutex.withLock {
            mutableModelStatus.value = PhononTtsModelStatus.Importing
            val staging = File(context.filesDir, "phonon-import-${System.nanoTime()}")
            try {
                staging.mkdirs()
                copyDocumentTree(treeUri, staging)
                val root = locateModelRoot(staging)
                    ?: error("Folder is missing config.json, tokenizer.json, or model weights.")
                val prepared = if (root == staging) staging else File(staging, "model-root").also {
                    check(root.renameTo(it)) { "Unable to prepare imported model folder." }
                }
                require(validModel(prepared)) { "This folder is not a complete Phonon checkpoint." }
                normalizeCatalogVoiceFiles(prepared)
                val backup = File(context.filesDir, "phonon-backup-${System.nanoTime()}")
                if (modelDir.exists()) check(modelDir.renameTo(backup)) { "Unable to replace the existing model." }
                if (!prepared.renameTo(modelDir)) {
                    backup.renameTo(modelDir)
                    error("Unable to install the imported model. Check available storage.")
                }
                backup.deleteRecursively()
                staging.deleteRecursively()
                synchronized(nativeLock) { runtime?.close(); runtime = null }
                refreshVoiceOptions()
                mutableModelStatus.value = PhononTtsModelStatus.Ready
                Result.success(Unit)
            } catch (error: Throwable) {
                staging.deleteRecursively()
                if (error is CancellationException) throw error
                val message = error.message ?: "Model import failed."
                mutableModelStatus.value = PhononTtsModelStatus.Failed(message)
                Result.failure(error)
            }
        }
        }
    }

    override suspend fun initialize(): TtsEngineInitResult = withContext(Dispatchers.IO) {
        if (!PhononCpuSupport.isSupported) {
            // Loading libptts_ffi.so on this CPU would crash the app (SIGILL), so never get that far,
            // and don't download a 65 MB model that can't run.
            mutableModelStatus.value = PhononTtsModelStatus.Failed(UnsupportedCpuMessage)
            return@withContext TtsEngineInitResult.Failure(ReaderError.Unknown(UnsupportedCpuMessage))
        }
        modelMutex.withLock {
            try {
                ensureModelInstalled()
                ensureVoiceAvailable(settings.phononSpeaker)
                val engine = synchronized(nativeLock) {
                    var engine = runtime
                    if (engine == null || settings.phononSpeaker !in engine.voices) {
                        engine?.close()
                        engine = createRuntime()
                        runtime = engine
                    }
                    val availableVoiceNames = engine.voices
                    val voice = settings.phononSpeaker.takeIf { it in availableVoiceNames }
                        ?: DefaultSpeaker.takeIf { it in availableVoiceNames }
                        ?: availableVoiceNames.firstOrNull { name -> name in VoiceCatalogByName }
                        ?: error("No supported English Phonon voice is available in the checkpoint.")
                    if (voice != settings.phononSpeaker) settings = settings.copy(phononSpeaker = voice)
                    engine.setVoice(voice)
                    engine
                }
                Log.i(Tag, "Phonon initialized voices=${engine.voices.size} speaker=${settings.phononSpeaker}")
                refreshVoiceOptions()
                mutableModelStatus.value = PhononTtsModelStatus.Ready
                TtsEngineInitResult.Success(listOf(voice()), supportsRangeCallbacks = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: UnsatisfiedLinkError) {
                Log.e(Tag, "Unable to load libptts_ffi", error)
                mutableModelStatus.value = PhononTtsModelStatus.Failed("Phonon native runtime is missing for this device.")
                TtsEngineInitResult.Failure(ReaderError.Unknown("Phonon native runtime is missing (libptts_ffi.so).", error))
            } catch (error: Throwable) {
                mutableModelStatus.value = PhononTtsModelStatus.Failed(error.message ?: "Unable to initialize Phonon.")
                Log.e(Tag, "Phonon initialization failed", error)
                TtsEngineInitResult.Failure(ReaderError.Unknown("Unable to initialize Phonon: ${error.message}", error))
            }
        }
    }

    override suspend fun applySettings(settings: NarrationSettings): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (settings.phononLanguage.lowercase() != "en") {
                return@withContext Result.failure(IllegalArgumentException("Phonon 31M supports English only."))
            }
            val speaker = settings.phononSpeaker.takeIf { it in VoiceCatalogByName } ?: DefaultSpeaker
            val normalizedSettings = settings.copy(phononLanguage = "en", phononSpeaker = speaker)
            val speakerChanged = this@PhononTtsEngine.settings.phononSpeaker != speaker
            if (speakerChanged) stop()
            modelMutex.withLock {
                this@PhononTtsEngine.settings = normalizedSettings
                // Speed is applied per utterance on the AudioTrack, so only a new speaker needs
                // the native runtime. Before the model exists, initialize() downloads it.
                if (validModel(modelDir) && (speakerChanged || runtime == null)) {
                    ensureVoiceAvailable(speaker)
                    synchronized(nativeLock) {
                        var engine = runtime
                        if (engine == null || speaker !in engine.voices) {
                            engine?.close()
                            engine = createRuntime()
                            runtime = engine
                        }
                        engine.setVoice(speaker)
                    }
                }
            }
            // Speed is a playback parameter, so a change applies to the audio now playing.
            val speed = normalizedSettings.speechRate.coerceIn(MinSpeechRate, MaxSpeechRate)
            if (speed != liveSpeed) {
                liveSpeed = speed
                activeTrack?.applySpeechRate(speed)
            }
            refreshVoiceOptions()
            Result.success(Unit)
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    override suspend fun speak(request: TtsSpeakRequest): Result<Unit> {
        val engine = runtime ?: return Result.failure(IllegalStateException("Phonon is not initialized yet. Select the Phonon voice to download its model."))
        if (request.text.isBlank()) return Result.failure(IllegalArgumentException("There is no text to read."))
        playbackMutex.withLock {
            stopActiveLocked(emitStopped = false)?.join()
            val cancelled = AtomicBoolean(false)
            stopFlag = cancelled
            playbackJob = scope.launch { generateAndPlay(engine, request, cancelled) }
        }
        return Result.success(Unit)
    }

    override suspend fun stop() {
        val job = playbackMutex.withLock { stopActiveLocked(emitStopped = true) }
        job?.join()
    }

    override fun shutdown() {
        scope.launch {
            val job = playbackMutex.withLock { stopActiveLocked(emitStopped = false) }
            job?.join()
            modelMutex.withLock { synchronized(nativeLock) { runtime?.close(); runtime = null } }
        }
    }

    private fun stopActiveLocked(emitStopped: Boolean): Job? {
        stopFlag?.set(true)
        val job = playbackJob
        job?.cancel()
        runCatching { activeTrack?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING }?.stop() }
        playbackJob = null
        activeTrack = null
        stopFlag = null
        if (emitStopped) mutableEvents.tryEmit(TtsEvent.Stopped)
        return job
    }

    /**
     * Same pipeline as Pocket-TTS: the native generator (producer) pushes 80 ms frames into a
     * bounded queue, a writer coroutine feeds the AudioTrack, and playback starts once
     * [PrebufferMs] of audio is buffered so early frames never underrun.
     */
    private suspend fun generateAndPlay(engine: PhononTTS, request: TtsSpeakRequest, cancelled: AtomicBoolean) {
        var track: AudioTrack? = null
        var writerJob: Job? = null
        val pcmQueue = ArrayBlockingQueue<FloatArray>(PcmQueueCapacity)
        val producerFinished = AtomicBoolean(false)
        val playbackStarted = AtomicBoolean(false)
        val writerFailure = AtomicReference<Throwable?>(null)
        val writtenSamples = AtomicInteger(0)
        val speed = settings.speechRate.coerceIn(MinSpeechRate, MaxSpeechRate)
        liveSpeed = speed
        try {
            track = createAudioTrack(SampleRate)
            check(track.state == AudioTrack.STATE_INITIALIZED) { "Android could not initialize audio output." }
            activeTrack = track
            if (speed != 1f) track.applySpeechRate(speed)
            val audio = track
            writerJob = scope.launch(Dispatchers.IO) {
                try {
                    while (!cancelled.get()) {
                        val samples = pcmQueue.poll(AudioQueuePollMs, TimeUnit.MILLISECONDS)
                        if (samples == null) {
                            if (producerFinished.get()) break
                            continue
                        }
                        val count = audio.writeFloatBlocking(samples, cancelled)
                        if (count <= 0) {
                            if (!cancelled.get()) throw IOException("AudioTrack rejected PCM samples (write=$count)")
                            break
                        }
                        val total = writtenSamples.addAndGet(count)
                        if (!playbackStarted.get() && total >= SampleRate * PrebufferMs / 1_000) {
                            audio.play()
                            playbackStarted.set(true)
                            mutableEvents.tryEmit(TtsEvent.Started(request.utteranceId))
                        }
                    }
                    // Short utterances may finish before the prebuffer fills.
                    if (!cancelled.get() && writtenSamples.get() > 0 && playbackStarted.compareAndSet(false, true)) {
                        audio.play()
                        mutableEvents.tryEmit(TtsEvent.Started(request.utteranceId))
                    }
                } catch (error: Throwable) {
                    if (!cancelled.get()) {
                        writerFailure.set(error)
                        cancelled.set(true)
                    }
                }
            }

            val generationStartedAt = SystemClock.elapsedRealtimeNanos()
            val timings = synchronized(nativeLock) {
                // Closed (shutdown, model import) while this utterance waited for the lock.
                if (engine !== runtime || cancelled.get()) return
                engine.speak(request.text) { samples ->
                    try {
                        var queued = false
                        while (!queued && !cancelled.get()) {
                            queued = pcmQueue.offer(samples, AudioQueuePollMs, TimeUnit.MILLISECONDS)
                        }
                        queued
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        false
                    }
                }
            }
            producerFinished.set(true)
            writerJob.join()
            writerFailure.get()?.let { throw it }
            if (cancelled.get() || !currentCoroutineContext().isActive) return
            waitForPlaybackToDrain(track, writtenSamples.get(), liveSpeed)
            val audioSeconds = writtenSamples.get().toDouble() / SampleRate
            val generationSeconds = (SystemClock.elapsedRealtimeNanos() - generationStartedAt) / 1_000_000_000.0
            val realTimeFactor = if (audioSeconds > 0.0) generationSeconds / audioSeconds else Double.NaN
            val underruns = track.underrunCount
            Log.i(
                Tag,
                "utterance=${request.utteranceId} ttfa=${"%.0f".format(timings.ttfaMs)}ms " +
                    "rtf=${"%.2f".format(realTimeFactor)} underruns=$underruns"
            )
            if (underruns > 0) Log.w(Tag, "AudioTrack reported $underruns underruns for ${request.utteranceId}")
            if (!cancelled.get()) mutableEvents.tryEmit(TtsEvent.Done(request.utteranceId))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (!cancelled.get() || writerFailure.get() != null) {
                cancelled.set(true)
                Log.e(Tag, "Phonon playback failed", error)
                mutableEvents.tryEmit(
                    TtsEvent.Error(request.utteranceId, ReaderError.Unknown("Phonon playback failed: ${error.message}", error))
                )
            }
        } finally {
            producerFinished.set(true)
            withContext(NonCancellable) { writerJob?.join() }
            releaseAudioTrack(track)
            if (activeTrack === track) activeTrack = null
            if (playbackJob === currentCoroutineContext()[Job]) playbackJob = null
            if (stopFlag === cancelled) stopFlag = null
        }
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            .takeIf { it > 0 } ?: (sampleRate * FloatBytesPerSample / 2)
        return AudioTrack(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build(),
            minBufferSize.coerceAtLeast(sampleRate * FloatBytesPerSample * AudioTrackBufferMs / 1_000),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
    }

    private fun AudioTrack.writeFloatBlocking(samples: FloatArray, stop: AtomicBoolean): Int {
        var totalWritten = 0
        while (totalWritten < samples.size && !stop.get()) {
            val written = write(samples, totalWritten, samples.size - totalWritten, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) return if (totalWritten > 0) totalWritten else written
            totalWritten += written
        }
        return totalWritten
    }

    private suspend fun waitForPlaybackToDrain(track: AudioTrack, targetSamples: Int, speed: Float) {
        if (targetSamples <= 0) return
        val estimatedMs = (targetSamples.toLong() * 1_000L / SampleRate / speed).toLong()
        val deadline = System.currentTimeMillis() + estimatedMs + DrainGraceMs
        while (
            track.playState == AudioTrack.PLAYSTATE_PLAYING &&
            track.playbackHeadPosition < targetSamples &&
            System.currentTimeMillis() < deadline
        ) {
            delay(DrainPollMs)
        }
    }

    private fun releaseAudioTrack(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING || track.playState == AudioTrack.PLAYSTATE_PAUSED) {
                track.pause()
                track.flush()
            }
        }
        runCatching { track.release() }
    }

    private fun createRuntime(): PhononTTS {
        check(PhononCpuSupport.isSupported) { UnsupportedCpuMessage }
        // Rayon reads this when the native runtime is initialized. Keep CPU use bounded.
        Os.setenv("RAYON_NUM_THREADS", NumThreads.toString(), true)
        return PhononTTS(modelDir.absolutePath, "en")
    }

    /** Downloads the pinned checkpoint into a staging folder, verifies it, then swaps it in.
     * Completed files survive a failed attempt, so a retry resumes where it stopped. */
    private suspend fun ensureModelInstalled() {
        if (validModel(modelDir)) {
            mutableModelStatus.value = PhononTtsModelStatus.Ready
            return
        }
        mutableModelStatus.value = PhononTtsModelStatus.Downloading
        if (installFromAssetPack()) return
        // Not installed from Google Play: download the same pinned files directly.
        val staging = File(context.filesDir, "$VoiceName.installing").apply { mkdirs() }
        try {
            val totalBytes = ModelFiles.sumOf { it.size }
            var completedBytes = 0L
            var lastUpdate = 0L
            for (file in ModelFiles) {
                val target = File(staging, file.name)
                if (!(target.isFile && target.length() == file.size)) {
                    downloadModelFile(file, target) { received ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= ProgressUpdateIntervalMs) {
                            lastUpdate = now
                            mutableModelStatus.value = PhononTtsModelStatus.DownloadProgress(completedBytes + received, totalBytes)
                        }
                    }
                }
                completedBytes += file.size
                mutableModelStatus.value = PhononTtsModelStatus.DownloadProgress(completedBytes, totalBytes)
            }
            // Keep voices already downloaded into a previous (e.g. imported) checkpoint.
            val previousVoices = File(modelDir, "voices")
            if (previousVoices.isDirectory && !File(staging, "voices").exists()) previousVoices.renameTo(File(staging, "voices"))
            check(validModel(staging)) { "Downloaded Phonon model is incomplete." }
            synchronized(nativeLock) { runtime?.close(); runtime = null }
            modelDir.deleteRecursively()
            if (!staging.renameTo(modelDir)) throw IOException("Unable to install the Phonon model. Check available storage.")
            refreshVoiceOptions()
            mutableModelStatus.value = PhononTtsModelStatus.Ready
        } catch (error: Throwable) {
            if (error is CancellationException) {
                mutableModelStatus.value = PhononTtsModelStatus.NotInstalled
                throw error
            }
            mutableModelStatus.value = PhononTtsModelStatus.Failed(
                "Unable to download the Phonon model. Check your connection and retry. Details: ${error.message ?: error.javaClass.simpleName}"
            )
            throw error
        }
    }

    /**
     * Installs the model and all 10 voices from the on-demand Play asset pack.
     * False when Play can't deliver it, so the caller downloads directly instead.
     */
    private suspend fun installFromAssetPack(): Boolean {
        val zip = modelPacks.fetchFile(AssetPackName, AssetPackZip) { downloaded, total ->
            mutableModelStatus.value = PhononTtsModelStatus.DownloadProgress(downloaded, total)
        } ?: return false
        mutableModelStatus.value = PhononTtsModelStatus.Importing
        val staging = File(context.filesDir, "$VoiceName.pack")
        return try {
            staging.deleteRecursively()
            ModelPackInstaller.unzip(zip, staging)
            check(validModel(staging)) { "Phonon asset pack is incomplete." }
            synchronized(nativeLock) { runtime?.close(); runtime = null }
            modelDir.deleteRecursively()
            if (!staging.renameTo(modelDir)) throw IOException("Unable to install the Phonon model. Check available storage.")
            modelPacks.release(AssetPackName)
            refreshVoiceOptions()
            mutableModelStatus.value = PhononTtsModelStatus.Ready
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(Tag, "Phonon asset pack install failed; downloading directly", error)
            mutableModelStatus.value = PhononTtsModelStatus.Downloading
            false
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun downloadModelFile(file: ModelFile, target: File, onProgress: (Long) -> Unit) {
        val partial = File(target.parentFile, "${target.name}.part")
        try {
            val request = Request.Builder().url(modelFileUrl(file.name)).header("User-Agent", "Readr-Android").get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("${file.name} download returned HTTP ${response.code}")
                val body = response.body ?: throw IOException("${file.name} download was empty")
                val digest = MessageDigest.getInstance("SHA-256")
                body.byteStream().use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var received = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > file.size) throw IOException("${file.name} is larger than expected")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            onProgress(received)
                        }
                        output.fd.sync()
                    }
                }
                if (partial.length() != file.size) throw IOException("${file.name} download is incomplete")
                file.sha256?.let { expected ->
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actual != expected) throw IOException("${file.name} failed its checksum")
                }
            }
            target.delete()
            if (!partial.renameTo(target)) throw IOException("Unable to store ${file.name}")
        } finally {
            partial.delete()
        }
    }

    /** False on CPUs without ARMv8.2 FP16 and dot-product support, where Phonon cannot run. */
    val isSupportedOnThisDevice: Boolean get() = PhononCpuSupport.isSupported

    fun voice(): NarrationVoice {
        val installed = validModel(modelDir)
        return NarrationVoice(
            voiceName = VoiceName,
            displayName = if (installed) "Phonon 31M · English (on device)" else "Phonon 31M · download on first use",
            localeTag = "en",
            requiresNetwork = false,
            isInstalled = installed,
        )
    }

    private fun voiceOptions(): List<PhononTtsVoice> = VoiceCatalog.map { voice ->
        val downloaded = File(modelDir, "voices/${voice.name}.safetensors").isFile ||
            (runtime?.voices?.contains(voice.name) == true)
        PhononTtsVoice(
            id = voice.name,
            displayName = voice.name,
            isDownloaded = downloaded,
            isDownloading = downloadingVoiceId == voice.name,
            errorMessage = voiceErrors[voice.name]
        )
    }

    private fun refreshVoiceOptions() {
        mutableVoices.value = voiceOptions()
    }

    private suspend fun ensureVoiceAvailable(name: String) = voiceDownloadMutex.withLock {
        val voice = VoiceCatalogByName[name] ?: error("Choose one of the 10 included English voices.")
        val existing = File(modelDir, "voices/${voice.name}.safetensors")
        if (existing.isFile) {
            voiceErrors.remove(name)
            refreshVoiceOptions()
            return
        }

        downloadingVoiceId = name
        voiceErrors.remove(name)
        refreshVoiceOptions()
        val targetDir = File(modelDir, "voices").apply { mkdirs() }
        val partial = File(targetDir, "${voice.name}.safetensors.part")
        try {
            val url = "https://huggingface.co/gradium/phonon-voices/resolve/main/voices/${voice.catalogId}.safetensors?download=true"
            val request = Request.Builder().url(url).header("User-Agent", "Readr-Android").build()
            val response = withContext(Dispatchers.IO) { httpClient.newCall(request).execute() }
            response.use {
                if (!it.isSuccessful) throw IOException("Voice download returned HTTP ${it.code}.")
                val body = it.body ?: throw IOException("The voice download was empty.")
                if (body.contentLength() > MaxVoiceBytes) throw IOException("The selected voice file is unexpectedly large.")
                body.byteStream().use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MaxVoiceBytes) throw IOException("The selected voice file is unexpectedly large.")
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
            }
            require(partial.length() > 128L) { "The downloaded voice file is incomplete." }
            if (!partial.renameTo(existing)) throw IOException("Unable to store the downloaded voice.")
        } catch (error: Throwable) {
            partial.delete()
            voiceErrors[name] = error.message ?: "Voice download failed. Check your connection and retry."
            throw error
        } finally {
            downloadingVoiceId = null
            refreshVoiceOptions()
        }
    }

    private fun validModel(dir: File): Boolean = dir.isDirectory && File(dir, "config.json").isFile &&
        File(dir, "tokenizer.json").isFile && dir.walkTopDown().any { it.isFile &&
            (it.name.endsWith(".gguf") || it.name.endsWith(".safetensors") || it.name.endsWith(".bin")) }

    private fun normalizeCatalogVoiceFiles(root: File) {
        val voiceDirs = listOf(File(root, "voices"), File(root, "embeddings"))
        VoiceCatalog.forEach { voice ->
            val wanted = File(root, "voices/${voice.name}.safetensors")
            if (wanted.isFile) return@forEach
            val source = voiceDirs.asSequence()
                .map { File(it, "${voice.catalogId}.safetensors") }
                .firstOrNull { it.isFile }
            if (source != null) {
                wanted.parentFile?.mkdirs()
                source.copyTo(wanted, overwrite = false)
            }
        }
    }

    private fun locateModelRoot(root: File): File? {
        if (validModel(root)) return root
        return root.walkTopDown().maxDepth(3).firstOrNull { it.isDirectory && validModel(it) }
    }

    private fun copyDocumentTree(treeUri: Uri, destination: File) {
        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        copyDirectory(treeUri, treeId, destination, 0, AtomicLong())
    }

    private fun copyDirectory(treeUri: Uri, documentId: String, target: File, depth: Int, copiedBytes: AtomicLong) {
        require(depth <= 8) { "Selected folder is nested too deeply." }
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        resolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val childId = cursor.getString(idCol)
                val name = File(cursor.getString(nameCol).orEmpty()).name
                require(name.isNotBlank() && name != "." && name != "..") { "Invalid model file name." }
                val output = File(target, name)
                if (cursor.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    output.mkdirs()
                    copyDirectory(treeUri, childId, output, depth + 1, copiedBytes)
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    resolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(output).use { out ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(copiedBytes.addAndGet(count.toLong()) <= MaxTotalModelBytes) {
                                    "The selected model folder is larger than the 1.5 GB import limit."
                                }
                                out.write(buffer, 0, count)
                            }
                        }
                    } ?: error("Unable to read $name")
                    require(output.length() <= MaxFileBytes) { "Model file $name exceeds the supported size." }
                }
            }
        } ?: error("Unable to access the selected model folder.")
    }

    companion object {
        const val Tag = "PhononTtsEngine"
        const val VoiceName = "phonon-31m-en"
        const val UnsupportedCpuMessage =
            "Phonon can’t run on this phone’s processor. Choose another voice."
        const val DefaultSpeaker = "Zoey"
        const val MaxFileBytes = 2L * 1024 * 1024 * 1024
        const val MaxTotalModelBytes = 1536L * 1024 * 1024
        const val MaxVoiceBytes = 4L * 1024 * 1024
        val SupportedLanguages = setOf("en")
        private const val SampleRate = 24_000
        private const val NumThreads = 2
        private const val MinSpeechRate = 0.5f
        private const val MaxSpeechRate = 2.0f
        private const val FloatBytesPerSample = 4
        private const val DrainGraceMs = 2_000L
        private const val DrainPollMs = 40L
        private const val AudioQueuePollMs = 100L
        private const val PrebufferMs = 350
        private const val AudioTrackBufferMs = 1_500
        /** Phonon emits 80 ms frames: 64 frames is about 5 s of lookahead. */
        private const val PcmQueueCapacity = 64
        private const val ProgressUpdateIntervalMs = 200L

        /** On-demand Play asset pack (module :phonon_tts_pack) and the zip inside it. */
        private const val AssetPackName = "phonon_tts"
        private const val AssetPackZip = "phonon-tts.zip"
        private const val ModelRepo = "gradium/phonon-31m-en"
        private const val ModelRevision = "a924866d9e6e2ad91fc3c797d3ef28587f021026"
        private fun modelFileUrl(name: String) = "https://huggingface.co/$ModelRepo/resolve/$ModelRevision/$name?download=true"
        private data class ModelFile(val name: String, val size: Long, val sha256: String? = null)
        /** What libptts_ffi loads: config, tokenizer, q8 weights (~65 MB) and the baked-in voice. */
        private val ModelFiles = listOf(
            ModelFile("config.json", 4_634, "b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85"),
            ModelFile("tokenizer.json", 277_967, "691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936"),
            ModelFile("default-voice.safetensors", 256_136, "dc537478eaadc1a5257fcda2e3501ab81e14c111a5d95a5838f350db2afd0f1a"),
            ModelFile("model.q8.gguf", 64_512_352, "a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae"),
        )
        private val voiceErrors = mutableMapOf<String, String>()
        private data class VoiceEntry(val name: String, val catalogId: String)
        private val VoiceCatalog = listOf(
            VoiceEntry("Zoey", "NbpkqMVS3CJeq2j8"),
            VoiceEntry("Juniper", "NIWIOv5vTi5eRMj8"),
            VoiceEntry("Everly", "vjFyp2BcCyTlUmYb"),
            VoiceEntry("Harper", "4SZHfMpw-p46Ywgs"),
            VoiceEntry("Hadley", "bXwrkHhURL1VFJdG"),
            VoiceEntry("Easton", "LMDIYE0Oa377Qh6Z"),
            VoiceEntry("Micah", "40QrMVgAxFiUnP9f"),
            VoiceEntry("Trevor", "0zLApsZfVLLNaEGl"),
            VoiceEntry("Russell", "_6Aslh2DxfmnRLmP"),
            VoiceEntry("Preston", "qIxlZ7Ei8KvWlyQH")
        )
        private val VoiceCatalogByName = VoiceCatalog.associateBy { it.name }
    }
}
