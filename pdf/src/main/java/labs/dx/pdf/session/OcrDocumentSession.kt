package labs.dx.pdf.session

import android.graphics.Bitmap
import android.graphics.RectF
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import labs.dx.core.domain.model.PdfDocumentInfo
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfPageLayoutDebugInfo
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.core.domain.util.normalizeWord
import labs.dx.pdf.extract.PageTextRecognizer
import labs.dx.pdf.extract.RecognizedWord
import org.json.JSONArray
import org.json.JSONObject

/**
 * Adds OCR mode to any document session. With OCR on, pages that have a text layer keep it, and
 * pages without one (scans, photos, comic pages) are rendered and recognised on the device; the
 * words are then numbered into one reading order, so narration, highlighting and seeking work the
 * same as for text documents. Recognised pages are cached on disk, so each page is read once.
 */
internal class OcrDocumentSession(
    private val inner: PdfDocumentSession,
    private val cacheDir: File,
) : PdfDocumentSession by inner {

    override val documentInfo: PdfDocumentInfo = inner.documentInfo.copy(hasExtractableText = true)

    private val recognizer = PageTextRecognizer()
    private val indexMutex = Mutex()
    private val pages = mutableListOf<List<PdfWord>>()
    private var nextWord = 0
    private var nextSentence = 0
    private var nextParagraph = 0
    @Volatile private var enabled = false
    @Volatile private var excludeFurniture = false
    private val mutableOcrPage = MutableStateFlow<Int?>(null)
    override val ocrPageInProgress: StateFlow<Int?> = mutableOcrPage.asStateFlow()

    private val pageCount get() = documentInfo.pageCount

    override suspend fun setOcrEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        indexMutex.withLock {
            this.enabled = enabled
            resetLocked()
        }
    }

    override suspend fun setResearchPaperMode(enabled: Boolean) {
        inner.setResearchPaperMode(enabled)
        indexMutex.withLock { resetLocked() }
    }

    override suspend fun setExcludePageFurniture(enabled: Boolean) {
        inner.setExcludePageFurniture(enabled)
        indexMutex.withLock {
            excludeFurniture = enabled
            resetLocked()
        }
    }

    override suspend fun getPageLayoutDebugInfo(pageIndex: Int): PdfPageLayoutDebugInfo? =
        inner.getPageLayoutDebugInfo(pageIndex)

    override suspend fun getWordsForPage(pageIndex: Int): List<PdfWord> {
        if (!enabled) return inner.getWordsForPage(pageIndex)
        if (pageIndex !in 0 until pageCount) return emptyList()
        return indexMutex.withLock {
            while (pages.size <= pageIndex) {
                indexNextPageLocked()
                yield()
            }
            pages[pageIndex]
        }
    }

    override suspend fun getWordByGlobalIndex(globalWordIndex: Int): PdfWord? {
        if (!enabled) return inner.getWordByGlobalIndex(globalWordIndex)
        if (globalWordIndex < 0) return null
        return indexMutex.withLock {
            while (nextWord <= globalWordIndex && pages.size < pageCount) {
                indexNextPageLocked()
                yield()
            }
            pages.firstOrNull { page ->
                page.isNotEmpty() && globalWordIndex in page.first().globalWordIndex..page.last().globalWordIndex
            }?.let { page -> page[globalWordIndex - page.first().globalWordIndex] }
        }
    }

    override suspend fun getTotalWordCount(): Int {
        if (!enabled) return inner.getTotalWordCount()
        while (true) {
            indexMutex.withLock {
                if (pages.size >= pageCount) return nextWord
                indexNextPageLocked()
            }
            // Let page requests in between pages of the background count.
            yield()
        }
    }

    override suspend fun findWordAt(pageIndex: Int, pdfX: Float, pdfY: Float): PdfWord? {
        if (!enabled) return inner.findWordAt(pageIndex, pdfX, pdfY)
        return getWordsForPage(pageIndex).firstOrNull { it.boundingBox.contains(pdfX, pdfY) }
    }

    override fun close() {
        recognizer.close()
        inner.close()
    }

    private fun resetLocked() {
        pages.clear()
        nextWord = 0
        nextSentence = 0
        nextParagraph = 0
    }

    private suspend fun indexNextPageLocked() {
        val pageIndex = pages.size
        val textLayer = inner.getWordsForPage(pageIndex)
        val words = if (textLayer.size >= MinTextLayerWords) {
            renumber(textLayer)
        } else {
            val recognized = recognizePage(pageIndex)
            // Keep the text layer unless OCR found more, e.g. a stamp on an otherwise scanned page.
            if (recognized.size <= textLayer.size) renumber(textLayer) else fromRecognized(pageIndex, recognized)
        }
        pages += words
    }

    /** Gives text-layer words this session's running numbering (OCR pages before shift it). */
    private fun renumber(words: List<PdfWord>): List<PdfWord> {
        if (words.isEmpty()) return words
        val sentenceBase = words.first().sentenceIndex
        val paragraphBase = words.first().paragraphIndex
        val result = words.mapIndexed { index, word ->
            word.copy(
                globalWordIndex = nextWord + index,
                sentenceIndex = nextSentence + (word.sentenceIndex - sentenceBase),
                paragraphIndex = nextParagraph + (word.paragraphIndex - paragraphBase)
            )
        }
        nextWord += result.size
        nextSentence = result.last().sentenceIndex + 1
        nextParagraph = result.last().paragraphIndex + 1
        return result
    }

    private suspend fun fromRecognized(pageIndex: Int, recognized: List<RecognizedWord>): List<PdfWord> {
        val info = inner.getPageInfo(pageIndex)
        val pageHeight = info.heightPoints.toFloat().coerceAtLeast(1f)
        val result = mutableListOf<PdfWord>()
        var lastBlock = recognized.first().block
        var sentenceOpen = false
        val furnitureBlocks = if (excludeFurniture) furnitureBlocks(recognized, pageHeight) else emptySet()
        recognized.forEach { raw ->
            if (raw.block in furnitureBlocks) return@forEach
            val normalized = normalizeWord(raw.text)
            if (normalized.isBlank()) return@forEach
            if (raw.block != lastBlock) {
                lastBlock = raw.block
                nextParagraph += 1
                // A new block also ends an unfinished sentence, such as a heading.
                if (sentenceOpen) nextSentence += 1
                sentenceOpen = false
            }
            result += PdfWord(
                text = raw.text,
                pageIndex = pageIndex,
                boundingBox = raw.bounds,
                normalizedText = normalized,
                globalWordIndex = nextWord++,
                sentenceIndex = nextSentence,
                paragraphIndex = nextParagraph
            )
            sentenceOpen = true
            if (raw.text.last() in SentenceEnds) {
                nextSentence += 1
                sentenceOpen = false
            }
        }
        if (result.isNotEmpty()) {
            if (sentenceOpen) nextSentence += 1
            nextParagraph += 1
        }
        return result
    }

    /**
     * Running headers, footers and page numbers, judged per OCR block: a short block lying wholly
     * in the top or bottom band of the page, or a lone number near an edge. Body text that merely
     * starts near the edge of a tightly cropped scan is kept, and so are numbers inside sentences.
     */
    private fun furnitureBlocks(recognized: List<RecognizedWord>, pageHeight: Float): Set<Int> =
        recognized.groupBy { it.block }.filterValues { words ->
            val top = words.minOf { it.bounds.top } / pageHeight
            val bottom = words.maxOf { it.bounds.bottom } / pageHeight
            val inBand = bottom < FurnitureBand || top > 1f - FurnitureBand
            val nearEdge = bottom < PageNumberBand || top > 1f - PageNumberBand
            (inBand && words.size <= FurnitureMaxWords) ||
                (nearEdge && words.size <= 3 && words.any { it.text.matches(PageNumber) })
        }.keys

    private suspend fun recognizePage(pageIndex: Int): List<RecognizedWord> {
        readCache(pageIndex)?.let { return it }
        mutableOcrPage.value = pageIndex
        return try {
            val info: PdfPageInfo = inner.getPageInfo(pageIndex)
            val bitmap: Bitmap = inner.renderPage(pageIndex, OcrRenderWidthPx)
            try {
                recognizer.recognize(bitmap, info.widthPoints.toFloat(), info.heightPoints.toFloat())
            } finally {
                bitmap.recycle()
            }.also { writeCache(pageIndex, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        } finally {
            mutableOcrPage.value = null
        }
    }

    private fun cacheFile(pageIndex: Int) =
        File(cacheDir, "${documentInfo.document.documentId}/v$CacheVersion-$pageIndex.json")

    private suspend fun readCache(pageIndex: Int): List<RecognizedWord>? = withContext(Dispatchers.IO) {
        val file = cacheFile(pageIndex)
        if (!file.exists()) return@withContext null
        runCatching {
            val array = JSONArray(file.readText())
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                RecognizedWord(
                    text = item.getString("t"),
                    bounds = RectF(
                        item.getDouble("l").toFloat(), item.getDouble("u").toFloat(),
                        item.getDouble("r").toFloat(), item.getDouble("d").toFloat()
                    ),
                    block = item.getInt("b")
                )
            }
        }.getOrNull()
    }

    private suspend fun writeCache(pageIndex: Int, words: List<RecognizedWord>) = withContext(Dispatchers.IO) {
        runCatching {
            val file = cacheFile(pageIndex)
            file.parentFile?.mkdirs()
            val array = JSONArray()
            words.forEach { word ->
                array.put(
                    JSONObject()
                        .put("t", word.text)
                        .put("l", word.bounds.left.toDouble()).put("u", word.bounds.top.toDouble())
                        .put("r", word.bounds.right.toDouble()).put("d", word.bounds.bottom.toDouble())
                        .put("b", word.block)
                )
            }
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(array.toString())
            temp.renameTo(file)
        }
    }

    private companion object {
        /** Pages with fewer text-layer words than this are treated as images. */
        const val MinTextLayerWords = 5
        /** Share of the page height at the top and bottom where headers and footers sit. */
        const val FurnitureBand = 0.08f
        const val FurnitureMaxWords = 12
        const val PageNumberBand = 0.12f
        const val OcrRenderWidthPx = 1280
        const val CacheVersion = 1
        val SentenceEnds = setOf('.', '!', '?', ';', ':')
        val PageNumber = Regex("(?i)(page\\s*)?\\d+(\\s*(of|/)\\s*\\d+)?")
    }
}
