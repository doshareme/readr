package labs.dx.readr.intake

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import labs.dx.core.domain.model.DocumentFormat
import labs.dx.core.domain.repository.StorageRepository
import labs.dx.core.domain.repository.StorageResult
import labs.dx.core.domain.usecase.RecordPdfSelectionUseCase
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Documents arriving from outside the library: "Open with" from other apps, files and links
 * shared to Readr, shared text, and `readr://` links. Each becomes a library entry and opens in
 * the reader.
 *
 * Other apps usually lend a file only for as long as Readr is showing it. When Android will not
 * let Readr keep that access, the file is copied into Readr's own storage so the library entry
 * keeps working. Documents linked from the web are downloaded the same way; a `readr://` link
 * (which any web page can trigger) asks before downloading.
 */
@Singleton
class DocumentIntake @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: StorageRepository,
    private val recordSelection: RecordPdfSelectionUseCase,
) {
    sealed interface State {
        data object Idle : State
        data class Working(val message: String, val progress: Float? = null) : State
        /** A `readr://` link wants to download [url]; waits for [confirmDownload] or [dismiss]. */
        data class ConfirmDownload(val url: String, val host: String, val page: Int?) : State
        data class Failed(val message: String) : State
    }

    /** A document ready to open; [page] is zero-based. */
    data class OpenRequest(val uriString: String, val page: Int?, val serial: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var serial = 0L

    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    private val mutableOpen = MutableStateFlow<OpenRequest?>(null)
    val openRequests: StateFlow<OpenRequest?> = mutableOpen.asStateFlow()

    private val authority = "${context.packageName}.documents"
    private val importsDir get() = File(context.filesDir, "imports")

    /** Handles [intent] if it brings a document or a Readr link; returns whether it did. */
    fun handle(intent: Intent?): Boolean {
        val request = IncomingRequest.from(intent ?: return false, ::streamsOf) ?: return false
        run { process(request) }
        return true
    }

    fun consume(request: OpenRequest) {
        if (mutableOpen.value?.serial == request.serial) mutableOpen.value = null
    }

    fun confirmDownload() {
        val pending = mutableState.value as? State.ConfirmDownload ?: return
        run { openRemote(pending.url, pending.page) }
    }

    fun cancel() {
        job?.cancel()
        mutableState.value = State.Idle
    }

    fun dismiss() = cancel()

    /** Deletes Readr's private copy behind [uriString], if it is one; other files are left alone. */
    fun deleteImportedCopy(uriString: String) {
        val uri = Uri.parse(uriString)
        if (uri.authority != authority) return
        scope.launch(Dispatchers.IO) {
            val file = runCatching { importedFile(uri) }.getOrNull() ?: return@launch
            file.delete()
            file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete()
        }
    }

    private fun run(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IntakeException) {
                mutableState.value = State.Failed(error.message)
            } catch (error: Exception) {
                mutableState.value = State.Failed("Readr couldn’t open this document.")
            }
        }
    }

    private suspend fun process(request: IncomingRequest) {
        when (request) {
            is IncomingRequest.Library -> mutableState.value = State.Idle
            is IncomingRequest.Files -> {
                var first: String? = null
                request.uris.forEachIndexed { index, uri ->
                    val label = if (request.uris.size > 1) "Adding ${index + 1} of ${request.uris.size}…" else "Opening…"
                    mutableState.value = State.Working(label)
                    val imported = importLocal(uri, request.mimeType)
                    if (first == null) first = imported
                }
                open(first ?: throw IntakeException("Nothing to open."), request.page)
            }
            is IncomingRequest.Remote -> {
                if (request.needsConfirmation) {
                    val host = Uri.parse(request.url).host.orEmpty()
                    mutableState.value = State.ConfirmDownload(request.url, host, request.page)
                } else {
                    openRemote(request.url, request.page)
                }
            }
            is IncomingRequest.Text -> {
                mutableState.value = State.Working("Opening…")
                open(saveText(request.text, request.title), page = null)
            }
        }
    }

    private suspend fun openRemote(url: String, page: Int?) {
        mutableState.value = State.Working("Downloading…")
        open(download(url), page)
    }

    private suspend fun open(uriString: String, page: Int?) {
        when (val described = storage.describeDocument(uriString)) {
            is StorageResult.Success -> recordSelection(described.value)
            is StorageResult.Failure -> throw IntakeException("Readr couldn’t read this document.")
        }
        mutableState.value = State.Idle
        mutableOpen.value = OpenRequest(uriString, page, ++serial)
    }

    /** Keeps [uri] if Android allows lasting access, otherwise copies it into Readr. */
    private suspend fun importLocal(uri: Uri, mimeType: String?): String = withContext(Dispatchers.IO) {
        if (uri.authority == authority) return@withContext uri.toString()
        if (uri.scheme == "file") requireReadableFile(uri)
        val resolver = context.contentResolver
        var name: String? = null
        var size: Long? = null
        if (uri.scheme == "content") {
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            name = cursor.getString(0)
                            size = cursor.getLong(1).takeIf { !cursor.isNull(1) }
                        }
                    }
            }
        }
        val type = mimeType ?: runCatching { resolver.getType(uri) }.getOrNull()
        val fileName = documentFileName(name ?: uri.lastPathSegment, type)
            ?: throw IntakeException("Readr can’t open this kind of file.")
        val kept = uri.scheme == "content" && runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        if (kept) return@withContext uri.toString()
        val input = try {
            resolver.openInputStream(uri)
        } catch (_: SecurityException) {
            null
        } ?: throw IntakeException("Readr wasn’t given access to this file.")
        val target = File(importsDir, "${shortHash("$fileName|${size ?: -1}")}/$fileName")
        input.use { copyInto(target, it, size, "Copying $fileName") }
        uriFor(target)
    }

    private suspend fun download(url: String): String = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Readr")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IntakeException("The link didn’t return a document (error $code).")
            val length = connection.contentLengthLong.takeIf { it > 0 }
            if (length != null && length > MaxDownloadBytes) throw IntakeException("This document is too large to download.")
            val type = connection.contentType?.substringBefore(';')?.trim()
            val fileName = documentFileName(
                contentDispositionName(connection.getHeaderField("Content-Disposition"))
                    ?: Uri.parse(connection.url.toString()).lastPathSegment,
                type,
            ) ?: throw IntakeException("This link isn’t a document Readr can open.")
            val target = File(importsDir, "web-${shortHash(url)}/$fileName")
            connection.inputStream.use { copyInto(target, it, length, "Downloading $fileName", MaxDownloadBytes) }
            uriFor(target)
        } catch (error: IOException) {
            throw IntakeException("Couldn’t download the document. Check the connection and try again.")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun saveText(text: String, title: String?): String = withContext(Dispatchers.IO) {
        val base = (title?.takeIf { it.isNotBlank() } ?: text.trim().lineSequence().first().take(48))
            .let(::sanitizeFileName).ifBlank { "Shared text" }
        val target = File(importsDir, "text-${shortHash(text)}/$base.txt")
        if (!target.isFile) {
            target.parentFile?.mkdirs()
            target.writeText(text)
        }
        uriFor(target)
    }

    private suspend fun copyInto(target: File, input: InputStream, size: Long?, label: String, limit: Long = Long.MAX_VALUE) {
        // The same file shared again reuses its copy, and so its library entry and progress.
        if (target.isFile && size != null && target.length() == size) return
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, ".${target.name}.part")
        try {
            partial.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                var lastReport = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (copied > limit) throw IntakeException("This document is too large to download.")
                    if (copied - lastReport > 256 * 1024) {
                        lastReport = copied
                        mutableState.value = State.Working("$label…", size?.let { copied / it.toFloat() })
                    }
                }
            }
            if (!partial.renameTo(target)) throw IOException("Couldn’t save ${target.name}")
        } finally {
            partial.delete()
        }
    }

    private fun uriFor(file: File): String = FileProvider.getUriForFile(context, authority, file).toString()

    private fun importedFile(uri: Uri): File {
        // FileProvider paths look like /imports/<folder>/<name>.
        val relative = uri.pathSegments.drop(1).joinToString("/")
        val file = File(importsDir, relative).canonicalFile
        require(file.path.startsWith(importsDir.canonicalPath + File.separator))
        return file
    }

    /** file:// is allowed for other apps' files only, never Readr's own private storage. */
    private fun requireReadableFile(uri: Uri) {
        val path = uri.path ?: throw IntakeException("Readr can’t open this file.")
        val file = File(path).canonicalFile
        val ownData = File(context.applicationInfo.dataDir).canonicalPath
        if (file.path.startsWith(ownData)) throw IntakeException("Readr can’t open this file.")
    }

    private fun streamsOf(intent: Intent): List<Uri> {
        val single = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val multiple = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val clip = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }
        return (listOfNotNull(single) + multiple.orEmpty() + clip.orEmpty()).distinct()
    }
}

