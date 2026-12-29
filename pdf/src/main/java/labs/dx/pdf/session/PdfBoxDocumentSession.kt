package labs.dx.pdf.session

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.PriorityQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.DocumentFormat
import labs.dx.core.domain.model.PdfDocumentInfo
import labs.dx.core.domain.model.PdfPageLayoutDebugInfo
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.repository.OpenPdfResult
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.core.domain.repository.PdfRepository
import labs.dx.pdf.extract.PageExtractionResult
import labs.dx.pdf.extract.PageLayoutAnalyzer
import labs.dx.pdf.extract.PageReadingLayout
import labs.dx.pdf.extract.ReadingLayoutMode
import labs.dx.pdf.extract.PdfWordExtractor
import labs.dx.pdf.extract.toDebugInfo
import java.io.FileNotFoundException
import kotlin.math.sqrt

private const val MaxBitmapHeightPx = 4096
private const val MaxBitmapPixels = 2_097_152

@Singleton
class AndroidPdfRepository @Inject constructor(
    @ApplicationContext private val context: Context
) : PdfRepository {
    override suspend fun openDocument(document: DocumentDescriptor): OpenPdfResult {
        // Opening holds a file descriptor, a PdfRenderer and a PDDocument. If the caller is cancelled
        // (the reader closed or switched books mid-load), a plain withContext would build all three
        // and then throw on resume, dropping the session unclosed. Finish the open, then hand back
        // or close what was built.
        val result = withContext(Dispatchers.IO + NonCancellable) { openDocumentNow(document) }
        if (!currentCoroutineContext().isActive) {
            (result as? OpenPdfResult.Success)?.session?.let { runCatching { it.close() } }
            throw CancellationException("Document open was cancelled")
        }
        return result
    }

    private suspend fun openDocumentNow(document: DocumentDescriptor): OpenPdfResult = withContext(Dispatchers.IO) {
        val format = DocumentFormat.from(document)
        if (format != DocumentFormat.PDF) {
            return@withContext openGenericDocument(document, format)
        }
        PDFBoxResourceLoader.init(context)
        val uri = Uri.parse(document.uriString)
        val descriptor = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")
        }.getOrElse { error ->
            return@withContext OpenPdfResult.Failure(
                when (error) {
                    is SecurityException -> ReaderError.StoragePermissionDenied
                    is FileNotFoundException -> ReaderError.DocumentNotFound
                    else -> ReaderError.Unknown("Unable to open file descriptor", error)
                }
            )
        } ?: return@withContext OpenPdfResult.Failure(ReaderError.DocumentNotFound)

        val pdDocument = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                PDDocument.load(input)
            } ?: throw FileNotFoundException("Input stream was null")
        }.getOrElse { error ->
            descriptor.close()
            return@withContext OpenPdfResult.Failure(
                when (error) {
                    is SecurityException -> ReaderError.StoragePermissionDenied
                    else -> ReaderError.CorruptedPdf
                }
            )
        }

        if (pdDocument.isEncrypted) {
            pdDocument.close()
            descriptor.close()
            return@withContext OpenPdfResult.Failure(ReaderError.EncryptedPdf)
        }

        val renderer = runCatching { PdfRenderer(descriptor) }.getOrElse { error ->
            pdDocument.close()
            descriptor.close()
            return@withContext OpenPdfResult.Failure(ReaderError.Unknown("Unable to create PdfRenderer", error))
        }

        val session = PdfBoxDocumentSession(
            documentDescriptor = document,
            parcelFileDescriptor = descriptor,
            renderer = renderer,
            pdDocument = pdDocument,
            extractor = PdfWordExtractor(),
            pageLayoutAnalyzer = PageLayoutAnalyzer()
        )

        OpenPdfResult.Success(OcrDocumentSession(session, ocrCacheDir))
    }

    private val ocrCacheDir get() = java.io.File(context.cacheDir, "ocr")

    private fun openGenericDocument(
        document: DocumentDescriptor,
        format: DocumentFormat
    ): OpenPdfResult {
        val uri = Uri.parse(document.uriString)
        return runCatching {
            when (format) {
                DocumentFormat.TXT -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::plainText)
                )
                DocumentFormat.HTML -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::html)
                )
                DocumentFormat.XML -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::xml)
                )
                DocumentFormat.DOCX -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::docx)
                )
                DocumentFormat.EPUB,
                DocumentFormat.IBOOKS -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::epub)
                )
                DocumentFormat.DOC,
                DocumentFormat.CHM -> TextDocumentSession(
                    document,
                    readBytes(uri).let(DocumentTextExtractor::binaryText)
                )
                DocumentFormat.CBZ -> OcrDocumentSession(
                    ComicArchiveDocumentSession(
                        resolver = context.contentResolver,
                        documentDescriptor = document,
                        uri = uri,
                        archiveType = ComicArchiveType.ZIP
                    ),
                    ocrCacheDir
                )
                DocumentFormat.CBT -> OcrDocumentSession(
                    ComicArchiveDocumentSession(
                        resolver = context.contentResolver,
                        documentDescriptor = document,
                        uri = uri,
                        archiveType = ComicArchiveType.TAR
                    ),
                    ocrCacheDir
                )
                DocumentFormat.CBR,
                DocumentFormat.CB7,
                DocumentFormat.CBA,
                DocumentFormat.UNKNOWN -> return OpenPdfResult.Failure(ReaderError.UnsupportedDocumentFormat)
                DocumentFormat.PDF -> error("PDF documents use the PDF session")
            }
        }.fold(
            onSuccess = { session -> OpenPdfResult.Success(session) },
            onFailure = { error ->
                OpenPdfResult.Failure(
                    when (error) {
                        is SecurityException -> ReaderError.StoragePermissionDenied
                        is FileNotFoundException -> ReaderError.DocumentNotFound
                        else -> ReaderError.Unknown("Unable to open ${format.displayName}", error)
                    }
                )
            }
        )
    }

    private fun readBytes(uri: Uri): ByteArray {
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw FileNotFoundException("Input stream was null")
    }
}

