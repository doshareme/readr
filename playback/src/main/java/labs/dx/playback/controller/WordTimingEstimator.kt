package labs.dx.playback.controller

import labs.dx.core.domain.model.PdfWord

/**
 * Estimates which word is being heard when the TTS engine only reports coarse progress: the
 * start of each chunk (cloud, Phonon) or of each sentence/clause (Pocket-TTS).
 *
 * Within a segment it walks through the words at a speaking rate measured in characters per
 * second, weighting each word by its length plus a pause after punctuation. When a segment
 * finishes (the next segment starts, or the engine reports Done), the real duration is used
 * to recalibrate the rate, so the estimate keeps adapting to the voice and speed in use. The
 * estimate never runs past the segment's last word: if it is ahead, it waits for the engine.
 */
internal class WordTimingEstimator(
    initialCharsPerSecond: Double = DefaultCharsPerSecond,
) {
    /** Calibrated speaking rate at speed 1.0. */
    var baseCharsPerSecond: Double = initialCharsPerSecond
        private set

    private var words: List<PdfWord> = emptyList()
    private var wordEnds: DoubleArray = DoubleArray(0)
    private var segmentStartMs = 0L
    private var anchorMs = 0L
    private var anchorWeight = 0.0
    private var rate = 1f
    private var rateChangedInSegment = false

    val isActive: Boolean get() = words.isNotEmpty()

    fun begin(segmentWords: List<PdfWord>, nowMs: Long, speechRate: Float) {
        words = segmentWords
        var total = 0.0
        wordEnds = DoubleArray(segmentWords.size) { index ->
            total += weightOf(segmentWords[index].text)
            total
        }
        segmentStartMs = nowMs
        anchorMs = nowMs
        anchorWeight = 0.0
        rate = speechRate.coerceAtLeast(0.1f)
        rateChangedInSegment = false
    }

    /** Ends the current segment. When [completed], its real duration recalibrates the rate. */
    fun finish(nowMs: Long, completed: Boolean) {
        if (completed && words.isNotEmpty() && !rateChangedInSegment) {
            val totalWeight = wordEnds.last()
            val elapsedSeconds = (nowMs - segmentStartMs) / 1_000.0
            if (totalWeight >= MinCalibrationWeight && elapsedSeconds >= MinCalibrationSeconds) {
                val measured = totalWeight / elapsedSeconds / rate
                if (measured in MinCharsPerSecond..MaxCharsPerSecond) {
                    baseCharsPerSecond = baseCharsPerSecond * (1 - CalibrationWeight) + measured * CalibrationWeight
                }
            }
        }
        words = emptyList()
        wordEnds = DoubleArray(0)
    }

    /** Speed changed mid-segment: continue from the current position at the new rate. */
    fun updateRate(speechRate: Float, nowMs: Long) {
        val newRate = speechRate.coerceAtLeast(0.1f)
        if (newRate == rate) return
        if (words.isNotEmpty()) {
            anchorWeight = positionAt(nowMs)
            anchorMs = nowMs
            rateChangedInSegment = true
        }
        rate = newRate
    }

    fun wordAt(nowMs: Long): PdfWord? {
        if (words.isEmpty()) return null
        val position = positionAt(nowMs)
        // First word whose end has not been reached yet; hold on the last word when ahead.
        var low = 0
        var high = wordEnds.size - 1
        while (low < high) {
            val mid = (low + high) ushr 1
            if (wordEnds[mid] <= position) low = mid + 1 else high = mid
        }
        return words[low]
    }

    private fun positionAt(nowMs: Long): Double {
        val elapsedSeconds = (nowMs - anchorMs).coerceAtLeast(0L) / 1_000.0
        return anchorWeight + elapsedSeconds * baseCharsPerSecond * rate
    }

    companion object {
        /** About 165 words per minute of English at speed 1.0. */
        const val DefaultCharsPerSecond = 14.5
        private const val MinCharsPerSecond = 5.0
        private const val MaxCharsPerSecond = 40.0
        private const val MinCalibrationWeight = 25.0
        private const val MinCalibrationSeconds = 1.2
        private const val CalibrationWeight = 0.35

        fun weightOf(text: String): Double {
            val trimmed = text.trimEnd('"', '\'', '”', '’', ')', ']')
            val pause = when (trimmed.lastOrNull()) {
                '.', '!', '?', '…' -> 6.0
                ',', ';', ':', '—', '–' -> 3.0
                else -> 0.0
            }
            // The trailing 1 is the space between words.
            return text.length + 1.0 + pause
        }
    }
}