/** What an incoming intent asks for, before any file work. */
internal sealed interface IncomingRequest {
    data object Library : IncomingRequest
    data class Files(val uris: List<Uri>, val mimeType: String?, val page: Int? = null) : IncomingRequest
    data class Remote(val url: String, val page: Int?, val needsConfirmation: Boolean) : IncomingRequest
    data class Text(val text: String, val title: String?) : IncomingRequest

    companion object {
        fun from(intent: Intent, streams: (Intent) -> List<Uri>): IncomingRequest? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { fromViewUri(it, intent.type) }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val uris = streams(intent)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                when {
                    uris.isNotEmpty() -> Files(uris, intent.type?.takeUnless { it.endsWith("/*") })
                    text.isNullOrBlank() -> null
                    else -> fromSharedText(text, intent.getStringExtra(Intent.EXTRA_SUBJECT))
                }
            }
            else -> null
        }

        fun fromViewUri(uri: Uri, type: String?): IncomingRequest? = when (uri.scheme?.lowercase()) {
            "readr" -> fromReadrLink(uri)
            "content", "file" -> Files(listOf(uri), type)
            // The app that sent the link (usually a browser) already asked the user.
            "http", "https" -> Remote(uri.toString(), page = null, needsConfirmation = false)
            else -> null
        }

        /**
         * `readr://library` opens the library; `readr://open?url=<link>&page=<n>` opens a document,
         * where the link is https (downloaded after asking) or a content:// URI shared with Readr.
         */
        fun fromReadrLink(uri: Uri): IncomingRequest? {
            val page = uri.getQueryParameter("page")?.toIntOrNull()?.takeIf { it >= 1 }?.minus(1)
            return when (uri.host?.lowercase()) {
                "library", null, "" -> Library
                "open" -> {
                    val target = (uri.getQueryParameter("url") ?: uri.getQueryParameter("uri"))
                        ?.let(Uri::parse) ?: return Library
                    when (target.scheme?.lowercase()) {
                        "https", "http" -> Remote(target.toString(), page, needsConfirmation = true)
                        "content" -> Files(listOf(target), mimeType = null, page = page)
                        // Never file://: a web page must not be able to point at local files.
                        else -> null
                    }
                }
                else -> null
            }
        }

        /** A shared link to a document or web page is downloaded; other text opens as text. */
        fun fromSharedText(text: String, subject: String?): IncomingRequest {
            val trimmed = text.trim()
            val link = UrlPattern.find(trimmed)?.value
            if (link != null && trimmed.length <= link.length + 200) {
                val linked = Uri.parse(link)
                return if (linked.scheme == "readr") fromReadrLink(linked) ?: Text(trimmed, subject)
                else Remote(link, page = null, needsConfirmation = false)
            }
            return Text(trimmed, subject)
        }

        private val UrlPattern = Regex("""(?i)\b(?:https?|readr)://[^\s<>"']+""")
    }
}