private class PdfBoxDocumentSession(
    private val documentDescriptor: DocumentDescriptor,
    private val parcelFileDescriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val pdDocument: PDDocument,
    private val extractor: PdfWordExtractor,
    private val pageLayoutAnalyzer: PageLayoutAnalyzer
) : PdfDocumentSession {

    override val documentInfo: PdfDocumentInfo = PdfDocumentInfo(
        document = documentDescriptor,
        pageCount = renderer.pageCount,
        isEncrypted = false,
        hasExtractableText = true
    )

    private val pageInfoCache = mutableMapOf<Int, PdfPageInfo>()
    private val pageWordsCache = mutableMapOf<Int, List<PdfWord>>()
    private val indexedWordPages = mutableListOf<List<PdfWord>>()
    private val pageLayoutCache = mutableMapOf<Int, PageReadingLayout>()
    private val pageLayoutDeferreds = mutableMapOf<Int, CompletableDeferred<PageReadingLayout>>()
    private val pendingAnalysisPages = mutableSetOf<Int>()
    private val indexMutex = Mutex()
    private val rendererMutex = Mutex()
    private val analysisMutex = Mutex()
    private val analysisWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private val analysisScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val analysisQueue = PriorityQueue<PageAnalysisRequest>()
    private var analysisSequence = 0L
    private val analysisWorker: Job
    private var indexedThroughPage = -1
    private var nextGlobalWordIndex = 0
    private var nextSentenceIndex = 0
    private var nextParagraphIndex = 0
    @Volatile private var researchPaperModeEnabled = false
    private var excludePageFurniture = false

    init {
        analysisWorker = analysisScope.launch {
            while (isActive) {
                analysisWakeChannel.receive()
                drainAnalysisQueue()
            }
        }
    }

    override suspend fun getPageInfo(pageIndex: Int): PdfPageInfo = withContext(Dispatchers.IO) {
        rendererMutex.withLock {
            pageInfoCache[pageIndex] ?: renderer.openPage(pageIndex).use { page ->
                PdfPageInfo(
                    pageIndex = pageIndex,
                    widthPoints = page.width,
                    heightPoints = page.height,
                    rotationDegrees = 0
                ).also { pageInfoCache[pageIndex] = it }
            }
        }
    }

    override suspend fun getPageLayoutDebugInfo(pageIndex: Int): PdfPageLayoutDebugInfo? {
        if (!researchPaperModeEnabled) return null
        val layout = getReadingLayout(pageIndex)
        return layout.toDebugInfo()
    }

    override suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        rendererMutex.withLock {
            renderer.openPage(pageIndex).use { page ->
                val pageWidth = page.width.coerceAtLeast(1).toDouble()
                val pageHeight = page.height.coerceAtLeast(1).toDouble()
                val scale = minOf(
                    targetWidthPx.coerceIn(480, 1280) / pageWidth,
                    MaxBitmapHeightPx / pageHeight,
                    sqrt(MaxBitmapPixels / (pageWidth * pageHeight))
                )
                val bitmapWidth = (pageWidth * scale).toInt().coerceAtLeast(1)
                val bitmapHeight = (pageHeight * scale).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888).also { bitmap ->
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    override suspend fun setResearchPaperMode(enabled: Boolean) {
        if (researchPaperModeEnabled == enabled) return
        indexMutex.withLock {
            researchPaperModeEnabled = enabled
            resetIndexedWordsLocked()
        }
    }

    override suspend fun setExcludePageFurniture(enabled: Boolean) {
        if (excludePageFurniture == enabled) return
        indexMutex.withLock {
            excludePageFurniture = enabled
            resetIndexedWordsLocked()
        }
    }

    private fun resetIndexedWordsLocked() {
        pageWordsCache.clear()
        indexedWordPages.clear()
        indexedThroughPage = -1
        nextGlobalWordIndex = 0
        nextSentenceIndex = 0
        nextParagraphIndex = 0
    }

    override suspend fun requestPageAnalysis(pageIndex: Int, urgent: Boolean, resetQueue: Boolean) {
        if (!researchPaperModeEnabled || pageIndex !in 0 until documentInfo.pageCount) return
        enqueuePageAnalysis(pageIndex = pageIndex, urgent = urgent, resetQueue = resetQueue)
    }

    override suspend fun prefetchPageAnalysis(anchorPageIndex: Int) {
        if (!researchPaperModeEnabled || anchorPageIndex !in 0 until documentInfo.pageCount) return
        enqueuePageAnalysis(anchorPageIndex, urgent = false, resetQueue = false)
        if (anchorPageIndex + 1 < documentInfo.pageCount) {
            enqueuePageAnalysis(anchorPageIndex + 1, urgent = false, resetQueue = false)
        }
    }

    override suspend fun getWordsForPage(pageIndex: Int): List<PdfWord> = withContext(Dispatchers.Default) {
        if (pageIndex !in 0 until documentInfo.pageCount) return@withContext emptyList()
        indexMutex.withLock {
            while (indexedThroughPage < pageIndex) {
                extractNextPageLocked()
                yield()
            }
            pageWordsCache[pageIndex].orEmpty()
        }
    }

    override suspend fun getWordByGlobalIndex(globalWordIndex: Int): PdfWord? = withContext(Dispatchers.Default) {
        if (globalWordIndex < 0) return@withContext null
        indexMutex.withLock {
            while (nextGlobalWordIndex <= globalWordIndex && indexedThroughPage < documentInfo.pageCount - 1) {
                extractNextPageLocked()
                yield()
            }
            val match = indexedWordPages.binarySearchBy(globalWordIndex) { it.first().globalWordIndex }
            val page = indexedWordPages.getOrNull(if (match >= 0) match else -match - 2)
            page?.getOrNull(globalWordIndex - page.first().globalWordIndex)
        }
    }

    override suspend fun getTotalWordCount(): Int {
        while (true) {
            indexMutex.withLock {
                if (indexedThroughPage >= documentInfo.pageCount - 1) return nextGlobalWordIndex
                extractNextPageLocked()
            }
            // Readers requesting a word can proceed between pages of the background count.
            yield()
        }
    }

    override suspend fun findWordAt(pageIndex: Int, pdfX: Float, pdfY: Float): PdfWord? {
        return getWordsForPage(pageIndex).firstOrNull { word ->
            word.boundingBox.contains(pdfX, pdfY)
        }
    }

    private suspend fun getReadingLayout(pageIndex: Int): PageReadingLayout {
        if (!researchPaperModeEnabled) {
            return PageReadingLayout(mode = ReadingLayoutMode.SINGLE_COLUMN)
        }
        val deferred = enqueuePageAnalysis(pageIndex = pageIndex, urgent = true, resetQueue = false)
        return deferred.await()
    }

    private suspend fun extractNextPageLocked() {
        val nextPage = indexedThroughPage + 1
        if (nextPage >= documentInfo.pageCount) return
        val layout = getReadingLayout(nextPage)
        val result: PageExtractionResult = extractor.extractPage(
            document = pdDocument,
            pageIndex = nextPage,
            globalWordStart = nextGlobalWordIndex,
            sentenceStart = nextSentenceIndex,
            paragraphStart = nextParagraphIndex,
            layout = layout,
            excludePageFurniture = excludePageFurniture
        )
        pageWordsCache[nextPage] = result.words
        if (result.words.isNotEmpty()) indexedWordPages.add(result.words)
        nextGlobalWordIndex = result.nextGlobalWordIndex
        nextSentenceIndex = result.nextSentenceIndex
        nextParagraphIndex = result.nextParagraphIndex
        indexedThroughPage = nextPage
    }

    override fun close() {
        analysisWorker.cancel()
        runCatching { renderer.close() }
        runCatching { parcelFileDescriptor.close() }
        runCatching { pdDocument.close() }
    }

    private suspend fun enqueuePageAnalysis(
        pageIndex: Int,
        urgent: Boolean,
        resetQueue: Boolean
    ): CompletableDeferred<PageReadingLayout> {
        return analysisMutex.withLock {
            if (resetQueue) {
                val speculative = analysisQueue.filter { it.priority > 0 && it.pageIndex != pageIndex }
                speculative.forEach { request ->
                    analysisQueue.remove(request)
                    pendingAnalysisPages.remove(request.pageIndex)
                    pageLayoutDeferreds.remove(request.pageIndex)?.cancel()
                }
            }
            pageLayoutCache[pageIndex]?.let { cached ->
                return@withLock CompletableDeferred<PageReadingLayout>().apply { complete(cached) }
            }
            val existingDeferred = pageLayoutDeferreds[pageIndex]
            if (existingDeferred != null && pageIndex in pendingAnalysisPages) {
                if (urgent) {
                    val queued = analysisQueue.firstOrNull { it.pageIndex == pageIndex && it.priority > 0 }
                    if (queued != null) {
                        analysisQueue.remove(queued)
                        analysisQueue.add(queued.copy(priority = 0))
                    }
                }
                return@withLock existingDeferred
            }
            val deferred = existingDeferred ?: CompletableDeferred<PageReadingLayout>().also {
                pageLayoutDeferreds[pageIndex] = it
            }
            val priority = if (urgent) 0 else 1
            pendingAnalysisPages += pageIndex
            analysisQueue.add(
                PageAnalysisRequest(
                    pageIndex = pageIndex,
                    priority = priority,
                    sequence = analysisSequence++
                )
            )
            analysisWakeChannel.trySend(Unit)
            deferred
        }
    }

    private suspend fun drainAnalysisQueue() {
        while (true) {
            val next = analysisMutex.withLock {
                while (analysisQueue.isNotEmpty()) {
                    val candidate = analysisQueue.poll() ?: continue
                    if (pageLayoutCache[candidate.pageIndex] == null) {
                        return@withLock candidate
                    }
                }
                null
            } ?: return

            val layout = try {
                analyzePageLayout(next.pageIndex)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PageReadingLayout(mode = ReadingLayoutMode.SINGLE_COLUMN)
            }
            analysisMutex.withLock {
                pageLayoutCache[next.pageIndex] = layout
                pendingAnalysisPages.remove(next.pageIndex)
                pageLayoutDeferreds.remove(next.pageIndex)?.complete(layout)
            }
        }
    }

    private suspend fun analyzePageLayout(pageIndex: Int): PageReadingLayout {
        val bitmap = renderPage(pageIndex, 540)
        return try {
            pageLayoutAnalyzer.analyze(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private data class PageAnalysisRequest(
        val pageIndex: Int,
        val priority: Int,
        val sequence: Long
    ) : Comparable<PageAnalysisRequest> {
        override fun compareTo(other: PageAnalysisRequest): Int {
            return compareValuesBy(this, other, { it.priority }, { it.sequence })
        }
    }
}
