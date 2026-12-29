package labs.dx.core.domain.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import android.graphics.Bitmap
import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.PdfDocumentInfo
import labs.dx.core.domain.model.PdfPageLayoutDebugInfo
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.model.ReaderError
import java.io.Closeable

interface PdfDocumentSession : Closeable {
    val documentInfo: PdfDocumentInfo

    suspend fun getPageInfo(pageIndex: Int): PdfPageInfo
    suspend fun getPageLayoutDebugInfo(pageIndex: Int): PdfPageLayoutDebugInfo?
    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap
    suspend fun setResearchPaperMode(enabled: Boolean)
    suspend fun setExcludePageFurniture(enabled: Boolean)
    suspend fun requestPageAnalysis(pageIndex: Int, urgent: Boolean = false, resetQueue: Boolean = false)
    suspend fun prefetchPageAnalysis(anchorPageIndex: Int)
    suspend fun getWordsForPage(pageIndex: Int): List<PdfWord>
    suspend fun getWordByGlobalIndex(globalWordIndex: Int): PdfWord?
    suspend fun getTotalWordCount(): Int
    suspend fun findWordAt(pageIndex: Int, pdfX: Float, pdfY: Float): PdfWord?

    /**
     * OCR mode: pages without a text layer (scans, photos, comics) are recognised on the device
     * so they can be read aloud. Sessions that cannot do OCR ignore it.
     */
    suspend fun setOcrEnabled(enabled: Boolean) = Unit

    /** The page currently being recognised by OCR, or null when idle. */
    val ocrPageInProgress: StateFlow<Int?> get() = NoOcrActivity
}

private val NoOcrActivity: StateFlow<Int?> = MutableStateFlow(null)

sealed interface OpenPdfResult {
    data class Success(val session: PdfDocumentSession) : OpenPdfResult
    data class Failure(val error: ReaderError) : OpenPdfResult
}

interface PdfRepository {
    suspend fun openDocument(document: DocumentDescriptor): OpenPdfResult
}
