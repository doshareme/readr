package labs.dx.readr.ui.reader

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import kotlin.math.sqrt

/**
 * Hands-free page turns while the reader is open: a wave over the proximity sensor (next page)
 * and a tilt of the phone (right for the next page, left for the previous). [active] says whether a turn should
 * happen right now, e.g. not while a panel is open. Sensors are only registered while their
 * option is on; the accelerometer for [tilt] only while turns are [active].
 */
@Composable
internal fun HardwarePageTurns(
    wave: Boolean,
    tilt: Boolean,
    active: Boolean,
    onTurn: (forward: Boolean) -> Unit,
) {
    val turn by rememberUpdatedState(onTurn)
    val isActive by rememberUpdatedState(active)
    val view = LocalView.current

    if (tilt && active) {
        val context = LocalContext.current
        DisposableEffect(context, view) {
            val sensors = context.getSystemService(SensorManager::class.java)
            val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                ?: return@DisposableEffect onDispose { }
            val detector = TiltDetector()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val (x, y, z) = event.values
                    // Left and right of the screen as it is shown, whichever way the phone is turned.
                    val screenX = when (view.display?.rotation ?: Surface.ROTATION_0) {
                        Surface.ROTATION_90 -> -y
                        Surface.ROTATION_180 -> -x
                        Surface.ROTATION_270 -> y
                        else -> x
                    }
                    val direction = detector.onReading(screenX, x, y, z, SystemClock.elapsedRealtime())
                    if (direction != 0 && isActive) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        turn(direction > 0)
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            onDispose { sensors.unregisterListener(listener) }
        }
    }

    if (wave) {
        val context = LocalContext.current
        DisposableEffect(context) {
            val sensors = context.getSystemService(SensorManager::class.java)
            val proximity = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
                ?: return@DisposableEffect onDispose { }
            val nearBelow = minOf(proximity.maximumRange, 5f)
            val detector = WaveDetector()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val near = event.values[0] < nearBelow
                    if (detector.onReading(near, SystemClock.elapsedRealtime()) && isActive) {
                        // A wave has no touch to feel, so confirm it with a light tap.
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        turn(true)
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensors.registerListener(listener, proximity, SensorManager.SENSOR_DELAY_NORMAL)
            onDispose { sensors.unregisterListener(listener) }
        }
    }
}

/**
 * Flip to pause: laying the phone face down pauses narration, picking it back up resumes it, but
 * only if the flip was what paused it. The accelerometer is used only while narration is playing
 * or paused by a flip.
 */
@Composable
internal fun FlipToPause(
    enabled: Boolean,
    playing: Boolean,
    paused: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
) {
    var pausedByFlip by remember { mutableStateOf(false) }
    if (!playing && !paused && pausedByFlip) pausedByFlip = false
    val isPlaying by rememberUpdatedState(playing)
    val pause by rememberUpdatedState(onPause)
    val resume by rememberUpdatedState(onResume)
    val context = LocalContext.current
    val listening = enabled && (playing || pausedByFlip)
    DisposableEffect(listening, context) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!listening || accelerometer == null) return@DisposableEffect onDispose { }
        val detector = FlipDetector()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = event.values
                when (detector.onReading(x, y, z, SystemClock.elapsedRealtime())) {
                    FlipDetector.Facing.Down -> if (isPlaying) {
                        pausedByFlip = true
                        pause()
                    }
                    FlipDetector.Facing.Up -> if (pausedByFlip && !isPlaying) {
                        pausedByFlip = false
                        resume()
                    }
                    else -> Unit
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { sensors.unregisterListener(listener) }
    }
}

/**
 * Recognises a quick wave over the proximity sensor: near, then clear again within [maxMs].
 * Being covered for longer (a pocket, a hand resting on the phone) is not a wave.
 */
internal class WaveDetector(
    private val minMs: Long = 40,
    private val maxMs: Long = 900,
    private val cooldownMs: Long = 700,
) {
    private var nearSince = -1L
    private var lastWave = Long.MIN_VALUE / 2

    /** Feeds one reading; true when it completes a wave. */
    fun onReading(near: Boolean, nowMs: Long): Boolean {
        if (near) {
            if (nearSince < 0) nearSince = nowMs
            return false
        }
        val start = nearSince
        nearSince = -1
        if (start < 0) return false
        val held = nowMs - start
        if (held !in minMs..maxMs || nowMs - lastWave < cooldownMs) return false
        lastWave = nowMs
        return true
    }
}

