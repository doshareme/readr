package labs.dx.tts.engine

import android.content.Context
import android.util.Log
import com.google.android.play.core.assetpacks.AssetPackManager
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackState
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Delivers Readr's voice models through on-demand Play asset packs (Play Asset Delivery).
 *
 * Each voice pack holds one zip. [fetchFile] asks Play for the pack and returns the zip once it is on
 * the device; the engine unzips it into its own folder and then calls [release] so the pack's
 * copy doesn't take up storage twice.
 *
 * Play can only deliver packs to apps installed from Google Play. Elsewhere (Android Studio
 * runs, sideloaded APKs) [fetchZip] returns null and the engines download the same pinned files
 * directly instead.
 */
@Singleton
class ModelPackInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val manager: AssetPackManager by lazy { AssetPackManagerFactory.getInstance(context) }

    /**
     * The file [fileName] from asset pack [pack], fetching the pack first if needed.
     * [onProgress] gets bytes downloaded and the total, when Play knows it.
     *
     * Packs over 200 MB wait for Wi-Fi (or the user's OK) on mobile data. With
     * [onWaitingForWifi] set, the fetch keeps waiting and reports it; without it, waiting
     * counts as unavailable so the caller can download a small file directly.
     *
     * Returns null when Play can't deliver the pack.
     */
    suspend fun fetchFile(
        pack: String,
        fileName: String,
        onWaitingForWifi: (() -> Unit)? = null,
        onProgress: (Long, Long?) -> Unit,
    ): File? {
        located(pack, fileName)?.let { return it }
        val finalStatuses = if (onWaitingForWifi == null) FinalStatuses else FinalStatuses - WaitingStatuses
        val finalState = try {
            callbackFlow {
                val listener = AssetPackStateUpdateListener { state ->
                    if (state.name() == pack) trySend(state)
                }
                manager.registerListener(listener)
                manager.fetch(listOf(pack))
                    .addOnSuccessListener { states -> states.packStates()[pack]?.let { trySend(it) } }
                    .addOnFailureListener { error -> close(error) }
                awaitClose { manager.unregisterListener(listener) }
            }.first { state ->
                when (state.status()) {
                    AssetPackStatus.DOWNLOADING ->
                        onProgress(state.bytesDownloaded(), state.totalBytesToDownload().takeIf { it > 0L })
                    in WaitingStatuses -> onWaitingForWifi?.invoke()
                }
                state.status() in finalStatuses
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.i(Tag, "Asset pack $pack unavailable from Play: ${error.message}")
            return null
        }
        if (finalState.status() != AssetPackStatus.COMPLETED) {
            Log.i(Tag, "Asset pack $pack ended with status ${finalState.status()} (error ${finalState.errorCode()})")
            return null
        }
        return located(pack, fileName)
    }

    /**
     * Asks the user to allow a waiting download (large pack on mobile data, or one that needs
     * confirmation). Call from the foreground activity.
     */
    @Suppress("DEPRECATION")
    fun showConfirmationDialog(activity: android.app.Activity) {
        runCatching { manager.showConfirmationDialog(activity) }
            .onFailure { Log.w(Tag, "Unable to show the download confirmation", it) }
    }

    /** Removes the pack's own copy once its contents have been unzipped. */
    fun release(pack: String) {
        runCatching { manager.removePack(pack) }
            .onFailure { Log.w(Tag, "Unable to remove asset pack $pack", it) }
    }

    private fun located(pack: String, fileName: String): File? {
        val path = runCatching { manager.getPackLocation(pack)?.assetsPath() }.getOrNull() ?: return null
        return File(path, fileName).takeIf { it.isFile }
    }

    companion object {
        private const val Tag = "ModelPackInstaller"

        private val WaitingStatuses = setOf(
            AssetPackStatus.WAITING_FOR_WIFI,
            AssetPackStatus.REQUIRES_USER_CONFIRMATION,
        )
        private val FinalStatuses = setOf(
            AssetPackStatus.COMPLETED,
            AssetPackStatus.FAILED,
            AssetPackStatus.CANCELED,
            AssetPackStatus.NOT_INSTALLED,
        ) + WaitingStatuses

        /** Unzips [zip] into [destination], refusing entries that would land outside it. */
        suspend fun unzip(zip: File, destination: File) = withContext(Dispatchers.IO) {
            destination.mkdirs()
            val root = destination.canonicalPath + File.separator
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = input.nextEntry ?: break
                    val output = File(destination, entry.name).canonicalFile
                    if (!output.path.startsWith(root)) throw IOException("Invalid path in model pack: ${entry.name}")
                    if (entry.isDirectory) {
                        output.mkdirs()
                    } else {
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { out ->
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                out.write(buffer, 0, count)
                            }
                            out.fd.sync()
                        }
                    }
                }
            }
        }
    }
}
