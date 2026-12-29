package labs.dx.readr.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import labs.dx.tts.engine.ModelPackInstaller

/**
 * The on-device model behind Ask: Qwen3.5-4B (Apache-2.0) in LiteRT-LM format, the
 * Mixed INT4 file its model card recommends for 8 GB phones on the CPU.
 * https://huggingface.co/litert-community/Qwen3.5-4B
 *
 * The 2.75 GB file is larger than Google Play's 1.5 GB limit per asset pack, so it ships split
 * across two on-demand packs (`:ask_model_part1_pack`, `:ask_model_part2_pack`, built by
 * scripts/build-model-packs.sh). Each part is fetched, appended to the model file and removed
 * before the next, so the phone needs about 4.2 GB free at most, then keeps 2.75 GB.
 * Builds not installed from Google Play download the same pinned file from Hugging Face.
 * Either way the result is checked against the file's SHA-256 before it is used.
 */
@Singleton
class AskModelStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val packs: ModelPackInstaller,
) {
    sealed interface Progress {
        data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : Progress
        /** Play is holding the download for Wi-Fi or the user's OK to use mobile data. */
        data object WaitingForWifi : Progress
        data object Verifying : Progress
    }

    private val directory = File(context.filesDir, "ask-model")
    val modelFile = File(directory, ModelFileName)
    private val partialFile = File(directory, "$ModelFileName.partial")

    val isInstalled: Boolean get() = modelFile.isFile && modelFile.length() == ModelSize

    /** Why this phone can't run the model, or null when it can. */
    fun unsupportedReason(): String? {
        val abis = Build.SUPPORTED_64_BIT_ABIS.toSet()
        if ("arm64-v8a" !in abis && "x86_64" !in abis) return "Ask needs a 64-bit phone."
        val memory = ActivityManager.MemoryInfo().also {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
        }
        // 8 GB phones report a little under 8 GB of usable memory.
        if (memory.totalMem < MinTotalMemoryBytes) {
            return "Ask runs Qwen3.5 4B on the phone and needs about 8 GB of memory. This phone has ${memory.totalMem / 1_000_000_000} GB."
        }
        return null
    }

    /** Downloads and checks the model. Resumes an interrupted download. */
    suspend fun install(onProgress: (Progress) -> Unit) = withContext(Dispatchers.IO) {
        if (isInstalled) return@withContext
        directory.mkdirs()
        val stillNeeded = ModelSize - partialFile.length().coerceAtMost(ModelSize) + Parts.maxOf { it.size } + StorageMarginBytes
        if (directory.usableSpace < stillNeeded) {
            val gigabytes = "%.1f".format(stillNeeded / 1_000_000_000.0)
            throw IOException("Ask needs about $gigabytes GB free to download its model. Free up some space and try again.")
        }
        if (!installFromPlay(onProgress)) downloadDirectly(onProgress)
        onProgress(Progress.Verifying)
        if (partialFile.length() != ModelSize || sha256(partialFile) != ModelSha256) {
            partialFile.delete()
            throw IOException("The downloaded model didn’t pass its check. Try the download again.")
        }
        modelFile.delete()
        if (!partialFile.renameTo(modelFile)) throw IOException("Unable to save the model. Check available storage.")
    }

    fun remove() {
        modelFile.delete()
        partialFile.delete()
        Parts.forEach { packs.release(it.pack) }
    }

    fun confirmMobileData(activity: android.app.Activity) = packs.showConfirmationDialog(activity)

    /** Appends each Play pack's part in turn. False when Play can't deliver them. */
    private suspend fun installFromPlay(onProgress: (Progress) -> Unit): Boolean {
        for (part in Parts) {
            if (partialFile.length() >= part.end) continue
            // Drop anything past the start of this part (an interrupted append).
            RandomAccessFile(partialFile, "rw").use { it.setLength(part.start) }
            val file = packs.fetchFile(
                pack = part.pack,
                fileName = part.fileName,
                onWaitingForWifi = { onProgress(Progress.WaitingForWifi) },
            ) { downloaded, _ ->
                onProgress(Progress.Downloading(part.start + downloaded.coerceAtMost(part.size), ModelSize))
            } ?: return false
            if (file.length() != part.size) throw IOException("Model part ${part.index} from Google Play is incomplete.")
            FileOutputStream(partialFile, true).use { output ->
                file.inputStream().use { it.copyTo(output, BufferBytes) }
                output.fd.sync()
            }
            packs.release(part.pack)
        }
        return true
    }

    /** Range-resumable download of the pinned file from Hugging Face. */
    private suspend fun downloadDirectly(onProgress: (Progress) -> Unit) {
        var offset = partialFile.length().coerceAtMost(ModelSize)
        if (offset == ModelSize) return
        val connection = (URL(ModelUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Readr-Android")
            if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
        }
        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> Unit
                HttpURLConnection.HTTP_OK -> offset = 0L // Server ignored the range: start over.
                else -> throw IOException("Model download returned HTTP ${connection.responseCode}.")
            }
            RandomAccessFile(partialFile, "rw").use { it.setLength(offset) }
            connection.inputStream.use { input ->
                FileOutputStream(partialFile, true).use { output ->
                    val buffer = ByteArray(BufferBytes)
                    var written = offset
                    var lastUpdate = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        if (written > ModelSize) throw IOException("The model download is larger than expected.")
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 250) {
                            lastUpdate = now
                            onProgress(Progress.Downloading(written, ModelSize))
                        }
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BufferBytes)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class Part(val index: Int, val pack: String, val fileName: String, val start: Long, val size: Long) {
        val end: Long get() = start + size
    }

    companion object {
        const val DisplayName = "Qwen3.5 4B"
        const val ModelFileName = "Qwen3.5-4B_mixed_int4.litertlm"
        const val ModelSize = 2_754_166_784L
        private const val ModelSha256 = "878e5d1926ecc4930e24c62de43a7038edeeb0c57446231086b139892984a5fd"
        private const val ModelRevision = "598393e9548d831df216fe6b528be305769f1119"
        private const val ModelUrl =
            "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/$ModelRevision/$ModelFileName?download=true"

        /** Must match PART_BYTES in scripts/build-model-packs.sh. */
        private const val PartBytes = 1_400_000_000L
        private val Parts = listOf(
            Part(1, "ask_model_part1", "ask-model.part1", 0L, PartBytes),
            Part(2, "ask_model_part2", "ask-model.part2", PartBytes, ModelSize - PartBytes),
        )
        private const val MinTotalMemoryBytes = 7_000_000_000L
        private const val StorageMarginBytes = 300_000_000L
        private const val BufferBytes = 1 shl 20
    }
}
