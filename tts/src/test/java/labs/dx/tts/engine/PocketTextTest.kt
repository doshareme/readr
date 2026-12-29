package labs.dx.tts.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketTextTest {
    private fun n(text: String) = PocketTextNormalizer.normalize(text)

    @Test fun expandsNumbersYearsAndDecimals() {
        assertEquals("In nineteen eighty-four, pi was three point one four.", n("In 1984, pi was 3.14."))
        assertEquals("She had two thousand five hundred apples.", n("She had 2,500 apples."))
        assertEquals("The nineteen nineties were loud.", n("The 1990s were loud."))
        assertEquals("It happened in two thousand five.", n("It happened in 2005."))
        assertEquals("He came twenty-first.", n("He came 21st."))
    }

    @Test fun expandsCurrencyPercentAndTime() {
        assertEquals("It cost twelve dollars and fifty cents.", n("It cost $12.50."))
        assertEquals("Revenue rose one point five million dollars.", n("Revenue rose $1.5 million."))
        assertEquals("Growth was twenty percent.", n("Growth was 20%."))
        assertEquals("Meet at ten thirty.", n("Meet at 10:30."))
        assertEquals("Read pages ten to twenty.", n("Read pages 10-20."))
    }

    @Test fun expandsAbbreviationsWithoutBreakingSentences() {
        assertEquals("Doctor Smith arrived, for example on time.", n("Dr. Smith arrived, e.g. on time."))
        assertEquals("Apples, pears, et cetera. Then more.", n("Apples, pears, etc. Then more."))
        assertEquals("Lived in the U S for years.", n("Lived in the U.S. for years."))
    }

    @Test fun cleansPdfArtifacts() {
        assertEquals("The example is finished.", n("The exam- ple is ﬁnished."))
        assertEquals("As shown before. Next point.", n("As shown before.12 Next point."))
        assertEquals("Results are clear.", n("Results are clear [3, 4]."))
        assertEquals("Footnote here.", n("Footnote here¹."))
        assertEquals("See link for details.", n("See https://example.com/a?b=1 for details."))
    }

    @Test fun neverEndsWithDoublePunctuation() {
        assertEquals("Who would not want less time?", n("Who would not want less time?)"))
        assertEquals("Really? Yes.", n("Really?, Yes"))
    }

    @Test fun dropsQuotationMarks() {
        assertEquals("He said, I don't eat red meat. Then left.", n("He said, \u201cI don't eat red meat.\u201d Then left."))
        assertEquals("That he calls Progressive Extremism.", n("That he calls \"Progressive Extremism.\""))
    }

    @Test fun addsEndingAndCalmsShoutedHeadings() {
        assertEquals("Chapter one.", n("Chapter 1"))
        assertEquals("The beginning of the end.", n("THE BEGINNING OF THE END"))
        assertEquals("NASA launched it.", n("NASA launched it."))
    }

    @Test fun segmenterKeepsPiecesShortAndSplitsAtClauses() {
        val long = "This is a very long sentence that keeps going, with a clause here and another one there, " +
            "and still more words after that until it is far too long for a single piece to handle well."
        val pieces = PocketTextSegmenter.split("Hi. $long Short end.", maxChars = 100)
        assertTrue(pieces.all { it.length <= 100 })
        assertTrue(pieces.first().startsWith("Hi. This is"))
        assertTrue(pieces.dropLast(1).any { it.endsWith(",") })
        assertEquals(long + " Short end.", pieces.joinToString(" ").removePrefix("Hi. "))
    }

    private fun seg(text: String) = PocketTextSegmenter.segments(text)

    @Test fun segmentsAtSentenceEnds() {
        val text = "It rained. Did it stop? No! Then Dr. J. Smith left at 3.15 p.m. today."
        val parts = seg(text)
        assertEquals(listOf("It rained.", "Did it stop?", "No!", "Then Dr. J. Smith left at 3.15 p.m. today."), parts.map { it.text })
        assertEquals(SegmentBreak.Start, parts[0].breakBefore)
        assertEquals(SegmentBreak.Sentence, parts[1].breakBefore)
        parts.forEach { assertEquals(it.text, text.substring(it.start, it.end)) }
    }

    @Test fun segmentsBeforeAndClausesOnlyWhenBothSidesStandAlone() {
        val parts = seg("We walked along the quiet river, and we talked about everything that mattered.")
        assertEquals(listOf("We walked along the quiet river,", "and we talked about everything that mattered."), parts.map { it.text })
        assertEquals(SegmentBreak.Clause, parts[1].breakBefore)
        assertEquals(1, seg("I like red, green, and blue.").size)
    }

    @Test fun segmentsListItemsAndTableCells() {
        val parts = seg("Consider the following:\n1. I only process email at noon.\n2. I eat greens\nName\nPrice")
        assertEquals(listOf("Consider the following:", "1. I only process email at noon.", "2. I eat greens", "Name", "Price"), parts.map { it.text })
        assertTrue(parts.drop(1).all { it.breakBefore == SegmentBreak.Layout })
        assertEquals(listOf("First point here", "★ Second point here"), seg("First point here ★ Second point here").map { it.text })
    }
}
