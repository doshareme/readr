package labs.dx.playback.controller

import android.graphics.RectF
import com.google.common.truth.Truth.assertThat
import labs.dx.core.domain.model.PdfWord
import org.junit.Test

class WordTimingEstimatorTest {

    private fun words(vararg texts: String): List<PdfWord> = texts.mapIndexed { index, text ->
        PdfWord(
            text = text,
            normalizedText = text.lowercase(),
            pageIndex = 0,
            globalWordIndex = index,
            sentenceIndex = 0,
            paragraphIndex = 0,
            boundingBox = RectF(0f, 0f, 10f, 10f),
        )
    }

    @Test
    fun advancesThroughWordsAndHoldsOnLastWord() {
        val estimator = WordTimingEstimator(initialCharsPerSecond = 10.0)
        val segment = words("one", "two", "three.")
        estimator.begin(segment, nowMs = 0, speechRate = 1f)

        assertThat(estimator.wordAt(0)?.text).isEqualTo("one")
        // "one" weighs 4 (3 chars + space) -> ends at 0.4 s.
        assertThat(estimator.wordAt(500)?.text).isEqualTo("two")
        // Far past the end: stays on the last word until the engine moves on.
        assertThat(estimator.wordAt(60_000)?.text).isEqualTo("three.")
    }

    @Test
    fun fasterSpeechRateMovesFaster() {
        val estimator = WordTimingEstimator(initialCharsPerSecond = 10.0)
        estimator.begin(words("one", "two", "three"), nowMs = 0, speechRate = 2f)
        assertThat(estimator.wordAt(250)?.text).isEqualTo("two")
    }

    @Test
    fun completedSegmentCalibratesRate() {
        val estimator = WordTimingEstimator(initialCharsPerSecond = 10.0)
        val segment = words("a".repeat(29), "b".repeat(29)) // weight 60
        estimator.begin(segment, nowMs = 0, speechRate = 1f)
        estimator.finish(nowMs = 3_000, completed = true) // measured 20 chars/s
        assertThat(estimator.baseCharsPerSecond).isGreaterThan(10.0)
        assertThat(estimator.baseCharsPerSecond).isLessThan(20.0)
    }

    @Test
    fun interruptedSegmentDoesNotCalibrate() {
        val estimator = WordTimingEstimator(initialCharsPerSecond = 10.0)
        estimator.begin(words("a".repeat(29), "b".repeat(29)), nowMs = 0, speechRate = 1f)
        estimator.finish(nowMs = 3_000, completed = false)
        assertThat(estimator.baseCharsPerSecond).isEqualTo(10.0)
        assertThat(estimator.isActive).isFalse()
    }
}
