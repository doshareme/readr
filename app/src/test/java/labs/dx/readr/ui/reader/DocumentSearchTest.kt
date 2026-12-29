package labs.dx.readr.ui.reader

import android.graphics.RectF
import labs.dx.core.domain.model.PdfWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentSearchTest {
    private fun words(text: String) = text.split(' ').mapIndexed { i, w ->
        PdfWord(w, pageIndex = 0, boundingBox = RectF(), normalizedText = w, globalWordIndex = i, sentenceIndex = 0, paragraphIndex = 0)
    }

    @Test
    fun foldsCaseAccentsAndPunctuation() {
        assertEquals("cafe", searchKey("Café"))
        assertEquals("dont", searchKey("Don’t"))
        assertEquals("self control", searchKey("self-control,"))
        assertEquals("", searchKey("—"))
    }

    @Test
    fun findsPhrasesAcrossWords() {
        val page = words("Habits are the compound interest of self-improvement. Good habits compound.")
        assertEquals(listOf(3..4), findMatches(page, "compound interest"))
        assertEquals(listOf(6..6), findMatches(page, "self improvement"))
    }

    @Test
    fun findsInsideWordsAndAllOccurrences() {
        val page = words("Habits habit HABITUAL rehabit")
        assertEquals(listOf(0..0, 1..1, 2..2, 3..3), findMatches(page, "habit"))
    }

    @Test
    fun skipsPunctuationOnlyWords() {
        val page = words("small — habits")
        assertEquals(listOf(0..2), findMatches(page, "small habits"))
    }

    @Test
    fun noMatchesForBlankOrMissing() {
        val page = words("atomic habits")
        assertTrue(findMatches(page, "  ").isEmpty())
        assertTrue(findMatches(page, "goals").isEmpty())
        assertTrue(findMatches(emptyList(), "atomic").isEmpty())
    }

    @Test
    fun searchableNeedsTwoCharactersOrAnIdeograph() {
        assertFalse(isSearchable("a"))
        assertTrue(isSearchable("ab"))
        assertTrue(isSearchable("习"))
    }

    @Test
    fun snippetMarksTheMatch() {
        val page = words("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen")
        val hit = searchHit(0, page, 7..8)
        assertEquals("eight nine", hit.snippet.substring(hit.matchInSnippet.first, hit.matchInSnippet.last + 1))
        assertTrue(hit.snippet.startsWith("… "))
    }
}
