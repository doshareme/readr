package labs.dx.readr.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import labs.dx.readr.R

/**
 * Keeps narration running while Readr is in the background, with a media notification
 * (play/pause, previous/next paragraph, stop) and a media session for the lock screen,
 * Bluetooth and headset buttons. Narration itself stays in the reader; this service only
 * forwards controls through [NarrationMediaBridge].
 */
@AndroidEntryPoint
class NarrationMediaService : Service() {

    @Inject lateinit var bridge: NarrationMediaBridge

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var inForeground = false
    private var started = false
    private var noisyReceiverRegistered = false
    private var resumeOnFocusGain = false
    private var coverPath: String? = null
    private var cover: android.graphics.Bitmap? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Headphones unplugged or Bluetooth disconnected: pause like a music player.
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) bridge.commands?.pause()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                bridge.commands?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Speech is hard to follow ducked, so pause for calls and navigation prompts too.
                resumeOnFocusGain = bridge.state.value.playing
                bridge.commands?.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (resumeOnFocusGain) bridge.commands?.play()
                resumeOnFocusGain = false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        createChannel()
        session = MediaSessionCompat(this, "ReadrNarration").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { bridge.commands?.play() }
                override fun onPause() { bridge.commands?.pause() }
                override fun onStop() { bridge.commands?.stop() }
                override fun onSkipToNext() { bridge.commands?.nextParagraph() }
                override fun onSkipToPrevious() { bridge.commands?.previousParagraph() }
                override fun onCustomAction(action: String?, extras: android.os.Bundle?) {
                    if (action == ActionStop) bridge.commands?.stop()
                }
            })
            setSessionActivity(contentIntent())
            isActive = true
        }
        bridge.state.onEach(::render).launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService() requires startForeground() promptly, even before state arrives.
        started = true
        if (!inForeground) goForeground(buildNotification(bridge.state.value))
        val commands = bridge.commands
        when (intent?.action) {
            ActionPlayPause -> commands?.playPause()
            ActionNext -> commands?.nextParagraph()
            ActionPrevious -> commands?.previousParagraph()
            ActionStop -> commands?.stop()
        }
        if (commands == null || !bridge.state.value.active) shutdown()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        releaseAudio()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    private fun render(state: NarrationMediaState) {
        // Until onStartCommand has called startForeground(), the service must not stop itself.
        if (!started) return
        if (!state.active) {
            shutdown()
            return
        }
        val art = coverFor(state.coverPath)
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, art)
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, state.title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, state.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, state.subtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, state.subtitle)
                .build()
        )
        var actions = PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_STOP
        if (state.canSkip) {
            actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        }
        val playbackState = when {
            state.preparing -> PlaybackStateCompat.STATE_BUFFERING
            state.playing -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(playbackState, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, if (state.playing) 1f else 0f)
                .addCustomAction(ActionStop, "Stop", R.drawable.ic_media_stop)
                .build()
        )
        if (state.playing || state.preparing) holdAudio() else releaseWakeLock()
        val notification = buildNotification(state)
        if (inForeground) {
            getSystemService(NotificationManager::class.java).notify(NotificationId, notification)
        } else {
            goForeground(notification)
        }
    }

    private fun buildNotification(state: NarrationMediaState): Notification {
        val playing = state.playing || state.preparing
        val builder = NotificationCompat.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_notification_readr)
            .setContentTitle(state.title.ifBlank { getString(R.string.app_name) })
            .setContentText(state.subtitle)
            .setLargeIcon(coverFor(state.coverPath))
            .setContentIntent(contentIntent())
            .setDeleteIntent(serviceIntent(ActionStop))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(playing)
        val compact = mutableListOf<Int>()
        if (state.canSkip) {
            builder.addAction(R.drawable.ic_media_previous, "Previous paragraph", serviceIntent(ActionPrevious))
            compact += 0
        }
        compact += compact.size
        builder.addAction(
            if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play,
            if (playing) "Pause" else "Play",
            serviceIntent(ActionPlayPause)
        )
        if (state.canSkip) {
            builder.addAction(R.drawable.ic_media_next, "Next paragraph", serviceIntent(ActionNext))
            compact += compact.size
        }
        builder.addAction(R.drawable.ic_media_stop, "Stop", serviceIntent(ActionStop))
        builder.setStyle(
            MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(*compact.toIntArray())
        )
        return builder.build()
    }

    /** Decodes the cover once per book, scaled down to keep the media session small. */
    private fun coverFor(path: String?): android.graphics.Bitmap? {
        if (path == coverPath) return cover
        coverPath = path
        cover = path?.let {
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(it, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= CoverSizePx && bounds.outHeight / (sample * 2) >= CoverSizePx) sample *= 2
                android.graphics.BitmapFactory.decodeFile(it, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
        return cover
    }

    private fun goForeground(notification: Notification) {
        ServiceCompat.startForeground(
            this,
            NotificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
        inForeground = true
    }

    private fun shutdown() {
        releaseAudio()
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    private fun holdAudio() {
        if (focusRequest == null) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .setWillPauseWhenDucked(true)
                .build()
            audioManager.requestAudioFocus(request)
            focusRequest = request
        }
        if (!noisyReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        }
        // On-device voices generate speech between chunks while no audio plays; keep the CPU
        // running so narration does not stall with the screen off.
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Readr:Narration")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire(WakeLockTimeoutMs)
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
    }

    private fun releaseAudio() {
        releaseWakeLock()
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        // Keep focus while paused by a transient loss so playback can resume when it returns.
        if (!resumeOnFocusGain) {
            focusRequest?.let(audioManager::abandonAudioFocusRequest)
            focusRequest = null
        }
    }

    private fun contentIntent(): PendingIntent {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            ?: Intent()
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun serviceIntent(action: String): PendingIntent = PendingIntent.getService(
        this,
        action.hashCode(),
        Intent(this, NarrationMediaService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(ChannelId) != null) return
        manager.createNotificationChannel(
            NotificationChannel(ChannelId, "Narration", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Playback controls while Readr reads aloud"
                setShowBadge(false)
            }
        )
    }

    companion object {
        private const val ChannelId = "narration_playback"
        private const val NotificationId = 4107
        private const val WakeLockTimeoutMs = 30 * 60 * 1_000L
        private const val CoverSizePx = 320
        private const val ActionPlayPause = "labs.dx.readr.action.PLAY_PAUSE"
        private const val ActionNext = "labs.dx.readr.action.NEXT_PARAGRAPH"
        private const val ActionPrevious = "labs.dx.readr.action.PREVIOUS_PARAGRAPH"
        private const val ActionStop = "labs.dx.readr.action.STOP"

        /** Starts the service; call from the foreground when narration starts. */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, NarrationMediaService::class.java))
            }
        }
    }
}
