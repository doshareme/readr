package labs.dx.readr.ui.reader

import android.content.Context
import android.graphics.RectF
import androidx.compose.ui.graphics.Color
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import labs.dx.core.domain.model.PdfWord
import org.json.JSONArray
import org.json.JSONObject

enum class HighlightColor(val label: String, val color: Color) {
    Yellow("Yellow", Color(0xFFFFD54F)),
    Green("Green", Color(0xFF81C784)),
    Blue("Blue", Color(0xFF64B5F6)),
    Pink("Pink", Color(0xFFF48FB1)),
}

/**
 * A highlight, optionally with a note, on one page. The highlighted area is stored as rectangles
 * in page points (one per line), so it stays put even if reading order is recomputed, for
 * example when Research Paper Mode is switched.
 */
data class ReaderAnnotation(
    val id: String,
    val pageIndex: Int,
    val text: String,
    val rects: List<RectF>,
    val color: HighlightColor,
    val note: String,
    val createdAtMillis: Long,
)

/** Text selected on one page; [words] are in reading order. */
data class PageSelection(
    val pageIndex: Int,
    val words: List<PdfWord>,
    /** Selection bounds in window pixels, computed on demand because the page can move. */
    val windowBounds: () -> android.graphics.Rect?,
) {
    val text: String get() = words.joinToString(" ") { it.text }
}

/** Groups words into one rectangle per line, in page points. */
internal fun List<PdfWord>.lineRects(): List<RectF> {
    val lines = mutableListOf<RectF>()
    for (word in this) {
        val box = word.boundingBox
        val last = lines.lastOrNull()
        val sameLine = last != null &&
            box.centerY() in last.top..last.bottom &&
            box.left >= last.left - box.height()
        if (sameLine) last!!.union(box) else lines += RectF(box)
    }
    return lines
}

/** Saves annotations as one JSON file per document in app storage. */
internal class AnnotationStore(context: Context) {
    private val directory = File(context.filesDir, "annotations")

    suspend fun load(documentId: String): List<ReaderAnnotation> = withContext(Dispatchers.IO) {
        val file = fileFor(documentId)
        if (!file.isFile) return@withContext emptyList()
        runCatching {
            val array = JSONArray(file.readText())
            List(array.length()) { index -> array.getJSONObject(index).toAnnotation() }
        }.getOrDefault(emptyList())
    }

    suspend fun save(documentId: String, annotations: List<ReaderAnnotation>) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val array = JSONArray()
        annotations.forEach { array.put(it.toJson()) }
        val file = fileFor(documentId)
        val temp = File(directory, "${file.name}.tmp")
        temp.writeText(array.toString())
        if (!temp.renameTo(file)) {
            file.writeText(array.toString())
            temp.delete()
        }
    }

    private fun fileFor(documentId: String): File =
        File(directory, documentId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    private fun ReaderAnnotation.toJson() = JSONObject()
        .put("id", id)
        .put("page", pageIndex)
        .put("text", text)
        .put("color", color.name)
        .put("note", note)
        .put("created", createdAtMillis)
        .put("rects", JSONArray().apply {
            rects.forEach { put(JSONArray().put(it.left.toDouble()).put(it.top.toDouble()).put(it.right.toDouble()).put(it.bottom.toDouble())) }
        })

    private fun JSONObject.toAnnotation(): ReaderAnnotation {
        val rectArray = getJSONArray("rects")
        return ReaderAnnotation(
            id = optString("id").ifBlank { UUID.randomUUID().toString() },
            pageIndex = getInt("page"),
            text = optString("text"),
            rects = List(rectArray.length()) { index ->
                val r = rectArray.getJSONArray(index)
                RectF(r.getDouble(0).toFloat(), r.getDouble(1).toFloat(), r.getDouble(2).toFloat(), r.getDouble(3).toFloat())
            },
            color = HighlightColor.entries.firstOrNull { it.name == optString("color") } ?: HighlightColor.Yellow,
            note = optString("note"),
            createdAtMillis = optLong("created"),
        )
    }
}
