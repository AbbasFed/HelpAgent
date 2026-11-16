package edu.aub.helpagent.llm

import android.content.Context
import android.os.Debug
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import edu.aub.helpagent.core.agent.AgentOutputParser
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * On-device LLM through MediaPipe LLM Inference (LiteRT). Fully offline: the model is a local
 * .task file (Gemma 3 1B-it int4 by default). No grammar constraints are available, so the
 * agent loop relies on strict parsing + one repair.
 *
 * Gemma uses a chat template; the system prompt is folded into the single user turn.
 */
class MediaPipeLlmClient(
    private val context: Context,
    private val modelPath: String,
    /** Context window: prompt tokens + reply tokens. The agent prompt alone is about 1,000. */
    private val maxTokens: Int = 2048,
) : LlmClient {
    override val id = "mediapipe:" + File(modelPath).name

    private var engine: LlmInference? = null
    private val mutex = Mutex()

    data class LoadStats(val loadMs: Long, val pssKbBefore: Int, val pssKbAfter: Int)
    var loadStats: LoadStats? = null
        private set

    val modelExists: Boolean get() = File(modelPath).exists()

    /** Loads the model (seconds). Safe to call repeatedly. */
    suspend fun ensureLoaded(): LoadStats = mutex.withLock {
        loadStats?.let { return it }
        withContext(Dispatchers.IO) {
            val before = Debug.getPss().toInt()
            val t0 = System.nanoTime()
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(maxTokens)
                .setPreferredBackend(LlmInference.Backend.CPU)
                .build()
            engine = LlmInference.createFromOptions(context, options)
            val stats = LoadStats((System.nanoTime() - t0) / 1_000_000, before, Debug.getPss().toInt())
            loadStats = stats
            Log.i("HelpAgent", "LLM loaded in ${stats.loadMs} ms, PSS ${stats.pssKbBefore / 1024} -> ${stats.pssKbAfter / 1024} MB")
            stats
        }
    }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        ensureLoaded()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val eng = engine ?: error("LLM not loaded")
                val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                    .setTemperature(0.0f)
                    .setTopK(1)
                    .setRandomSeed(0)
                    .build()
                val prompt = request.system + "\n\n" + request.user
                // MediaPipe aborts the whole process when the prompt does not fit, so check first
                // and fail with an ordinary exception the agent loop turns into its fallback.
                val promptTokens = eng.sizeInTokens(prompt)
                check(promptTokens < maxTokens - REPLY_RESERVE) { "prompt too long: $promptTokens tokens (window $maxTokens)" }
                val t0 = System.nanoTime()
                val text = LlmInferenceSession.createFromOptions(eng, sessionOptions).use { session ->
                    session.addQueryChunk(prompt)
                    generateUntilComplete(session)
                }
                LlmResponse(text, (System.nanoTime() - t0) / 1_000_000, prompt.length)
            }
        }
    }

    /**
     * Streams the reply and stops the model as soon as one JSON object is complete, or when the
     * reply is clearly too long (a small model can loop on a sentence until the window is full,
     * which costs minutes on a phone CPU). A truncated reply is handled by the parser + repair.
     */
    private fun generateUntilComplete(session: LlmInferenceSession): String {
        val out = StringBuilder()
        val finished = java.util.concurrent.CountDownLatch(1)
        var stopped = false
        val future = session.generateResponseAsync { partial, done ->
            synchronized(out) {
                if (!stopped) {
                    out.append(partial ?: "")
                    if (done || out.length > MAX_REPLY_CHARS || AgentOutputParser.extractJsonObject(out.toString()) != null) {
                        stopped = true
                        finished.countDown()
                    }
                }
            }
        }
        val inTime = finished.await(MAX_REPLY_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
        synchronized(out) { stopped = true }
        if (!future.isDone) {
            runCatching { session.cancelGenerateResponseAsync() }
            runCatching { future.get(5, java.util.concurrent.TimeUnit.SECONDS) }
        }
        if (!inTime) Log.w("HelpAgent", "LLM reply timed out after $MAX_REPLY_SECONDS s")
        return synchronized(out) { out.toString() }
    }

    companion object {
        const val REPLY_RESERVE = 160
        const val MAX_REPLY_CHARS = 500
        const val MAX_REPLY_SECONDS = 90L
    }

    fun close() { runCatching { engine?.close() }; engine = null; loadStats = null }
}
