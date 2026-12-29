package labs.dx.tts.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlin.concurrent.read
import kotlin.concurrent.write
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.WaveData
import com.k2fsa.sherpa.onnx.WaveReader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.jvm.functions.Function1
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.PocketTtsSpeaker
import labs.dx.core.domain.model.PocketTtsLanguage

@Singleton
class PocketTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelPacks: ModelPackInstaller,
) : TtsEngine {
    override val events: SharedFlow<TtsEvent> = MutableSharedFlow(extraBufferCapacity = 64)
    private val mutableModelStatus = MutableStateFlow<PocketTtsModelStatus>(PocketTtsModelStatus.NotInstalled)
    override val pocketTtsModelStatus: StateFlow<PocketTtsModelStatus> get() = mutableModelStatus
    override val appliesSpeechRateLive: Boolean get() = true

    private val mutableEvents = events as MutableSharedFlow<TtsEvent>
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initMutex = Mutex()
    /**
     * Native generation holds the read lock; releasing the native engine takes the write lock.
     * Without it, leaving the reader mid-sentence freed the model while a generation call was
     * still running on the producer thread (SIGSEGV in OfflineTts.generateWithConfigImpl).
     */
    private val nativeLock = java.util.concurrent.locks.ReentrantReadWriteLock()
    private val playbackMutex = Mutex()
    private val speakerDownloadMutex = Mutex()

    private var currentSettings = NarrationSettings(voiceName = VoiceName, localeTag = LocaleTag)
    private var tts: OfflineTts? = null
    private var referenceWave: WaveData? = null
    private var activeJob: Job? = null
    @Volatile private var activeAudioTrack: AudioTrack? = null
    /** Playback speed of the running session; changed live when the user moves the speed slider. */
    @Volatile private var liveSpeed = 1f
    private var activeStopFlag: AtomicBoolean? = null
    private var activeSession: PlaybackSession? = null
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val modelDirectory = File(context.filesDir, ModelDir)

    fun isModelBundled(): Boolean {
        val available = RequiredModelFiles.all { File(modelDirectory, it).isFile } ||
            RequiredAssetPaths.all(::assetExists)
        if (available) mutableModelStatus.value = PocketTtsModelStatus.Ready
        return available
    }

    fun voice(): NarrationVoice = NarrationVoice(
        voiceName = VoiceName,
        displayName = if (isModelBundled()) "Pocket-TTS · on device" else "Pocket-TTS · download on first use",
        localeTag = LocaleTag,
        requiresNetwork = false,
        isInstalled = isModelBundled(),
    )

    /** Whether a speaker sample is already available locally, bundled or downloaded. */
    fun isSpeakerSampleAvailable(speakerId: String): Boolean {
        val resource = SpeakerResources[speakerId] ?: return false
        if (resource.assetPath != null && assetExists(resource.assetPath)) return true
        val file = speakerSampleFile(resource)
        return file.isFile && file.length() > MinimumWaveBytes
    }

    override suspend fun initialize(): TtsEngineInitResult = withContext(Dispatchers.IO) {
        initMutex.withLock {
            if (tts != null && referenceWave != null) {
                return@withLock success()
            }
            try {
                ensureModelInstalled()
                val wave = readReferenceWave(currentSettings.pocketSpeakerId)
                val installedAsFiles = RequiredModelFiles.all { File(modelDirectory, it).isFile }
                val engine = OfflineTts(
                    assetManager = if (installedAsFiles) null else context.assets,
                    config = pocketConfig(currentSettings.pocketLanguage),
                )
                referenceWave = wave
                tts = engine
                Log.i(Tag, "Pocket-TTS initialized sampleRate=${engine.sampleRate()}")
                success()
            } catch (error: UnsatisfiedLinkError) {
                Log.w(Tag, "Unable to load sherpa-onnx JNI libraries", error)
                TtsEngineInitResult.Failure(
                    ReaderError.Unknown(
                        "Pocket-TTS native runtime is missing. Install sherpa-onnx Android JNI libraries in tts/src/main/jniLibs.",
                        error,
                    )
                )
            } catch (error: Throwable) {
                mutableModelStatus.value = PocketTtsModelStatus.Failed(
                    error.message ?: error.javaClass.simpleName
                )
                Log.e(Tag, "Unable to initialize Pocket-TTS", error)
                TtsEngineInitResult.Failure(
                    ReaderError.Unknown("Unable to initialize Pocket-TTS: ${error.message}", error)
                )
            }
        }
    }

    override suspend fun applySettings(settings: NarrationSettings): Result<Unit> {
        return try {
            val nextSpeakerId = settings.pocketSpeakerId.takeIf { it in SpeakerResources } ?: DefaultSpeakerId
            if (nextSpeakerId != currentSettings.pocketSpeakerId) {
                try {
                    ensureSpeakerSampleAvailable(nextSpeakerId)
                } catch (error: Throwable) {
                    mutableModelStatus.value = PocketTtsModelStatus.Failed(
                        "Unable to download the ${SpeakerResources.getValue(nextSpeakerId).speaker.displayName} voice sample. Check your connection and retry. Details: ${error.message ?: error.javaClass.simpleName}"
                    )
                    return Result.failure(error)
                }
            }
            initMutex.withLock {
                require(settings.pocketLanguage in ModelDirectories) {
                    "Pocket-TTS language '${settings.pocketLanguage}' is not available in this build"
                }
                if (settings.pocketLanguage != currentSettings.pocketLanguage && tts != null) {
                    releaseNative()
                    referenceWave = null
                }
                if (nextSpeakerId != currentSettings.pocketSpeakerId && tts != null) {
                    referenceWave = readReferenceWave(nextSpeakerId)
                }
                currentSettings = settings.copy(pocketSpeakerId = nextSpeakerId)
            }
            // Speed is a playback parameter here, so a change applies to the audio now playing.
            val speed = settings.speechRate.coerceIn(MinSpeechRate, MaxSpeechRate)
            if (speed != liveSpeed) {
                liveSpeed = speed
                activeAudioTrack?.applySpeechRate(speed)
            }
            Result.success(Unit)
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    override suspend fun speak(request: TtsSpeakRequest): Result<Unit> {
        val engine = tts ?: return Result.failure(IllegalStateException("Pocket-TTS is not initialized"))
        val wave = referenceWave ?: return Result.failure(IllegalStateException("Pocket-TTS reference voice is missing"))
        playbackMutex.withLock {
            // Follow-up chunk: hand it to the running session so it plays straight after the
            // current one, generated while the current one is still playing.
            val session = activeSession
            if (request.enqueue && session != null && activeJob?.isActive == true && session.offer(request)) {
                return Result.success(Unit)
            }
            stopActivePlaybackLocked(emitStopped = false)?.join()
            val newSession = PlaybackSession()
            activeSession = newSession
            activeStopFlag = newSession.stopFlag
            activeJob = scope.launch {
                runSession(engine, wave, request, newSession)
            }
        }
        return Result.success(Unit)
    }

    override suspend fun stop() {
        val playbackJob = playbackMutex.withLock {
            stopActivePlaybackLocked(emitStopped = true)
        }
        playbackJob?.join()
    }

    override fun shutdown() {
        scope.launch {
            val playbackJob = playbackMutex.withLock {
                stopActivePlaybackLocked(emitStopped = false)
            }
            playbackJob?.join()
            initMutex.withLock {
                releaseNative()
                referenceWave = null
            }
        }
    }

    private fun success(): TtsEngineInitResult.Success = TtsEngineInitResult.Success(
        voices = listOf(voice()),
        supportsRangeCallbacks = false,
    )

    /** One continuous playback: a single AudioTrack fed by consecutive utterances, so queued
     * chunks play back to back without the track being torn down in between. */
    private class PlaybackSession {
        val stopFlag = AtomicBoolean(false)
        private val pending = LinkedBlockingQueue<TtsSpeakRequest>()
        private var accepting = true

        /** Queues a follow-up request; false once the session has decided to finish. */
        fun offer(request: TtsSpeakRequest): Boolean = synchronized(this) {
            if (!accepting) return false
            pending.offer(request)
        }

        fun poll(): TtsSpeakRequest? = synchronized(this) { pending.poll() }

        /** Takes a last queued request, or closes the session to new ones. */
        fun pollOrClose(): TtsSpeakRequest? = synchronized(this) {
            pending.poll() ?: run { accepting = false; null }
        }
    }

    private enum class MarkKind { Start, Segment, End }

    private sealed interface PcmItem {
        class Samples(val data: FloatArray) : PcmItem
        /** [start]/[end] are the segment's character range in the request text (Segment marks). */
        class Mark(val utteranceId: String, val kind: MarkKind, val start: Int = 0, val end: Int = 0) : PcmItem
    }

    private class PlaybackMark(val item: PcmItem.Mark, val frame: Long)

    /**
     * Live estimate of how fast this device generates speech and how well playback keeps up. The
     * engine is a singleton, so what one session learns tunes the next one from its first second.
     */
    private class AdaptiveTuning {
        /** Generation seconds per second of audio, smoothed. */
        @Volatile var rtf = InitialRtfEstimate
        /** Extra safety margin in seconds; grows with underruns, decays with clean utterances. */
        @Volatile var underrunPenalty = 0.0

        fun recordGeneration(genSeconds: Double, audioSeconds: Double) {
            if (audioSeconds < 0.3) return
            rtf = rtf * (1 - RtfSmoothing) + (genSeconds / audioSeconds) * RtfSmoothing
        }

        fun recordUnderruns(count: Int) {
            underrunPenalty = min(MaxUnderrunPenaltySeconds, underrunPenalty + count * UnderrunPenaltySeconds)
        }

        fun recordCleanUtterance() {
            underrunPenalty = max(0.0, underrunPenalty - UnderrunPenaltyDecaySeconds)
        }

        /** How much generated-but-unheard audio to allow before asking for more text. */
        fun lookaheadSeconds(): Double =
            (BaseLookaheadSeconds + 20.0 * max(0.0, rtf - 0.5) + underrunPenalty)
                .coerceIn(BaseLookaheadSeconds, MaxLookaheadSeconds)

        /**
         * Audio to have ready before playback starts. The next piece can only play once the model
         * has generated all of it, so starting on a sliver of audio underruns on the second piece;
         * slower devices (or recent underruns) wait for a little more.
         */
        fun startBufferMs(): Int =
            (BaseStartBufferMs + 3_000.0 * max(0.0, rtf - 0.6) + underrunPenalty * 200).toInt()
                .coerceIn(BaseStartBufferMs, MaxStartBufferMs)

        /** AudioTrack buffer at session start; grown further live on underruns. */
        fun trackBufferMs(): Int =
            (BaseTrackBufferMs + underrunPenalty * 250).toInt().coerceIn(BaseTrackBufferMs, AudioTrackCapacityMs)

        /** Whether enough audio is queued to regenerate a bad take before the listener catches up. */
        fun canAffordRetry(bufferedSeconds: Double, expectedSeconds: Double): Boolean =
            bufferedSeconds > expectedSeconds * rtf * 1.3 + 0.5
    }

    private val tuning = AdaptiveTuning()

    /**
     * Joins takes into one continuous stream. Each take's dead air is trimmed; consecutive takes
     * are joined with an equal-power crossfade when there is no pause, or faded out and in around
     * a controlled pause (clause, sentence, paragraph), so pacing is even and joins never click.
     * The last [CrossfadeMs] of every take is held back until the next join.
     */
    private class PcmStitcher(private val sampleRate: Int, private val output: (PcmItem) -> Boolean) {
        private val fadeFrames = sampleRate * CrossfadeMs / 1_000
        private var tail: FloatArray? = null
        private var pendingStart: String? = null
        private var pendingSegment: PcmItem.Mark? = null
        private var pauseMs = 0
        private var emittedAnything = false
        val emittedFrames = AtomicLong(0)

        fun beginUtterance(utteranceId: String, pauseMs: Int) {
            pendingStart = utteranceId
            this.pauseMs = pauseMs
        }

        fun setPause(pauseMs: Int) {
            this.pauseMs = pauseMs
        }

        /** The next take starts a new phrase of the text; mark it where its audio begins. */
        fun beginSegment(utteranceId: String, start: Int, end: Int) {
            pendingSegment = PcmItem.Mark(utteranceId, MarkKind.Segment, start, end)
        }

        fun endUtterance(utteranceId: String): Boolean {
            pendingSegment = null
            // Keep Started/Done paired even if a take produced no audio.
            if (pendingStart == utteranceId) {
                pendingStart = null
                if (!output(PcmItem.Mark(utteranceId, MarkKind.Start))) return false
            }
            return output(PcmItem.Mark(utteranceId, MarkKind.End))
        }

        private fun emitPendingMarks(start: String?): Boolean {
            if (start != null && !output(PcmItem.Mark(start, MarkKind.Start))) return false
            val segment = pendingSegment ?: return true
            pendingSegment = null
            return output(segment)
        }

        /** A complete, checked take. Returns the trimmed audio, or null if the session stopped. */
        fun appendTake(audio: FloatArray): FloatArray? {
            val bounds = speechBounds(audio, sampleRate)
            if (bounds.isEmpty()) return FloatArray(0)
            val take = audio.copyOfRange(bounds.first, bounds.last + 1)
            val consumed = join(take) ?: return null
            val holdFrom = max(consumed, take.size - fadeFrames)
            if (holdFrom > consumed && !emit(take.copyOfRange(consumed, holdFrom))) return null
            tail = take.copyOfRange(holdFrom, take.size)
            return take
        }

        fun flush(): Boolean {
            val held = tail ?: return true
            tail = null
            fadeOut(held)
            return emit(held)
        }

        /** Emits the transition into [head]; returns how many samples of [head] it used. */
        private fun join(head: FloatArray): Int? {
            val previous = tail
            tail = null
            val start = pendingStart
            pendingStart = null
            var consumed = 0
            if (previous != null && pauseMs <= 0) {
                // Equal-power crossfade: the end of the last take overlaps the start of this one.
                val n = min(previous.size, head.size)
                val mixed = FloatArray(n) { i ->
                    val t = (i + 0.5) / n * Math.PI / 2
                    (previous[i] * kotlin.math.cos(t) + head[i] * kotlin.math.sin(t)).toFloat()
                }
                if (!emitPendingMarks(start)) return null
                if (!emit(mixed)) return null
                return n
            }
            if (previous != null) {
                fadeOut(previous)
                if (!emit(previous)) return null
            }
            if (emittedAnything && pauseMs > 0 && !emit(FloatArray(sampleRate * pauseMs / 1_000))) return null
            if (!emitPendingMarks(start)) return null
            fadeIn(head)
            return consumed
        }

        private fun emit(samples: FloatArray): Boolean {
            if (samples.isEmpty()) return true
            emittedAnything = true
            emittedFrames.addAndGet(samples.size.toLong())
            return output(PcmItem.Samples(samples))
        }

        private fun fadeIn(samples: FloatArray) {
            val n = min(fadeFrames, samples.size)
            for (i in 0 until n) samples[i] *= kotlin.math.sin((i + 0.5) / n * Math.PI / 2).toFloat()
        }

        private fun fadeOut(samples: FloatArray) {
            val n = min(fadeFrames, samples.size)
            val from = samples.size - n
            for (i in 0 until n) samples[from + i] *= kotlin.math.cos((i + 0.5) / n * Math.PI / 2).toFloat()
        }
    }

    /**
     * Producer: normalizes and splits each request into short pieces, synthesizes them one by one
     * and stitches them into one stream. Writer: feeds the AudioTrack and records where each
     * utterance starts and ends. Monitor: follows what is actually heard (AudioTrack timestamps,
     * so output latency such as Bluetooth is accounted for), emits Started/Done at each boundary,
     * and grows the track buffer when playback underruns.
     */
    private suspend fun runSession(
        engine: OfflineTts,
        wave: WaveData,
        firstRequest: TtsSpeakRequest,
        session: PlaybackSession,
    ) {
        val stopFlag = session.stopFlag
        val sampleRate = engine.sampleRate()
        val speed = currentSettings.speechRate.coerceIn(MinSpeechRate, MaxSpeechRate)
        liveSpeed = speed
        val pcmQueue = ArrayBlockingQueue<PcmItem>(PcmQueueCapacity)
        val marks = ConcurrentLinkedQueue<PlaybackMark>()
        val writtenFrames = AtomicLong(0)
        val playing = AtomicBoolean(false)
        val producerFinished = AtomicBoolean(false)
        // True while the producer has nothing to generate (waiting for text, or done): then
        // whatever is buffered should play rather than wait for the start buffer to fill.
        val producerIdle = AtomicBoolean(false)
        val writerFinished = AtomicBoolean(false)
        val writerFailure = AtomicReference<Throwable?>(null)
        val stitcher = PcmStitcher(sampleRate) { item -> pcmQueue.offerUntilStopped(item, stopFlag) }
        var audioTrack: AudioTrack? = null
        var writerJob: Job? = null
        var monitorJob: Job? = null
        var currentRequest: TtsSpeakRequest = firstRequest
        try {
            val track = createAudioTrack(sampleRate)
            audioTrack = track
            activeAudioTrack = track
            check(track.state == AudioTrack.STATE_INITIALIZED) { "Android could not initialize the audio output" }
            val prebufferMs = tuning.startBufferMs()
            val prebufferFrames = sampleRate.toLong() * prebufferMs / 1_000
            runCatching {
                // The track must be able to hold the whole start buffer before playback begins.
                val bufferMs = max(tuning.trackBufferMs(), prebufferMs + TrackHeadroomMs)
                track.bufferSizeInFrames = min(track.bufferCapacityInFrames, sampleRate * bufferMs / 1_000)
            }
            // Pocket-TTS ignores GenerationConfig.speed, so apply speed on playback (pitch kept).
            if (speed != 1f) track.applySpeechRate(speed)
            Log.i(
                Tag,
                "Session start: threads=$numThreads rtf≈${"%.2f".format(tuning.rtf)} prebuffer=${prebufferMs}ms " +
                    "lookahead=${"%.0f".format(tuning.lookaheadSeconds())}s trackBuffer=${track.bufferSizeInFrames * 1_000L / sampleRate}ms"
            )

            writerJob = scope.launch(Dispatchers.IO) {
                try {
                    while (!stopFlag.get()) {
                        val item = pcmQueue.poll(AudioQueuePollMs, TimeUnit.MILLISECONDS)
                        if (item == null) {
                            if (producerFinished.get()) break
                            // Nothing more is coming for now: play what we have.
                            if (!playing.get() && writtenFrames.get() > 0 && producerIdle.get()) startPlayback(track, playing)
                            continue
                        }
                        when (item) {
                            is PcmItem.Mark -> marks.add(PlaybackMark(item, writtenFrames.get()))
                            is PcmItem.Samples -> {
                                val data = item.data
                                var offset = 0
                                while (offset < data.size && !stopFlag.get()) {
                                    val count = track.write(data, offset, data.size - offset, AudioTrack.WRITE_BLOCKING)
                                    if (count < 0) throw IOException("AudioTrack rejected PCM samples (write=$count)")
                                    if (count == 0) {
                                        // A stopped track returns 0 once its buffer is full: that is enough to start.
                                        if (!playing.get()) startPlayback(track, playing) else Thread.sleep(5)
                                        continue
                                    }
                                    offset += count
                                    if (writtenFrames.addAndGet(count.toLong()) >= prebufferFrames && !playing.get()) {
                                        startPlayback(track, playing)
                                    }
                                }
                            }
                        }
                    }
                    if (!stopFlag.get() && !playing.get() && writtenFrames.get() > 0) startPlayback(track, playing)
                } catch (error: Throwable) {
                    if (!stopFlag.get()) {
                        writerFailure.set(error)
                        stopFlag.set(true)
                    }
                } finally {
                    writerFinished.set(true)
                }
            }

            monitorJob = scope.launch {
                val timestamp = android.media.AudioTimestamp()
                var drainDeadline = Long.MAX_VALUE
                var seenUnderruns = 0
                while (!stopFlag.get()) {
                    if (playing.get()) {
                        val heard = heardFrame(track, timestamp, sampleRate, liveSpeed)
                        while (true) {
                            val mark = marks.peek() ?: break
                            if (heard < mark.frame) break
                            marks.poll()
                            emitMark(mark)
                        }
                        val underruns = track.underrunCount
                        if (underruns > seenUnderruns) {
                            tuning.recordUnderruns(underruns - seenUnderruns)
                            seenUnderruns = underruns
                            // Trade latency for safety: give the track more room to absorb stalls.
                            runCatching {
                                track.bufferSizeInFrames = min(
                                    track.bufferCapacityInFrames,
                                    track.bufferSizeInFrames + sampleRate * TrackBufferGrowMs / 1_000,
                                )
                            }
                            Log.w(
                                Tag,
                                "Underrun #$underruns: trackBuffer=${track.bufferSizeInFrames * 1_000L / sampleRate}ms " +
                                    "lookahead=${"%.0f".format(tuning.lookaheadSeconds())}s"
                            )
                        }
                    }
                    if (writerFinished.get() && producerFinished.get()) {
                        if (marks.isEmpty()) break
                        if (drainDeadline == Long.MAX_VALUE) {
                            val remaining = writtenFrames.get() - (track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL)
                            drainDeadline = SystemClock.elapsedRealtime() +
                                (max(remaining, 0L) * 1_000L / sampleRate / liveSpeed).toLong() + DrainGraceMs
                        } else if (SystemClock.elapsedRealtime() > drainDeadline) {
                            // The head stalled; don't leave the controller waiting for Done forever.
                            while (true) emitMark(marks.poll() ?: break)
                            break
                        }
                    }
                    delay(MonitorPollMs)
                }
            }

            val bufferedSeconds = {
                val head = if (playing.get()) track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL else 0L
                (stitcher.emittedFrames.get() - head).toDouble() / sampleRate
            }
            // The last few seconds of audio already produced in the current paragraph. Each new
            // sentence is conditioned on it, so the voice carries on rather than restarting.
            var paragraphContext: FloatArray? = null
            var request: TtsSpeakRequest? = firstRequest
            while (request != null && !stopFlag.get()) {
                currentRequest = request
                if (!request.continuesParagraph) paragraphContext = null
                val underrunsBefore = track.underrunCount
                stitcher.beginUtterance(
                    request.utteranceId,
                    pauseMs = if (request.continuesParagraph) SentencePauseMs else ParagraphPauseMs,
                )
                // The whole paragraph arrives as one request (text context); it is cut into
                // phrases and each phrase is generated and streamed on its own.
                val segments = PocketTextSegmenter.segments(request.text)
                val startedAt = SystemClock.elapsedRealtimeNanos()
                var producedFrames = 0L
                var pieceCount = 0
                var previousPiece: String? = null
                val work = segments.flatMap { segment ->
                    val normalized = PocketTextNormalizer.normalize(segment.text)
                    if (normalized.none { it.isLetterOrDigit() }) emptyList()
                    else PocketTextSegmenter.split(normalized, MaxPieceChars).mapIndexed { i, piece -> Triple(segment, i, piece) }
                }
                for ((segment, indexInSegment, piece) in work) {
                    if (stopFlag.get()) break
                    if (previousPiece != null) {
                        stitcher.setPause(
                            when {
                                indexInSegment > 0 -> if (previousPiece.last() in ".!?") SentencePauseMs else ClausePauseMs
                                segment.breakBefore == SegmentBreak.Layout -> LayoutPauseMs
                                segment.breakBefore == SegmentBreak.Clause -> ClausePauseMs
                                else -> SentencePauseMs
                            }
                        )
                    }
                    if (indexInSegment == 0) stitcher.beginSegment(request.utteranceId, segment.start, segment.end)
                    previousPiece = piece
                    pieceCount++
                    // Keep generation a bounded distance ahead, even inside a long paragraph.
                    waitForLookaheadRoom(stopFlag, bufferedSeconds)
                    if (stopFlag.get()) break
                    val result = synthesizePiece(
                        engine = engine,
                        prompt = buildPrompt(wave.samples, paragraphContext),
                        piece = piece,
                        sampleRate = sampleRate,
                        stopFlag = stopFlag,
                        stitcher = stitcher,
                        // Before playback starts a retry only delays the start; after, only if covered.
                        retryAllowed = { expected -> !playing.get() || tuning.canAffordRetry(bufferedSeconds(), expected) },
                    )
                    producedFrames += result.frames
                    // Only a take that passed the check becomes context; never feed babble forward.
                    paragraphContext = if (result.good && result.audio != null) {
                        appendContext(paragraphContext, result.audio)
                    } else {
                        null
                    }
                }
                if (stopFlag.get()) break
                if (!stitcher.endUtterance(request.utteranceId)) break
                if (track.underrunCount == underrunsBefore) tuning.recordCleanUtterance()
                val genSeconds = (SystemClock.elapsedRealtimeNanos() - startedAt) / 1e9
                val audioSeconds = producedFrames.toDouble() / sampleRate
                Log.i(
                    Tag,
                    "utterance=${request.utteranceId} segments=${segments.size} pieces=$pieceCount audio=${"%.1f".format(audioSeconds)}s " +
                        "rtf=${"%.2f".format(if (audioSeconds > 0) genSeconds / audioSeconds else Double.NaN)} " +
                        "rtfAvg=${"%.2f".format(tuning.rtf)} buffered=${"%.1f".format(bufferedSeconds())}s " +
                        "underruns=${track.underrunCount}"
                )
                // Ask for the next chunk as soon as this one is generated, so generation keeps
                // running ahead of playback; hold back once enough audio is already waiting.
                waitForLookaheadRoom(stopFlag, bufferedSeconds)
                if (stopFlag.get()) break
                mutableEvents.tryEmit(TtsEvent.NeedsNext(request.utteranceId))
                producerIdle.set(true)
                request = awaitNextRequest(session, track, writtenFrames, pcmQueue, playing)
                producerIdle.set(false)
            }
            if (!stopFlag.get()) stitcher.flush()
            producerIdle.set(true)
            producerFinished.set(true)
            writerJob.join()
            writerFailure.get()?.let { throw it }
            monitorJob.join()
            if (track.underrunCount > 0) Log.w(Tag, "AudioTrack reported ${track.underrunCount} underruns this session")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (!stopFlag.get() || writerFailure.get() != null) {
                stopFlag.set(true)
                Log.e(Tag, "Pocket-TTS playback failed", error)
                mutableEvents.tryEmit(
                    TtsEvent.Error(
                        utteranceId = currentRequest.utteranceId,
                        error = ReaderError.Unknown("Pocket-TTS playback failed: ${error.message}", error),
                    )
                )
            }
        } finally {
            producerFinished.set(true)
            session.pollOrClose()
            withContext(kotlinx.coroutines.NonCancellable) {
                writerJob?.join()
            }
            monitorJob?.cancel()
            releaseAudioTrack(audioTrack)
            if (activeAudioTrack === audioTrack) activeAudioTrack = null
            if (activeJob === currentCoroutineContext()[Job]) activeJob = null
            if (activeStopFlag === stopFlag) activeStopFlag = null
            if (activeSession === session) activeSession = null
        }
    }

    /**
     * The frame the listener is hearing now. AudioTrack timestamps report when a frame actually
     * left the device (so Bluetooth and other output latency is included); playbackHeadPosition
     * only says what the mixer consumed, which runs ahead of the speaker.
     */
    private fun heardFrame(track: AudioTrack, timestamp: android.media.AudioTimestamp, sampleRate: Int, speed: Float): Long {
        val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        if (!track.getTimestamp(timestamp)) return head
        val elapsedNs = max(0L, System.nanoTime() - timestamp.nanoTime)
        val estimate = timestamp.framePosition + (elapsedNs * sampleRate * speed / 1e9).toLong()
        return estimate.coerceIn(0L, head)
    }

    private fun startPlayback(track: AudioTrack, playing: AtomicBoolean) {
        if (playing.compareAndSet(false, true)) track.play()
    }

    private fun emitMark(mark: PlaybackMark) {
        val item = mark.item
        when (item.kind) {
            MarkKind.Start -> mutableEvents.tryEmit(TtsEvent.Started(item.utteranceId))
            // Moves the highlight to the phrase now being heard.
            MarkKind.Segment -> mutableEvents.tryEmit(TtsEvent.Range(item.utteranceId, item.start, item.end))
            MarkKind.End -> mutableEvents.tryEmit(TtsEvent.Done(item.utteranceId))
        }
    }

    private suspend fun waitForLookaheadRoom(stopFlag: AtomicBoolean, bufferedSeconds: () -> Double) {
        while (!stopFlag.get()) {
            if (bufferedSeconds() <= tuning.lookaheadSeconds()) return
            delay(NextRequestPollMs)
        }
    }

    /** Waits for the controller's follow-up request until everything written has been played. */
    private suspend fun awaitNextRequest(
        session: PlaybackSession,
        track: AudioTrack,
        writtenFrames: AtomicLong,
        pcmQueue: ArrayBlockingQueue<PcmItem>,
        playing: AtomicBoolean,
    ): TtsSpeakRequest? {
        while (!session.stopFlag.get()) {
            session.poll()?.let { return it }
            val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            val drained = pcmQueue.isEmpty() && playing.get() && head >= writtenFrames.get()
            if (drained) return session.pollOrClose()
            delay(NextRequestPollMs)
        }
        return null
    }

    private class PieceResult(val frames: Long, val audio: FloatArray?, val good: Boolean)

    /**
     * Synthesizes one piece into [stitcher]. Every piece is buffered and checked before anyone
     * hears it: a runaway (the model missed the end of the sentence and babbles) or a truncated
     * take is regenerated with another seed, when [retryAllowed] says the queued audio can cover
     * the time. (sherpa-onnx generates a whole sentence before decoding any of it, so streaming
     * a piece would save only decode time; checking it is worth more.)
     */
    private fun synthesizePiece(
        engine: OfflineTts,
        prompt: FloatArray,
        piece: String,
        sampleRate: Int,
        stopFlag: AtomicBoolean,
        stitcher: PcmStitcher,
        retryAllowed: (expectedSeconds: Double) -> Boolean,
    ): PieceResult {
        val expectedSeconds = max(MinExpectedSeconds, piece.length / CharsPerSecond)
        val maxSeconds = expectedSeconds * RunawayFactor + RunawayGraceSeconds
        val maxFrames = ceil(maxSeconds * LatentFramesPerSecond).toInt() + FramesAfterEos
        val baseSeed = voiceSeed(currentSettings.pocketSpeakerId)
        val attempts = listOf(baseSeed to Temperature, baseSeed + RetrySeedOffset to RetryTemperature)
        var best: FloatArray? = null
        var bestError = Double.MAX_VALUE
        for ((attempt, settings) in attempts.withIndex()) {
            val (seed, temperature) = settings
            val chunks = ArrayList<FloatArray>()
            var frames = 0L
            val callback = NativeTtsChunkCallback { samples ->
                if (stopFlag.get()) return@NativeTtsChunkCallback StopGeneration
                frames += samples.size
                chunks += samples
                ContinueGeneration
            }
            val startedAt = SystemClock.elapsedRealtimeNanos()
            val generated = nativeLock.read {
                // The engine may have been released (shutdown, language change) since this began.
                if (engine !== tts || stopFlag.get()) return@read false
                engine.generateWithConfigAndCallback(
                    text = piece,
                    config = generationConfig(prompt, seed, temperature, maxFrames),
                    callback = callback as (FloatArray) -> Int,
                )
                true
            }
            if (!generated) return PieceResult(frames, null, good = false)
            val seconds = frames.toDouble() / sampleRate
            tuning.recordGeneration((SystemClock.elapsedRealtimeNanos() - startedAt) / 1e9, seconds)
            if (stopFlag.get()) return PieceResult(frames, null, good = false)

            val runaway = seconds >= maxSeconds * 0.97
            val truncated = piece.length >= MinCharsForTruncationCheck && seconds < expectedSeconds * TruncationFactor
            val audio = concat(chunks)
            if (!runaway && !truncated) {
                val take = stitcher.appendTake(audio) ?: return PieceResult(0L, null, good = false)
                return PieceResult(frames, take, good = true)
            }
            Log.w(
                Tag,
                "Bad take (attempt ${attempt + 1}, ${if (runaway) "runaway" else "truncated"} " +
                    "${"%.1f".format(seconds)}s vs ~${"%.1f".format(expectedSeconds)}s): \"${piece.take(60)}\""
            )
            val error = abs(seconds - expectedSeconds)
            if (error < bestError) {
                bestError = error
                best = audio
            }
            if (attempt + 1 < attempts.size && !retryAllowed(expectedSeconds)) {
                Log.w(Tag, "Not enough audio queued to retry without a gap; keeping the best take")
                break
            }
        }
        val fallback = best ?: return PieceResult(0L, null, good = false)
        stitcher.appendTake(fallback)
        return PieceResult(fallback.size.toLong(), null, good = false)
    }

    /**
     * Voice prompt for one piece. sherpa-onnx keeps only the first [MaxReferenceSeconds] of the
     * prompt, so the anchor (start of the speaker's reference clip, which keeps the identity) comes
     * first and the paragraph context (the end of the audio just produced) comes last, where the
     * model continues from it.
     */
    private fun buildPrompt(reference: FloatArray, context: FloatArray?): FloatArray {
        if (context == null || context.isEmpty()) return reference
        val anchor = min(reference.size, PocketSampleRate * AnchorSeconds)
        val gap = PocketSampleRate * PromptGapMs / 1_000
        val out = FloatArray(anchor + gap + context.size)
        reference.copyInto(out, 0, 0, anchor)
        context.copyInto(out, anchor + gap)
        return out
    }

    /** Keeps the last [ContextSeconds] of paragraph audio (takes arrive already trimmed). */
    private fun appendContext(context: FloatArray?, take: FloatArray): FloatArray {
        val combined = if (context == null) take else context + take
        val max = PocketSampleRate * ContextSeconds
        return if (combined.size <= max) combined else combined.copyOfRange(combined.size - max, combined.size)
    }

    private fun generationConfig(prompt: FloatArray, seed: Int, temperature: String, maxFrames: Int) = GenerationConfig(
        speed = 1f,
        referenceAudio = prompt,
        referenceSampleRate = PocketSampleRate,
        numSteps = DefaultNumSteps,
        extra = mapOf(
            "temperature" to temperature,
            "chunk_size" to ChunkSize,
            // A fixed seed gives every sentence the same sampling noise, so consecutive sentences
            // sound like one take instead of slightly different voices.
            "seed" to seed.toString(),
            "max_frames" to maxFrames.toString(),
            "frames_after_eos" to FramesAfterEos.toString(),
            "max_reference_audio_len" to MaxReferenceSeconds.toString(),
            // Pieces are already split by PocketTextSegmenter; stop sherpa re-splitting them.
            "max_char_in_sentence" to (MaxPieceChars + 60).toString(),
        ),
    )

    private fun voiceSeed(speakerId: String): Int = (speakerId.hashCode() and 0x7FFF_FFFF) % 1_000_000 + 1

    private fun concat(chunks: List<FloatArray>): FloatArray {
        val out = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    private fun <T> ArrayBlockingQueue<T>.offerUntilStopped(item: T, stopFlag: AtomicBoolean): Boolean {
        try {
            while (!stopFlag.get()) {
                if (offer(item, AudioQueuePollMs, TimeUnit.MILLISECONDS)) return true
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return false
    }

    /** Frees the native engine once no generation is running. Call with [initMutex] held. */
    private fun releaseNative() {
        activeStopFlag?.set(true)
        activeSession?.stopFlag?.set(true)
        nativeLock.write {
            tts?.release()
            tts = null
        }
    }

    private fun stopActivePlaybackLocked(emitStopped: Boolean): Job? {
        activeStopFlag?.set(true)
        activeSession?.stopFlag?.set(true)
        val playbackJob = activeJob
        playbackJob?.cancel()
        runCatching {
            activeAudioTrack?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING }?.stop()
        }
        activeJob = null
        activeAudioTrack = null
        activeStopFlag = null
        activeSession = null
        if (emitStopped) mutableEvents.tryEmit(TtsEvent.Stopped)
        return playbackJob
    }

    private fun pocketConfig(languageId: String): OfflineTtsConfig {
        require(languageId in ModelDirectories) { "Unsupported Pocket-TTS language: $languageId" }
        return OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                pocket = OfflineTtsPocketModelConfig(
                    lmFlow = modelPath(languageId, "lm_flow.int8.onnx"),
                    lmMain = modelPath(languageId, "lm_main.int8.onnx"),
                    encoder = modelPath(languageId, "encoder.onnx"),
                    decoder = modelPath(languageId, "decoder.int8.onnx"),
                    textConditioner = modelPath(languageId, "text_conditioner.onnx"),
                    vocabJson = modelPath(languageId, "vocab.json"),
                    tokenScoresJson = modelPath(languageId, "token_scores.json"),
                ),
                numThreads = numThreads,
                debug = false,
                provider = "cpu",
            ),
        )
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).takeIf { it > 0 } ?: (sampleRate * FloatBytesPerSample / 2)
        return AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .build(),
            // Allocate generously; the active size starts smaller and grows on underruns.
            minBufferSize.coerceAtLeast(sampleRate * FloatBytesPerSample * AudioTrackCapacityMs / 1_000),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
    }

    private fun releaseAudioTrack(audioTrack: AudioTrack?) {
        if (audioTrack == null) return
        runCatching {
            if (audioTrack.playState == AudioTrack.PLAYSTATE_PLAYING ||
                audioTrack.playState == AudioTrack.PLAYSTATE_PAUSED
            ) {
                audioTrack.pause()
                audioTrack.flush()
            }
        }
        runCatching { audioTrack.release() }
    }

    private suspend fun ensureModelInstalled() {
        if (RequiredModelFiles.all { File(modelDirectory, it).isFile }) {
            mutableModelStatus.value = PocketTtsModelStatus.Ready
            return
        }
        if (RequiredAssetPaths.all(::assetExists)) {
            mutableModelStatus.value = PocketTtsModelStatus.Ready
            return
        }
        mutableModelStatus.value = PocketTtsModelStatus.Downloading
        if (installFromAssetPack()) {
            mutableModelStatus.value = PocketTtsModelStatus.Ready
            return
        }
        // Not installed from Google Play: download the same pinned model directly.
        val request = Request.Builder().url(ModelUrl).build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Model download failed (HTTP ${response.code})")
                val body = response.body ?: throw IOException("Model download returned no data")
                val totalBytes = body.contentLength().takeIf { it > 0L }
                val archive = File(context.cacheDir, "$ModelDir.tar.bz2.part")
                try {
                    body.byteStream().use { input ->
                        FileOutputStream(archive).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = 0L
                            var lastUpdate = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                downloaded += count
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastUpdate >= ProgressUpdateIntervalMs || downloaded == totalBytes) {
                                    mutableModelStatus.value = PocketTtsModelStatus.DownloadProgress(downloaded, totalBytes)
                                    lastUpdate = now
                                }
                            }
                        }
                    }
                    mutableModelStatus.value = PocketTtsModelStatus.Extracting
                    extractModelArchive(archive)
                } finally {
                    archive.delete()
                }
            }
            if (!RequiredModelFiles.all { File(modelDirectory, it).isFile }) {
                modelDirectory.deleteRecursively()
                throw IOException("Downloaded Pocket-TTS model is incomplete")
            }
            mutableModelStatus.value = PocketTtsModelStatus.Ready
        } catch (error: Throwable) {
            mutableModelStatus.value = PocketTtsModelStatus.Failed(
                error.message ?: error.javaClass.simpleName
            )
            throw error
        }
    }

    /**
     * Installs the model and every speaker sample from the on-demand Play asset pack.
     * False when Play can't deliver it, so the caller downloads directly instead.
     */
    private suspend fun installFromAssetPack(): Boolean {
        val zip = modelPacks.fetchFile(AssetPackName, AssetPackZip) { downloaded, total ->
            mutableModelStatus.value = PocketTtsModelStatus.DownloadProgress(downloaded, total)
        } ?: return false
        mutableModelStatus.value = PocketTtsModelStatus.Extracting
        val staging = File(context.filesDir, "$ModelDir.pack")
        return try {
            staging.deleteRecursively()
            ModelPackInstaller.unzip(zip, staging)
            val model = File(staging, "model")
            if (!RequiredModelFiles.all { File(model, it).isFile }) throw IOException("Pocket-TTS asset pack is incomplete")
            modelDirectory.deleteRecursively()
            if (!model.renameTo(modelDirectory)) throw IOException("Unable to install Pocket-TTS model")
            val samples = File(context.filesDir, SpeakerSamplesDirectory).apply { mkdirs() }
            File(staging, "voices").listFiles()?.forEach { sample ->
                val target = File(samples, sample.name)
                if (!target.isFile) sample.renameTo(target)
            }
            modelPacks.release(AssetPackName)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(Tag, "Pocket-TTS asset pack install failed; downloading directly", error)
            mutableModelStatus.value = PocketTtsModelStatus.Downloading
            false
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun extractModelArchive(archive: File) {
        val staging = File(context.filesDir, "$ModelDir.installing")
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            FileInputStream(archive).use { fileInput ->
                BZip2CompressorInputStream(BufferedInputStream(fileInput)).use { bzInput ->
                    TarArchiveInputStream(bzInput).use { tar ->
                        var entry = tar.nextTarEntry
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (entry != null) {
                            val entryName = entry.name.replace('\\', '/')
                            val relative = entryName.removePrefix("$ModelDir/")
                            if (relative.isNotBlank() && !entry.isDirectory) {
                                val output = File(staging, relative).canonicalFile
                                if (!output.path.startsWith(staging.canonicalPath + File.separator)) {
                                    throw IOException("Invalid path in Pocket-TTS model archive")
                                }
                                output.parentFile?.mkdirs()
                                FileOutputStream(output).use { out ->
                                    while (true) {
                                        val count = tar.read(buffer)
                                        if (count < 0) break
                                        out.write(buffer, 0, count)
                                    }
                                }
                            }
                            entry = tar.nextTarEntry
                        }
                    }
                }
            }
            modelDirectory.deleteRecursively()
            if (!staging.renameTo(modelDirectory)) throw IOException("Unable to install Pocket-TTS model")
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun modelPath(languageId: String, fileName: String): String {
        val directory = ModelDirectories.getValue(languageId)
        val installedDirectory = File(context.filesDir, directory)
        return if (File(installedDirectory, fileName).isFile) {
            File(installedDirectory, fileName).absolutePath
        } else {
            "$directory/$fileName"
        }
    }

    private fun readReferenceWave(speakerId: String): WaveData = prepareReference(readRawReferenceWave(speakerId)).let {
        // Prompts are built at the model's rate (see buildPrompt), whatever path prepareReference took.
        if (it.sampleRate == PocketSampleRate) it else WaveData(resample(it.samples, it.sampleRate, PocketSampleRate), PocketSampleRate)
    }

    /**
     * Gives every call the same strong conditioning: trims leading/trailing silence, normalizes
     * loudness of the speech, and caps the clip at [MaxReferenceSeconds] of speech.
     */
    private fun prepareReference(wave: WaveData): WaveData {
        val samples = wave.samples
        val rate = wave.sampleRate
        if (samples.isEmpty() || rate <= 0) return wave
        val window = max(1, rate / 50) // 20 ms
        val windowCount = (samples.size + window - 1) / window
        val rms = FloatArray(windowCount) { w ->
            var sum = 0.0
            val from = w * window
            val to = min(samples.size, from + window)
            for (i in from until to) sum += samples[i] * samples[i]
            sqrt(sum / max(1, to - from)).toFloat()
        }
        val loudest = rms.maxOrNull() ?: return wave
        if (loudest <= 0f) return wave
        val threshold = max(SilenceFloor, loudest * SilenceRelative)
        val firstVoiced = rms.indexOfFirst { it >= threshold }.takeIf { it >= 0 } ?: return wave
        val lastVoiced = rms.indexOfLast { it >= threshold }
        val pad = rate / 10 // keep 100 ms of natural lead-in and tail
        val start = max(0, firstVoiced * window - pad)
        val end = min(samples.size, min((lastVoiced + 1) * window + pad, start + MaxReferenceSeconds * rate))
        val trimmed = samples.copyOfRange(start, end)

        var voicedSum = 0.0
        var voicedCount = 0
        for (w in firstVoiced..lastVoiced) {
            if (rms[w] >= threshold) { voicedSum += rms[w].toDouble() * rms[w]; voicedCount++ }
        }
        val voicedRms = if (voicedCount > 0) sqrt(voicedSum / voicedCount).toFloat() else loudest
        val peak = trimmed.maxOfOrNull { abs(it) } ?: 0f
        var gain = if (voicedRms > 0f) TargetReferenceRms / voicedRms else 1f
        if (peak > 0f) gain = min(gain, ReferencePeakLimit / peak)
        for (i in trimmed.indices) trimmed[i] *= gain
        Log.i(Tag, "Reference voice prepared: ${"%.1f".format(trimmed.size.toFloat() / rate)}s gain=${"%.2f".format(gain)}")
        // Resampled once to the model's rate, so generated audio can be appended to it as context.
        return WaveData(resample(trimmed, rate, PocketSampleRate), PocketSampleRate)
    }

    private fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        // Box low-pass before decimating, so downsampling does not alias.
        val source = if (fromRate > toRate) {
            val width = (fromRate + toRate - 1) / toRate
            FloatArray(input.size) { i ->
                var sum = 0f
                var count = 0
                for (j in max(0, i - width / 2)..min(input.lastIndex, i + width / 2)) { sum += input[j]; count++ }
                sum / count
            }
        } else input
        val outSize = (source.size.toLong() * toRate / fromRate).toInt()
        val step = fromRate.toDouble() / toRate
        return FloatArray(outSize) { i ->
            val pos = i * step
            val index = pos.toInt()
            val frac = (pos - index).toFloat()
            val a = source[min(index, source.lastIndex)]
            val b = source[min(index + 1, source.lastIndex)]
            a + (b - a) * frac
        }
    }

    private fun readRawReferenceWave(speakerId: String): WaveData {
        val resource = SpeakerResources[speakerId] ?: SpeakerResources.getValue(DefaultSpeakerId)
        val downloadedFile = speakerSampleFile(resource)
        val bundledFile = File(modelDirectory, "test_wavs/${resource.fileName}")
        return when {
            downloadedFile.isFile -> WaveReader.readWave(downloadedFile.absolutePath)
            bundledFile.isFile -> WaveReader.readWave(bundledFile.absolutePath)
            resource.assetPath != null -> WaveReader.readWave(context.assets, resource.assetPath)
            else -> throw IOException("The ${resource.speaker.displayName} voice sample is not available")
        }
    }

    private suspend fun ensureSpeakerSampleAvailable(speakerId: String) {
        val resource = SpeakerResources[speakerId] ?: return
        val remoteUrl = resource.remoteUrl ?: return
        val outputFile = speakerSampleFile(resource)
        if (outputFile.isFile && outputFile.length() > MinimumWaveBytes) return

        speakerDownloadMutex.withLock {
            if (outputFile.isFile && outputFile.length() > MinimumWaveBytes) return@withLock
            val previousStatus = mutableModelStatus.value
            mutableModelStatus.value = PocketTtsModelStatus.DownloadingSpeaker(resource.speaker.displayName)
            try {
                withContext(Dispatchers.IO) {
                    outputFile.parentFile?.mkdirs()
                    val partFile = File(outputFile.parentFile, "${outputFile.name}.part")
                    try {
                        val request = Request.Builder().url(remoteUrl).get().build()
                        httpClient.newBuilder()
                            .callTimeout(90, TimeUnit.SECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
                            .build()
                            .newCall(request)
                            .execute()
                            .use { response ->
                            if (!response.isSuccessful) {
                                throw IOException("Voice server returned HTTP ${response.code}")
                            }
                            val body = response.body ?: throw IOException("Voice server returned an empty response")
                            if (body.contentLength() > MaxSpeakerSampleBytes) {
                                throw IOException("Voice sample is larger than the allowed ${MaxSpeakerSampleBytes / 1_000_000} MB")
                            }
                            body.byteStream().use { input ->
                                FileOutputStream(partFile).use { output ->
                                    val buffer = ByteArray(16 * 1024)
                                    var totalBytes = 0L
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        totalBytes += count
                                        if (totalBytes > MaxSpeakerSampleBytes) {
                                            throw IOException("Voice sample exceeded the allowed download size")
                                        }
                                        output.write(buffer, 0, count)
                                    }
                                }
                            }
                        }
                        validateWaveFile(partFile)
                        outputFile.delete()
                        if (!partFile.renameTo(outputFile)) throw IOException("Unable to save the downloaded voice sample")
                    } finally {
                        partFile.delete()
                    }
                }
                mutableModelStatus.value = previousStatus
            } catch (error: CancellationException) {
                mutableModelStatus.value = previousStatus
                throw error
            } catch (error: Throwable) {
                mutableModelStatus.value = PocketTtsModelStatus.Failed(
                    "Unable to download the ${resource.speaker.displayName} voice sample. Check your connection and retry. Details: ${error.message ?: error.javaClass.simpleName}"
                )
                throw error
            }
        }
    }

    private fun speakerSampleFile(resource: SpeakerResource): File =
        File(File(context.filesDir, SpeakerSamplesDirectory), resource.fileName)

    private fun validateWaveFile(file: File) {
        if (file.length() <= MinimumWaveBytes) throw IOException("The downloaded voice sample is empty")
        FileInputStream(file).use { input ->
            val header = ByteArray(12)
            if (input.read(header) != header.size ||
                String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                throw IOException("The downloaded voice sample is not a valid WAV file")
            }
        }
    }

    private fun assetExists(path: String): Boolean {
        return try {
            context.assets.open(path).use { true }
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        private const val Tag = "PocketTtsEngine"
        const val VoiceName = "pocket-tts-local"
        val Speakers = listOf(
            PocketTtsSpeaker("bria", "Bria"),
            PocketTtsSpeaker("loona", "Loona"),
            PocketTtsSpeaker("hibiki", "Hibiki · French sample"),
            PocketTtsSpeaker("alba", "Alba", "Alba MacKenna · CC BY 4.0"),
            PocketTtsSpeaker("anna", "Anna", "CSTR VCTK · CC BY 4.0"),
            PocketTtsSpeaker("vera", "Vera", "CSTR VCTK · CC BY 4.0"),
            PocketTtsSpeaker("george", "George", "CSTR VCTK · CC BY 4.0"),
            PocketTtsSpeaker("jane", "Jane", "CSTR VCTK · CC BY 4.0"),
            PocketTtsSpeaker("marius", "Marius", "Kyutai voice donation · CC0"),
            PocketTtsSpeaker("javert", "Javert", "Kyutai voice donation · CC0"),
            PocketTtsSpeaker("bill_boerst", "Bill Boerst", "Voice-Zero · CC0"),
            PocketTtsSpeaker("caro_davy", "Caro Davy", "Voice-Zero · CC0"),
            PocketTtsSpeaker("peter_yearsley", "Peter Yearsley", "Voice-Zero · CC0"),
            PocketTtsSpeaker("stuart_bell", "Stuart Bell", "Voice-Zero · CC0"),
        )
        private const val SpeakerSamplesDirectory = "pocket-tts-voice-samples"
        private const val MaxSpeakerSampleBytes = 20L * 1024 * 1024
        private const val MinimumWaveBytes = 44L
        val Languages = listOf(
            PocketTtsLanguage("english", "English", true),
            PocketTtsLanguage("french", "French", false),
            PocketTtsLanguage("german", "German", false),
            PocketTtsLanguage("portuguese", "Portuguese", false),
            PocketTtsLanguage("italian", "Italian", false),
            PocketTtsLanguage("spanish", "Spanish", false),
            PocketTtsLanguage("dutch", "Dutch", false),
        )
        private const val DefaultSpeakerId = "bria"
        private const val LocaleTag = "en"
        private const val ModelDir = "sherpa-onnx-pocket-tts-int8-2026-01-26"
        /** On-demand Play asset pack (module :pocket_tts_pack) and the zip inside it. */
        private const val AssetPackName = "pocket_tts"
        private const val AssetPackZip = "pocket-tts.zip"
        private val ModelDirectories = mapOf("english" to ModelDir)
        private const val ModelUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$ModelDir.tar.bz2"
        private const val ReferenceAudioAsset = "$ModelDir/test_wavs/bria.wav"
        private const val DefaultNumSteps = 2
        /** Expressiveness. Paragraph continuity comes from context conditioning, not from a low value. */
        private const val Temperature = "0.75"
        private const val RetryTemperature = "0.5"
        private const val PocketSampleRate = 24_000
        private const val CrossfadeMs = 30
        private const val ClausePauseMs = 140
        private const val SentencePauseMs = 260
        private const val ParagraphPauseMs = 520
        private const val LayoutPauseMs = 340
        private const val InitialRtfEstimate = 0.8
        private const val RtfSmoothing = 0.2
        private const val UnderrunPenaltySeconds = 2.0
        private const val UnderrunPenaltyDecaySeconds = 0.25
        private const val MaxUnderrunPenaltySeconds = 12.0
        private const val BaseLookaheadSeconds = 8.0
        private const val MaxLookaheadSeconds = 30.0
        private const val BaseStartBufferMs = 1_500
        private const val MaxStartBufferMs = 5_000
        private const val BaseTrackBufferMs = 1_000
        private const val AudioTrackCapacityMs = 6_000
        private const val TrackHeadroomMs = 500
        private const val TrackBufferGrowMs = 250

        /**
         * Inference threads from the CPU layout: one per performance core (cores clocked within
         * 10% of the fastest), between 2 and 4. Measured on a 2+6-core phone, a third thread on an
         * efficiency core made generation ~35% slower, so efficiency cores are not counted.
         */
        private val numThreads: Int by lazy {
            val cores = Runtime.getRuntime().availableProcessors()
            val freqs = (0 until cores).mapNotNull { cpu ->
                runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
            }
            val top = freqs.maxOrNull()
            val performanceCores = if (top == null) 2 else freqs.count { it >= top * 0.9 }
            performanceCores.coerceIn(2, 4)
        }
        /** Seconds of the speaker's reference clip at the start of every prompt (identity anchor). */
        private const val AnchorSeconds = 6
        /** Seconds of the paragraph's own recent audio at the end of the prompt (continuity). */
        private const val ContextSeconds = 4
        private const val PromptGapMs = 150
        private const val RetrySeedOffset = 7_919
        private const val MaxPieceChars = 140
        /** English narration averages ~14 characters (incl. spaces) per second at 1x. */
        private const val CharsPerSecond = 14.0
        private const val MinExpectedSeconds = 0.8
        private const val RunawayFactor = 2.0
        private const val RunawayGraceSeconds = 1.0
        private const val TruncationFactor = 0.3
        private const val MinCharsForTruncationCheck = 25
        /** Pocket-TTS emits one 80 ms latent frame per step. */
        private const val LatentFramesPerSecond = 12.5
        private const val FramesAfterEos = 3
        private const val MaxReferenceSeconds = 10
        private const val SilenceFloor = 0.005f
        private const val SilenceRelative = 0.06f
        private const val TargetReferenceRms = 0.1f
        private const val ReferencePeakLimit = 0.95f
        private const val MonitorPollMs = 30L
        private const val NextRequestPollMs = 40L
        private const val ChunkSize = "15"
        private const val MinSpeechRate = 0.5f
        private const val MaxSpeechRate = 2.0f
        private const val ContinueGeneration = 1
        private const val StopGeneration = 0
        private const val FloatBytesPerSample = 4
        private const val DrainGraceMs = 2_000L
        private const val AudioQueuePollMs = 100L
        private const val PcmQueueCapacity = 64
        private const val ProgressUpdateIntervalMs = 200L

        private val RequiredAssetPaths = listOf(
            "$ModelDir/lm_flow.int8.onnx",
            "$ModelDir/lm_main.int8.onnx",
            "$ModelDir/encoder.onnx",
            "$ModelDir/decoder.int8.onnx",
            "$ModelDir/text_conditioner.onnx",
            "$ModelDir/vocab.json",
            "$ModelDir/token_scores.json",
            ReferenceAudioAsset,
        )
        private val RequiredModelFiles = listOf(
            "lm_flow.int8.onnx", "lm_main.int8.onnx", "encoder.onnx", "decoder.int8.onnx",
            "text_conditioner.onnx", "vocab.json", "token_scores.json",
            "test_wavs/bria.wav", "test_wavs/loona.wav", "test_wavs/sample_fr_hibiki_crepes.wav",
        )
        private data class SpeakerResource(
            val speaker: PocketTtsSpeaker,
            val fileName: String,
            val assetPath: String? = null,
            val remoteUrl: String? = null,
        )

        private const val VoiceRepoRevision = "323332d33f997de8394f24a193e1a76df720e01a"
        private fun voiceUrl(path: String) = "https://huggingface.co/kyutai/tts-voices/resolve/$VoiceRepoRevision/$path"
        private val SpeakerResources = Speakers.associate { speaker ->
            val config = when (speaker.id) {
                "bria" -> SpeakerResource(speaker, "bria.wav", assetPath = "$ModelDir/test_wavs/bria.wav")
                "loona" -> SpeakerResource(speaker, "loona.wav", assetPath = "$ModelDir/test_wavs/loona.wav")
                "hibiki" -> SpeakerResource(speaker, "sample_fr_hibiki_crepes.wav", assetPath = "$ModelDir/test_wavs/sample_fr_hibiki_crepes.wav")
                "alba" -> SpeakerResource(speaker, "alba.wav", remoteUrl = voiceUrl("alba-mackenna/casual.wav"))
                "anna" -> SpeakerResource(speaker, "anna.wav", remoteUrl = voiceUrl("vctk/p228_023_enhanced.wav"))
                "vera" -> SpeakerResource(speaker, "vera.wav", remoteUrl = voiceUrl("vctk/p229_023_enhanced.wav"))
                "george" -> SpeakerResource(speaker, "george.wav", remoteUrl = voiceUrl("vctk/p315_023_enhanced.wav"))
                "jane" -> SpeakerResource(speaker, "jane.wav", remoteUrl = voiceUrl("vctk/p339_023_enhanced.wav"))
                "marius" -> SpeakerResource(speaker, "marius.wav", remoteUrl = voiceUrl("voice-donations/Selfie.wav"))
                "javert" -> SpeakerResource(speaker, "javert.wav", remoteUrl = voiceUrl("voice-donations/Butter.wav"))
                "bill_boerst" -> SpeakerResource(speaker, "bill_boerst.wav", remoteUrl = voiceUrl("voice-zero/bill_boerst.wav"))
                "caro_davy" -> SpeakerResource(speaker, "caro_davy.wav", remoteUrl = voiceUrl("voice-zero/caro_davy.wav"))
                "peter_yearsley" -> SpeakerResource(speaker, "peter_yearsley.wav", remoteUrl = voiceUrl("voice-zero/peter_yearsley.wav"))
                "stuart_bell" -> SpeakerResource(speaker, "stuart_bell.wav", remoteUrl = voiceUrl("voice-zero/stuart_bell.wav"))
                else -> error("Missing Pocket-TTS speaker resource for ${speaker.id}")
            }
            speaker.id to config
        }
    }
}

/** Concrete Kotlin Function1 implementation; JNI resolves its typed invoke(FloatArray) method. */
private class NativeTtsChunkCallback(
    private val callback: (FloatArray) -> Int,
) : Function1<FloatArray, Int> {
    override fun invoke(samples: FloatArray): Int = callback(samples)
}

/**
 * The span of a take that holds speech: leading and trailing near-silence removed, with a short
 * pad kept on each side so word onsets and decays are not clipped. Empty if the take is silent.
 */
private fun speechBounds(audio: FloatArray, sampleRate: Int): IntRange {
    if (audio.isEmpty()) return IntRange.EMPTY
    val window = max(1, sampleRate / 100) // 10 ms
    var peak = 0f
    for (sample in audio) peak = max(peak, abs(sample))
    if (peak <= 0f) return IntRange.EMPTY
    val threshold = max(0.004f, peak * 0.05f)
    fun loud(from: Int): Boolean {
        val to = min(audio.size, from + window)
        var sum = 0.0
        for (i in from until to) sum += audio[i] * audio[i]
        return sqrt(sum / max(1, to - from)) >= threshold
    }
    var start = 0
    while (start < audio.size && !loud(start)) start += window
    if (start >= audio.size) return IntRange.EMPTY
    var end = audio.size
    while (end - window > start && !loud(end - window)) end -= window
    val first = max(0, start - sampleRate * 30 / 1_000)
    val last = min(audio.size, end + sampleRate * 60 / 1_000) - 1
    return first..last
}
