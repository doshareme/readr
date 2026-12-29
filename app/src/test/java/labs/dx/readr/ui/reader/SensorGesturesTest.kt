package labs.dx.readr.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorGesturesTest {
    @Test
    fun quickWaveTurnsThePage() {
        val wave = WaveDetector()
        assertFalse(wave.onReading(near = true, nowMs = 1_000))
        assertTrue(wave.onReading(near = false, nowMs = 1_250))
    }

    @Test
    fun beingCoveredIsNotAWave() {
        val wave = WaveDetector()
        wave.onReading(near = true, nowMs = 0)
        assertFalse(wave.onReading(near = false, nowMs = 5_000))
    }

    @Test
    fun clearReadingAloneIsNotAWave() {
        assertFalse(WaveDetector().onReading(near = false, nowMs = 100))
    }

    @Test
    fun wavesTooCloseTogetherCountOnce() {
        val wave = WaveDetector()
        wave.onReading(true, 0); assertTrue(wave.onReading(false, 200))
        wave.onReading(true, 300); assertFalse(wave.onReading(false, 500))
        wave.onReading(true, 1_200); assertTrue(wave.onReading(false, 1_400))
    }

    @Test
    fun faceDownOnceHeldStill() {
        val flip = FlipDetector(holdMs = 700)
        assertNull(flip.onReading(0f, 0f, -9.8f, 0))
        assertNull(flip.onReading(0f, 0f, -9.8f, 400))
        assertEquals(FlipDetector.Facing.Down, flip.onReading(0f, 0f, -9.8f, 800))
        // Reported once, not on every reading.
        assertNull(flip.onReading(0f, 0f, -9.8f, 1_200))
    }

    @Test
    fun pickedUpAfterFaceDown() {
        val flip = FlipDetector(holdMs = 700)
        flip.onReading(0f, 0f, -9.8f, 0); flip.onReading(0f, 0f, -9.8f, 800)
        flip.onReading(0f, 6f, 7.5f, 1_000)
        assertEquals(FlipDetector.Facing.Up, flip.onReading(0f, 6f, 7.5f, 1_800))
    }

    @Test
    fun movementIsIgnored() {
        val flip = FlipDetector(holdMs = 700)
        flip.onReading(0f, 0f, -9.8f, 0)
        flip.onReading(10f, 5f, -12f, 400) // shaking: far from 1 g
        assertNull(flip.onReading(0f, 0f, -9.8f, 800))
        assertEquals(FlipDetector.Facing.Down, flip.onReading(0f, 0f, -9.8f, 1_600))
    }
}

class TiltDetectorTest {
    private val g = 9.81f

    /** Feeds readings every 20 ms with the phone rolled so gravity along the screen is [screenX]. */
    private fun TiltDetector.feed(screenX: Float, fromMs: Long, toMs: Long): List<Int> {
        val out = mutableListOf<Int>()
        var t = fromMs
        while (t <= toMs) {
            val z = kotlin.math.sqrt((g * g - screenX * screenX).coerceAtLeast(0f))
            val r = onReading(screenX, screenX, 0f, z, t)
            if (r != 0) out += r
            t += 20
        }
        return out
    }

    @Test
    fun tipRightIsNextAndLeftIsPrevious() {
        val tilt = TiltDetector()
        assertEquals(emptyList<Int>(), tilt.feed(0f, 0, 1_000))
        assertEquals(listOf(1), tilt.feed(-5f, 1_020, 1_300))
        tilt.feed(0f, 1_320, 2_400)
        assertEquals(listOf(-1), tilt.feed(5f, 2_420, 2_700))
    }

    @Test
    fun holdingTiltedTurnsOnlyOnce() {
        val tilt = TiltDetector()
        tilt.feed(0f, 0, 1_000)
        assertEquals(listOf(1), tilt.feed(-5f, 1_020, 6_000))
    }

    @Test
    fun swingBackPastRestIsIgnored() {
        val tilt = TiltDetector()
        tilt.feed(0f, 0, 1_000)
        assertEquals(listOf(1), tilt.feed(-5f, 1_020, 1_200))
        tilt.feed(0f, 1_220, 1_260)
        assertEquals(emptyList<Int>(), tilt.feed(4f, 1_280, 1_500))
    }

    @Test
    fun readingAtAnAngleLearnsTheRestingPosition() {
        val tilt = TiltDetector()
        // Lying on one side in bed: gravity mostly along the screen, held steady.
        assertEquals(emptyList<Int>(), tilt.feed(-6f, 0, 8_000))
        assertEquals(listOf(-1), tilt.feed(-1.5f, 8_020, 8_300))
    }

    @Test
    fun shakingIsIgnored() {
        val tilt = TiltDetector()
        tilt.feed(0f, 0, 1_000)
        var t = 1_020L
        repeat(20) {
            assertEquals(0, tilt.onReading(-6f, -6f, 9f, 8f, t)) // ~13.5 m/s²: moving, not tilting
            t += 20
        }
    }
}
