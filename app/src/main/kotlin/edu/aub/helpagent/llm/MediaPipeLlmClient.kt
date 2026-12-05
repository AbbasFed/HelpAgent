package edu.aub.helpagent.llm

import android.content.Context
import android.os.Debug
import android.util.Log
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.genai.llminference.GraphOptions
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import edu.aub.helpagent.core.agent.AgentOutputParser
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device LLM through MediaPipe LLM Inference (LiteRT). Fully offline: the model is a local
 * .task file (Gemma 3 1B-it int4 by default). No grammar constraints are available, so replies
 * are parsed strictly and anything unusable is handled by the caller.
 *
 * Measured on a Galaxy A34 (Dimensity 1080): GPU ~3 s per 110-token prompt, CPU ~10 s. The GPU
 * is tried first; if it cannot be initialised the CPU is used.
 */
class MediaPipeLlmClient(
    private val context: Context,
    private val modelPath: String,
    /** Context window: prompt tokens + reply tokens. */
    private val maxTokens: Int = 1024,
    /** True for a model that can look at photos (Gemma 3n). */
    private val vision: Boolean = false,
) : LlmClient {
    override val id = "mediapipe:" + File(modelPath).name

    private var engine: LlmInference? = null
    private val mutex = Mutex()
    private val routingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val routingBusy = AtomicBoolean(false)

    data class LoadStats(val loadMs: Long, val pssKbBefore: Int, val pssKbAfter: Int, val backend: String)
    var loadStats: LoadStats? = null
        private set

    val modelExists: Boolean get() = File(modelPath).exists()

    /** Loads the model (seconds on GPU the first time). Safe to call repeatedly. */
    suspend fun ensureLoaded(): LoadStats = mutex.withLock {
        loadStats?.let { return it }
        withContext(Dispatchers.IO) {
            val before = Debug.getPss().toInt()
            val t0 = System.nanoTime()
            var backend = "GPU"
            engine = try { create(LlmInference.Backend.GPU) } catch (e: Exception) {
                Log.w("HelpAgent", "GPU backend unavailable (${e.message?.take(120)}); using CPU")
                backend = "CPU"
                create(LlmInference.Backend.CPU)
            }
            val stats = LoadStats((System.nanoTime() - t0) / 1_000_000, before, Debug.getPss().toInt(), backend)
            loadStats = stats
            Log.i("HelpAgent", "LLM loaded on $backend in ${stats.loadMs} ms, PSS ${stats.pssKbBefore / 1024} -> ${stats.pssKbAfter / 1024} MB")
            stats
        }
    }

    private fun create(backend: LlmInference.Backend): LlmInference = LlmInference.createFromOptions(
        context,
        LlmInference.LlmInferenceOptions.builder().setModelPath(modelPath).setMaxTokens(maxTokens).setPreferredBackend(backend)
            .apply { if (vision) setMaxNumImages(1) }.build(),
    )

    /** The running conversation: the model keeps what was said, so each turn only adds the new message. */
    private class Chat(val id: String, val session: LlmInferenceSession, var tokens: Int)
    private var chat: Chat? = null

    private fun sessionOptions(freeText: Boolean) = LlmInferenceSession.LlmInferenceSessionOptions.builder()
        // Measured on the phone: at 0.6 the small model drifts into jokes and guesses; 0.2 keeps it steady.
        .setTemperature(if (freeText) 0.2f else 0.0f).setTopK(if (freeText) 20 else 1).setRandomSeed(0)
        .apply { if (vision) setGraphOptions(GraphOptions.builder().setEnableVisionModality(true).build()) }
        .build()

    override suspend fun complete(request: LlmRequest): LlmResponse {
        val budget = request.routingBudgetMs ?: return completeNormally(request)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget)
        if (!routingBusy.compareAndSet(false, true)) return LlmResponse("", 0, request.user.length)

        // The caller can fall back while MediaPipe finishes cancelling and releasing its session.
        val reply = CompletableDeferred<LlmResponse>()
        routingScope.launch {
            try {
                reply.complete(completeNormally(request, deadline))
            } catch (e: Exception) {
                reply.completeExceptionally(e)
            } finally {
                routingBusy.set(false)
            }
        }
        return withTimeoutOrNull(budget) { reply.await() } ?: LlmResponse("", budget, request.user.length)
    }

    private suspend fun completeNormally(request: LlmRequest, routingDeadline: Long? = null): LlmResponse {
        ensureLoaded()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                if (routingDeadline != null && System.nanoTime() >= routingDeadline) {
                    return@withContext LlmResponse("", request.routingBudgetMs ?: 0, request.user.length)
                }
                val eng = engine ?: error("LLM not loaded")
                val image = request.imagePath?.takeIf { vision }?.let(::loadImage)
                val t0 = System.nanoTime()
                val convId = request.conversationId
                if (convId == null) {
                    val prompt = if (request.system.isBlank()) request.user else request.system + "\n\n" + request.user
                    // MediaPipe aborts the whole process when the prompt does not fit, so check first
                    // and fail with an ordinary exception the caller can handle.
                    val promptTokens = eng.sizeInTokens(prompt)
                    check(promptTokens < maxTokens - REPLY_RESERVE) { "prompt too long: $promptTokens tokens (window $maxTokens)" }
                    val session = LlmInferenceSession.createFromOptions(eng, sessionOptions(request.freeText && routingDeadline == null))
                    session.addQueryChunk(prompt)
                    image?.let { session.addImage(BitmapImageBuilder(it).build()) }
                    val (text, ended) = generateUntilComplete(session, request, routingDeadline)
                    if (ended) runCatching { session.close() }
                    return@withContext LlmResponse(text, (System.nanoTime() - t0) / 1_000_000, prompt.length)
                }
                // Running conversation. Start a fresh one for a new incident or when the window is
                // nearly full (overflowing it would abort the process).
                val turnTokens = eng.sizeInTokens(request.user) + (if (image != null) IMAGE_TOKENS else 0) + TURN_OVERHEAD
                var c = chat
                if (c == null || c.id != convId || c.tokens + turnTokens > maxTokens - REPLY_RESERVE - 200) {
                    c?.let { runCatching { it.session.close() } }
                    c = Chat(convId, LlmInferenceSession.createFromOptions(eng, sessionOptions(true)), 0)
                    chat = c
                }
                val text = if (c.tokens == 0) request.system + "\n\n" + request.user else request.user
                if (c.tokens == 0) c.tokens += eng.sizeInTokens(request.system)
                try {
                    c.session.addQueryChunk(text)
                    image?.let { c.session.addImage(BitmapImageBuilder(it).build()) }
                    val (reply, ended) = generateUntilComplete(c.session, request)
                    c.tokens += turnTokens + eng.sizeInTokens(reply)
                    if (!ended) chat = null // unusable; leaked rather than closed (see generateUntilComplete)
                    LlmResponse(reply, (System.nanoTime() - t0) / 1_000_000, text.length)
                } catch (e: Exception) {
                    chat = null
                    throw e
                }
            }
        }
    }

    /**
     * Streams the reply and stops the model as soon as one JSON object is complete, or when the
     * reply is clearly too long (a small model can repeat a sentence until the window is full,
     * which costs minutes on a phone).
     */
    private fun generateUntilComplete(
        session: LlmInferenceSession,
        request: LlmRequest,
        routingDeadline: Long? = null,
    ): Pair<String, Boolean> {
        val maxChars = if (request.freeText) MAX_CHAT_CHARS else MAX_REPLY_CHARS
        val startedAt = System.nanoTime()
        var firstTokenAt = 0L
        val out = StringBuilder()
        val enough = CountDownLatch(1)
        val ended = CountDownLatch(1)
        var stopped = false
        val future = session.generateResponseAsync { partial, done ->
            synchronized(out) {
                if (!stopped) {
                    if (out.isEmpty()) firstTokenAt = System.nanoTime()
                    out.append(partial ?: "")
                    request.onPartial?.invoke(out.toString())
                    val complete = when {
                        routingDeadline != null -> '\n' in out.toString().trimStart()
                        request.freeText -> false
                        else -> AgentOutputParser.extractJsonObject(out.toString()) != null
                    }
                    if (done || out.length > maxChars || complete) {
                        stopped = true
                        enough.countDown()
                    }
                }
            }
            if (done) ended.countDown()
        }
        val waitNs = routingDeadline?.let { (it - System.nanoTime()).coerceAtLeast(0) }
            ?: TimeUnit.SECONDS.toNanos(MAX_REPLY_SECONDS)
        val received = enough.await(waitNs, TimeUnit.NANOSECONDS)
        if (!received) Log.w("HelpAgent", "LLM reply timed out")
        synchronized(out) { stopped = true }
        // Closing a session while the native side is still generating crashes the process (it
        // calls back into a released listener). Cancel, wait until generation has really ended,
        // and only then close; if it never ends, leak the session rather than crash.
        if (ended.count > 0L) runCatching { session.cancelGenerateResponseAsync() }
        val reallyEnded = ended.await(30, TimeUnit.SECONDS) || runCatching { future.get(1, TimeUnit.SECONDS) }.isSuccess
        if (reallyEnded) Thread.sleep(50) else Log.w("HelpAgent", "LLM session did not end; not closing it")
        Log.i("HelpAgent", "LLM reply: first word after ${(firstTokenAt - startedAt) / 1_000_000} ms, done after ${(System.nanoTime() - startedAt) / 1_000_000} ms, ${out.length} chars")
        val text = synchronized(out) { out.toString() }
        return (if (routingDeadline == null) text else if (received) text.trimStart().lineSequence().first() else "") to reallyEnded
    }

    /** Photos are scaled down: the model looks at a small image anyway, and a full camera frame costs seconds. */
    private fun loadImage(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    fun close() { chat = null; runCatching { engine?.close() }; engine = null; loadStats = null }

    /** Frees the model's memory, after any load or answer in progress has finished; it reloads on next use. */
    suspend fun release() = mutex.withLock { close() }

    companion object {
        const val REPLY_RESERVE = 160
        const val MAX_REPLY_CHARS = 400
        const val MAX_CHAT_CHARS = 600
        const val IMAGE_TOKENS = 300
        const val TURN_OVERHEAD = 16
        const val MAX_REPLY_SECONDS = 60L
    }
}