/**
 * Recognises a deliberate tip of the phone to one side, from gravity along the screen's
 * horizontal axis ([screenX], m/s²; tipping the right edge down makes it negative).
 *
 * The resting angle the phone is held at is learnt slowly, so reading at any angle works. A tip
 * counts once it goes [thresholdMs2] past that angle and stays there for [holdMs]; it then has to
 * come back near the resting angle before another tip counts, so holding the phone tilted turns
 * one page, not many. Readings while the phone is shaken or swung (gravity far from 1 g) are
 * ignored.
 */
internal class TiltDetector(
    private val thresholdMs2: Float = 3.4f,
    private val rearmMs2: Float = 1.6f,
    private val holdMs: Long = 60,
    private val cooldownMs: Long = 450,
) {
    private var baseline = Float.NaN
    private var lastTime = -1L
    private var pendingSince = -1L
    private var pendingDirection = 0
    private var armed = true
    private var lastTurn = Long.MIN_VALUE / 2
    private var lastDirection = 0

    /** Feeds one reading; returns +1 for a tip to the right (next), -1 to the left, else 0. */
    fun onReading(screenX: Float, x: Float, y: Float, z: Float, nowMs: Long): Int {
        val g = sqrt(x * x + y * y + z * z)
        val dt = if (lastTime < 0) 0L else nowMs - lastTime
        lastTime = nowMs
        if (g < 7.5f || g > 12f) {
            pendingSince = -1
            return 0
        }
        if (baseline.isNaN()) {
            baseline = screenX
            return 0
        }
        val offset = screenX - baseline
        if (!armed) {
            if (kotlin.math.abs(offset) < rearmMs2) armed = true
            // The resting angle keeps adapting while the phone is held still.
            if (armed) learn(screenX, dt)
            return 0
        }
        val direction = when {
            offset <= -thresholdMs2 -> 1
            offset >= thresholdMs2 -> -1
            else -> 0
        }
        if (direction == 0) {
            pendingSince = -1
            learn(screenX, dt)
            return 0
        }
        if (direction != pendingDirection || pendingSince < 0) {
            pendingDirection = direction
            pendingSince = nowMs
            return 0
        }
        if (nowMs - pendingSince < holdMs || nowMs - lastTurn < cooldownMs) return 0
        // Swinging back past the resting angle after a tip is not a tip the other way.
        if (direction == -lastDirection && nowMs - lastTurn < ReverseGuardMs) return 0
        armed = false
        pendingSince = -1
        lastTurn = nowMs
        lastDirection = direction
        return direction
    }

    private companion object {
        const val ReverseGuardMs = 900L
    }

    private fun learn(screenX: Float, dtMs: Long) {
        // About a 1.5 s time constant: slow enough that a quick tip barely moves it.
        val alpha = (dtMs / 1500f).coerceIn(0f, 1f)
        baseline += (screenX - baseline) * alpha
    }
}

/**
 * Tells face down from face up using gravity, once the phone has held still that way for
 * [holdMs]. Readings taken while the phone is being moved (gravity far from 1 g) are ignored.
 */
internal class FlipDetector(private val holdMs: Long = 700) {
    enum class Facing { Down, Up, Other }

    private var candidate = Facing.Other
    private var since = 0L
    private var settled = Facing.Other

    /** Feeds one accelerometer reading (m/s²); returns the new facing when it changes. */
    fun onReading(x: Float, y: Float, z: Float, nowMs: Long): Facing? {
        val g = sqrt(x * x + y * y + z * z)
        if (g < 7f || g > 12.5f) {
            candidate = Facing.Other
            since = nowMs
            return null
        }
        val facing = when {
            z < -8f -> Facing.Down
            z > 3f -> Facing.Up
            else -> Facing.Other
        }
        if (facing != candidate) {
            candidate = facing
            since = nowMs
            return null
        }
        if (nowMs - since < holdMs || facing == settled) return null
        settled = facing
        return facing
    }
}
