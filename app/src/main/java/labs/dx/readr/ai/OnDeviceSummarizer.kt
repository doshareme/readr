package labs.dx.readr.ai

import android.content.Context
import com.google.common.util.concurrent.ListenableFuture
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ExecutionException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Document briefs with ML Kit's GenAI Summarization API, which runs Gemini Nano on the device
 * through AICore. Nothing leaves the phone.
 *
 * Limits (https://developers.google.com/ml-kit/genai/summarization/android):
 * - Input under 4,000 tokens; articles need more than 400 characters.
 * - Output is at most three bullet points; English, Japanese and Korean only.
 * - Only phones with AICore and Gemini Nano support it ([isSupported]).
 *
 * Longer documents are split into parts that fit, sampled evenly across the whole text when
 * there are more than [MaxParts]. Each part is summarized, then the part summaries are
 * summarized again into the brief.
 */
@Singleton
class OnDeviceSummarizer @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    sealed interface Progress {
        data class Downloading(val downloadedBytes: Long, val totalBytes: Long?) : Progress
        data class Summarizing(val part: Int, val parts: Int) : Progress
        data object Combining : Progress
    }

    /** False on phones without Gemini Nano, where summaries can't run. */
    suspend fun isSupported(): Boolean = withClient { client ->
        runCatching { client.checkFeatureStatus().await() != FeatureStatus.UNAVAILABLE }.getOrDefault(false)
    }

    suspend fun summarize(text: String, onProgress: (Progress) -> Unit): Result<String> = withClient { client ->
        try {
            val normalized = text.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
            if (normalized.length < MinArticleChars) {
                return@withClient Result.failure(IllegalStateException("This document is too short to summarize."))
            }
            prepare(client, onProgress)

            val parts = splitIntoParts(normalized)
            val partSummaries = parts.mapIndexed { index, part ->
                onProgress(Progress.Summarizing(index + 1, parts.size))
                client.summarize(part)
            }
            if (partSummaries.size == 1) return@withClient Result.success(partSummaries.single())

            val combined = partSummaries.joinToString("\n")
            val brief = if (combined.length >= MinArticleChars) {
                onProgress(Progress.Combining)
                client.summarize(combined)
            } else {
                null
            }
            Result.success(
                buildString {
                    if (brief != null) {
                        appendLine("In brief")
                        appendLine(brief)
                        appendLine()
                    }
                    partSummaries.forEachIndexed { index, summary ->
                        appendLine("Part ${index + 1} of ${partSummaries.size}")
                        appendLine(summary)
                        if (index < partSummaries.lastIndex) appendLine()
                    }
                }.trim()
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(IllegalStateException(error.toUserMessage(), error))
        }
    }

    /** Checks the feature and downloads Gemini Nano's summarization model if needed. */
    private suspend fun prepare(client: Summarizer, onProgress: (Progress) -> Unit) {
        when (client.checkFeatureStatus().await()) {
            FeatureStatus.UNAVAILABLE -> throw IllegalStateException(UnsupportedMessage)
            FeatureStatus.DOWNLOADABLE -> client.download(onProgress)
            // DOWNLOADING: the first request waits for the download to finish.
            else -> Unit
        }
    }

    private suspend fun Summarizer.download(onProgress: (Progress) -> Unit) =
        suspendCancellableCoroutine { continuation ->
            var total: Long? = null
            downloadFeature(object : DownloadCallback {
                override fun onDownloadStarted(bytesToDownload: Long) {
                    total = bytesToDownload.takeIf { it > 0 }
                    onProgress(Progress.Downloading(0, total))
                }

                override fun onDownloadProgress(totalBytesDownloaded: Long) {
                    onProgress(Progress.Downloading(totalBytesDownloaded, total))
                }

                override fun onDownloadCompleted() {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onDownloadFailed(e: GenAiException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            })
        }

    private suspend fun Summarizer.summarize(text: String): String =
        runInference(SummarizationRequest.builder(text).build()).await().summary.trim()

    /** Parts of at most [PartChars] characters, broken at paragraph or sentence ends. */
    private fun splitIntoParts(text: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + PartChars, text.length)
            if (end < text.length) {
                val window = text.substring(start, end)
                val cut = window.lastIndexOf("\n\n").takeIf { it > PartChars / 2 }
                    ?: window.lastIndexOf(". ").takeIf { it > PartChars / 2 }?.plus(1)
                    ?: window.lastIndexOf(' ').takeIf { it > 0 }
                if (cut != null) end = start + cut
            }
            parts += text.substring(start, end).trim()
            start = end
        }
        // A short tail can't be summarized on its own: fold it into the part before.
        if (parts.size > 1 && parts.last().length < MinArticleChars) {
            val tail = parts.removeAt(parts.lastIndex)
            parts[parts.lastIndex] = parts.last() + " " + tail
        }
        if (parts.size <= MaxParts) return parts
        // Very long documents: evenly spaced parts so the brief covers the whole text.
        return List(MaxParts) { index -> parts[index * (parts.size - 1) / (MaxParts - 1)] }
    }

    private suspend fun <T> withClient(block: suspend (Summarizer) -> T): T {
        val options = SummarizerOptions.builder(context)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
            .setLanguage(SummarizerOptions.Language.ENGLISH)
            .setLongInputAutoTruncationEnabled(true)
            .build()
        val client = Summarization.getClient(options)
        return try {
            block(client)
        } finally {
            client.close()
        }
    }

    private fun Throwable.toUserMessage(): String {
        val cause = (this as? ExecutionException)?.cause ?: this
        val text = cause.message.orEmpty()
        return when {
            text == UnsupportedMessage -> UnsupportedMessage
            "FEATURE_NOT_FOUND" in text || "606" in text ->
                "Gemini Nano is still setting up on this phone. Stay online and try again later; restarting the phone can help."
            "BINDING_FAILURE" in text || "601" in text ->
                "Couldn’t connect to Android AICore. Update the AICore app from the Play Store, then try again."
            "DOWNLOAD_ERROR" in text ->
                "The summary model couldn’t download. Check your connection and try again."
            else -> "Unable to summarize this document. ${text.take(200)}".trim()
        }
    }

    private companion object {
        /** About 2,250 words: under the 4,000-token input limit with room to spare. */
        const val PartChars = 9_000
        const val MaxParts = 6
        const val MinArticleChars = 400
        const val UnsupportedMessage =
            "On-device summaries need Gemini Nano, which this phone doesn’t support. It’s available on recent flagship phones such as Pixel 9 and later."
    }
}

/** Waits for a ListenableFuture without blocking a thread. */
private suspend fun <T> ListenableFuture<T>.await(): T {
    if (isDone) return withContext(Dispatchers.IO) { getOrThrowCause() }
    return suspendCancellableCoroutine { continuation ->
        addListener({
            try {
                continuation.resume(getOrThrowCause())
            } catch (error: Throwable) {
                continuation.resumeWithException(error)
            }
        }, Runnable::run)
        continuation.invokeOnCancellation { cancel(false) }
    }
}

private fun <T> ListenableFuture<T>.getOrThrowCause(): T = try {
    get()
} catch (error: ExecutionException) {
    throw error.cause ?: error
}
