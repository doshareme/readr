package labs.dx.readr.intake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentIntakeTest {
    @Test
    fun keepsSupportedNames() {
        assertEquals("Atomic Habits.pdf", documentFileName("Atomic Habits.pdf", "application/octet-stream"))
        assertEquals("comic.cbz", documentFileName("/storage/emulated/0/comic.cbz", null))
    }

    @Test
    fun addsExtensionFromType() {
        assertEquals("download.pdf", documentFileName("download", "application/pdf"))
        assertEquals("Document.epub", documentFileName(null, "application/epub+zip"))
        assertEquals("article.html", documentFileName("article", "text/html"))
    }

    @Test
    fun rejectsUnsupported() {
        assertNull(documentFileName("photo.jpg", "image/jpeg"))
        assertNull(documentFileName("archive", null))
    }

    @Test
    fun sanitizesNames() {
        assertEquals("a_b_c.pdf", sanitizeFileName("a/b:c.pdf"))
        assertEquals("hidden.pdf", sanitizeFileName("..hidden.pdf"))
        assertEquals("evil.pdf", documentFileName("../../evil.pdf", null))
    }

    @Test
    fun readsContentDisposition() {
        assertEquals("report.pdf", contentDispositionName("attachment; filename=\"report.pdf\""))
        assertEquals("plain.pdf", contentDispositionName("inline; filename=plain.pdf"))
        assertNull(contentDispositionName(null))
    }
}
