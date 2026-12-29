package labs.dx.pdf.extract

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A word found by OCR, with its bounds in page coordinates and the text block it belongs to. */
internal data class RecognizedWord(val text: String, val bounds: RectF, val block: Int)

/**
 * On-device OCR with ML Kit's bundled Latin text recognizer: the model ships inside the app, so
 * recognition works offline and nothing leaves the device.
 */
internal class PageTextRecognizer {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /**
     * Recognises the words on [bitmap], a rendering of a page that is [pageWidth] by [pageHeight]
     * in page coordinates. Words come back in ML Kit's reading order, which follows columns: block by block, line by line.
     */
    suspend fun recognize(bitmap: Bitmap, pageWidth: Float, pageHeight: Float): List<RecognizedWord> {
        val text = suspendCancellableCoroutine<Text> { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { continuation.resume(it) }
                .addOnFailureListener { continuation.resumeWithException(it) }
        }
        val scaleX = pageWidth / bitmap.width
        val scaleY = pageHeight / bitmap.height
        val words = mutableListOf<RecognizedWord>()
        text.textBlocks.forEachIndexed { blockIndex, block ->
            block.lines.forEach { line ->
                line.elements.forEach { element ->
                    val box = element.boundingBox ?: return@forEach
                    val value = element.text.trim()
                    if (value.isEmpty()) return@forEach
                    words += RecognizedWord(
                        text = value,
                        bounds = RectF(box.left * scaleX, box.top * scaleY, box.right * scaleX, box.bottom * scaleY),
                        block = blockIndex
                    )
                }
            }
        }
        return words
    }

    fun close() {
        runCatching { recognizer.close() }
    }
}