/** A user-facing failure. */
internal class IntakeException(override val message: String) : Exception(message)

private const val MaxDownloadBytes = 300L * 1024 * 1024

/** A safe file name with an extension Readr can open, or null if the type isn't supported. */
internal fun documentFileName(rawName: String?, mimeType: String?): String? {
    val name = sanitizeFileName(rawName.orEmpty().substringAfterLast('/'))
    if (DocumentFormat.isSupportedName(name)) return name
    val extension = MimeExtensions[mimeType?.lowercase()] ?: return null
    val base = name.ifBlank { "Document" }
    return "$base.$extension"
}

internal fun sanitizeFileName(name: String): String =
    name.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_").trim().trimStart('.').take(120)

internal fun contentDispositionName(header: String?): String? {
    if (header == null) return null
    Regex("""(?i)filename\*\s*=\s*UTF-8''([^;]+)""").find(header)?.let {
        return Uri.decode(it.groupValues[1].trim('"', ' '))
    }
    return Regex("""(?i)filename\s*=\s*"?([^";]+)"?""").find(header)?.groupValues?.get(1)?.trim()
}

private val MimeExtensions = mapOf(
    "application/pdf" to "pdf",
    "application/epub+zip" to "epub",
    "application/vnd.apple.ibooks+zip" to "ibooks",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/msword" to "doc",
    "text/plain" to "txt",
    "text/html" to "html",
    "application/xhtml+xml" to "html",
    "application/x-cbz" to "cbz",
    "application/vnd.comicbook+zip" to "cbz",
    "application/x-cbr" to "cbr",
    "application/vnd.comicbook-rar" to "cbr",
    "application/x-cb7" to "cb7",
    "application/x-cbt" to "cbt",
    "application/vnd.ms-htmlhelp" to "chm",
    "application/x-chm" to "chm",
)

private fun shortHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
