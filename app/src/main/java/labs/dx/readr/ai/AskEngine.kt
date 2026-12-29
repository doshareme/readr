package labs.dx.readr.ai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Runs Ask's model with LiteRT-LM on the CPU, as the model card recommends for 8 GB phones.
 * Loading takes several seconds (about 18 s cold on a Galaxy S26), so load once per reader and
 * [close] when done. Each question gets its own short conversation; earlier turns are passed
 * in the prompt.
 */
class AskEngine(private val modelPath: String, private val cacheDir: String) : AutoCloseable {
    private var engine: Engine? = null

    suspend fun load() = withContext(Dispatchers.IO) {
        if (engine != null) return@withContext
        val loaded = Engine(
            EngineConfig(
                modelPath = modelPath,
                backend = Backend.CPU(),
                // The model's attention layers keep a 4,096-token budget.
                maxNumTokens = MaxContextTokens,
                // The engine writes caches here, never next to the model.
                cacheDir = cacheDir,
            )
        )
        loaded.initialize()
        engine = loaded
    }

    /** Streams the answer as text pieces. Cancelling the collector stops generation. */
    fun answer(
        systemInstruction: String,
        prompt: String,
        temperature: Float,
        topK: Int,
        maxOutputTokens: Int,
    ): Flow<String> = flow {
        val loaded = engine ?: error("The Ask model isn’t loaded yet.")
        loaded.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(systemInstruction),
                samplerConfig = SamplerConfig(topK = topK, topP = 0.95, temperature = temperature.toDouble()),
                maxOutputToken = maxOutputTokens,
            )
        ).use { conversation ->
            try {
                conversation.sendMessageAsync(prompt).collect { message ->
                    val text = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    if (text.isNotEmpty()) emit(text)
                }
            } catch (cancelled: CancellationException) {
                conversation.cancelProcess()
                throw cancelled
            }
        }
    }.flowOn(Dispatchers.IO)

    override fun close() {
        engine?.close()
        engine = null
    }

    private companion object {
        const val MaxContextTokens = 4_096
    }
}
