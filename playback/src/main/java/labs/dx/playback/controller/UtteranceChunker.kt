package labs.dx.playback.controller

import labs.dx.core.domain.model.PdfWord

internal data class UtteranceChunk(
    val utteranceId: String,
    val text: String,
    val words: List<PdfWord>,
    val offsets: List<IntRange>
)

internal class UtteranceChunker(
    private val maxChars: Int = 600,
    private val maxWords: Int = 150,
    private val stopAtParagraphBoundary: Boolean = true,
    /** When set, the chunk ends at the first sentence end at or past this length (1–2 sentences). */
    private val targetChars: Int? = null,
    /** When a single sentence overflows, cut at the last clause break (, ; :) instead of mid-phrase. */
    private val splitAtClauses: Boolean = false,
    /**
     * Separate list items, table cells and table rows with a line break instead of a space, from
     * the words' positions on the page, so a TTS engine can treat them as separate phrases.
     */
    private val layoutBreaks: Boolean = false,
) {

    suspend fun buildChunk(
        startWordIndex: Int,
        wordProvider: suspend (Int) -> PdfWord?
    ): UtteranceChunk? {
        val words = mutableListOf<PdfWord>()
        var totalChars = 0
        var currentIndex = startWordIndex
        var targetParagraphIndex: Int? = null
        var lastNaturalBreakSize: Int? = null
        var lastClauseBreakSize: Int? = null
        var overflowed = false

        while (true) {
            val word = wordProvider(currentIndex) ?: break
            if (targetParagraphIndex == null) {
                targetParagraphIndex = word.paragraphIndex
            }
            if (words.isNotEmpty() && word.paragraphIndex != words.last().paragraphIndex) {
                lastNaturalBreakSize = words.size
            }
            val candidateLength = if (words.isEmpty()) word.text.length else totalChars + 1 + word.text.length
            if (stopAtParagraphBoundary && words.isNotEmpty() && word.paragraphIndex != targetParagraphIndex) {
                break
            }
            if (words.size >= maxWords || (words.isNotEmpty() && candidateLength > maxChars)) {
                overflowed = true
                break
            }
            words += word
            totalChars = candidateLength
            currentIndex += 1
            val trimmed = word.text.trimEnd().trimEnd('"', '\'', '”', '’', ')', ']')
            if (trimmed.endsWithAnySentenceEnding()) {
                lastNaturalBreakSize = words.size
                if (targetChars != null && totalChars >= targetChars) break
            } else if (splitAtClauses && (trimmed.endsWith(',') || trimmed.endsWith(';') || trimmed.endsWith(':'))) {
                lastClauseBreakSize = words.size
            }
        }

        if (overflowed) {
            val cutAt = when {
                !stopAtParagraphBoundary || splitAtClauses -> lastNaturalBreakSize
                    ?: lastClauseBreakSize?.takeIf { splitAtClauses && it >= MinClauseWords }
                else -> null
            }
            if (cutAt != null) {
                while (words.size > cutAt) words.removeAt(words.lastIndex)
            }
        }

        if (words.isEmpty()) return null

        val builder = StringBuilder()
        val offsets = mutableListOf<IntRange>()
        var rightmostEdge = Float.NEGATIVE_INFINITY
        words.forEachIndexed { index, word ->
            if (index > 0) {
                val previous = words[index - 1]
                val lineBreak = layoutBreaks && previous.pageIndex == word.pageIndex && isLayoutBreak(
                    previous.text, previous.boundingBox.toBox(), word.text, word.boundingBox.toBox(), rightmostEdge,
                )
                builder.append(if (lineBreak) '\n' else ' ')
            }
            rightmostEdge = maxOf(rightmostEdge, word.boundingBox.right)
            val start = builder.length
            builder.append(word.text)
            offsets += start until builder.length
        }

        return UtteranceChunk(
            utteranceId = "utt-${words.first().globalWordIndex}",
            text = builder.toString(),
            words = words,
            offsets = offsets
        )
    }

    private companion object {
        const val MinClauseWords = 4
        /** Words ending in '.' that do not end a sentence. */
        val Abbreviations = setOf(
            "mr.", "mrs.", "ms.", "dr.", "prof.", "st.", "jr.", "sr.", "vs.", "e.g.", "i.e.", "cf.",
            "fig.", "figs.", "eq.", "vol.", "ch.", "no.", "pp.", "p.", "approx.", "dept.", "gen.", "col.",
            "lt.", "sgt.", "capt.", "mt.", "inc.", "ltd.", "co.", "corp.", "jan.", "feb.", "aug.", "sept.",
            "oct.", "nov.", "dec.",
        )
        /** Initials such as "J." or "U.S.". */
        val Initials = Regex("^(?:\\p{L}\\.)+$")
    }

    private fun String.endsWithAnySentenceEnding(): Boolean {
        if (endsWith('!') || endsWith('?') || endsWith('。') || endsWith('！') || endsWith('？')) return true
        if (!endsWith('.')) return false
        if (endsWith("...")) return true
        val token = trimStart('"', '\'', '“', '‘', '(', '[')
        return token.lowercase() !in Abbreviations && !Initials.matches(token)
    }
}

/** A word's box on the page, in page units. */
internal data class WordBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val height get() = bottom - top
    val centerY get() = (top + bottom) / 2f
}

private fun android.graphics.RectF.toBox() = WordBox(left, top, right, bottom)

private const val TableGapLineHeights = 2.5f
private const val ShortLineLineHeights = 3f
/** Bullets and enumerators that start a list item: •, -, ★, 1., 2), a), (iv) ... */
private val ListMarker = Regex("^(?:[•◦▪▫■□●○►▶➢➤✓✔★☆*\\-–—]|\\(?(?:\\d{1,3}|[a-zA-Z]|[ivxlcdm]{1,5})[.)])$")

/**
 * Whether the step from one word to the next is a new list item, a table cell, or a table row /
 * short line, rather than ordinary running text. [rightmostEdge] is the right edge of the text
 * seen so far in the paragraph.
 */
internal fun isLayoutBreak(previousText: String, previous: WordBox, text: String, box: WordBox, rightmostEdge: Float): Boolean {
    val lineHeight = maxOf(previous.height, box.height, 1f)
    val newLine = kotlin.math.abs(box.centerY - previous.centerY) > lineHeight * 0.6f
    if (!newLine) {
        // A wide horizontal gap on the same line separates table cells or columns of a list.
        return box.left - previous.right > lineHeight * TableGapLineHeights
    }
    if (ListMarker.matches(text)) return true
    // A line that ends well short of the text's right edge without punctuation, followed by a
    // line starting with a capital or digit: a table row, list line or heading-like line.
    val endedEarly = previous.right < rightmostEdge - lineHeight * ShortLineLineHeights
    val unpunctuated = previousText.trimEnd().lastOrNull()?.let { it.isLetterOrDigit() || it == ')' } ?: false
    val startsNewItem = text.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } ?: false
    return endedEarly && unpunctuated && startsNewItem
}
