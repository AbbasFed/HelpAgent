package edu.aub.helpagent.llm

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Debug-only prompt bench. Reads raw prompts from a JSON file on the phone, runs each through the
 * on-device model and logs the raw replies (logcat tag HelpAgentBench, and files/bench-out.json).
 * Lets prompt designs be compared on the real device without rebuilding the app:
 *   adb push bench.json /data/local/tmp/llm/ ; adb shell am start -n edu.aub.helpagent/.ui.MainActivity --es bench /data/local/tmp/llm/bench.json
 */
object LlmBench {
    @Serializable data class Case(val id: String, val prompt: String)
    @Serializable data class Spec(
        val model: String = "/data/local/tmp/llm/gemma3-1b-it-int4.task",
        val backend: String = "CPU",
        val maxTokens: Int = 2048,
        val temperature: Float = 0f,
        val topK: Int = 1,
        val maxReplyChars: Int = 400,
        val stopAtJson: Boolean = true,
        val cases: List<Case>,
    )
    @Serializable data class Result(val id: String, val promptTokens: Int, val firstTokenMs: Long, val totalMs: Long, val reply: String)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    @Volatile private var running = false

    fun run(context: Context, specPath: String) {
        if (running) return
        running = true
        Thread {
            try {
                val spec = json.decodeFromString(Spec.serializer(), File(specPath).readText())
                val t0 = System.nanoTime()
                val engine = LlmInference.createFromOptions(
                    context,
                    LlmInference.LlmInferenceOptions.builder().setModelPath(spec.model).setMaxTokens(spec.maxTokens)
                        .setPreferredBackend(if (spec.backend == "GPU") LlmInference.Backend.GPU else LlmInference.Backend.CPU).build(),
                )
                Log.i(TAG, "loaded ${spec.backend} in ${(System.nanoTime() - t0) / 1_000_000} ms")
                val results = spec.cases.map { c -> one(engine, spec, c).also { Log.i(TAG, "CASE ${it.id} tokens=${it.promptTokens} first=${it.firstTokenMs}ms total=${it.totalMs}ms reply=${it.reply.replace("\n", "\n")}") } }
                File(context.filesDir, "bench-out.json").writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Result.serializer()), results))
                engine.close()
                Log.i(TAG, "DONE ${results.size} cases")
            } catch (e: Throwable) {
                Log.e(TAG, "FAILED ${e.javaClass.simpleName}: ${e.message}")
            } finally { running = false }
        }.start()
    }

    private fun one(engine: LlmInference, spec: Spec, c: Case): Result {
        val tokens = engine.sizeInTokens(c.prompt)
        if (tokens >= spec.maxTokens - 100) return Result(c.id, tokens, 0, 0, "SKIPPED: prompt too long")
        val options = LlmInferenceSession.LlmInferenceSessionOptions.builder().setTemperature(spec.temperature).setTopK(spec.topK).setRandomSeed(0).build()
        val session = LlmInferenceSession.createFromOptions(engine, options)
        session.addQueryChunk(c.prompt)
        val out = StringBuilder()
        val enough = CountDownLatch(1)
        val ended = CountDownLatch(1)
        var stopped = false
        var first = 0L
        var lateCallbacks = 0
        val t0 = System.nanoTime()
        val future = session.generateResponseAsync { partial, done ->
            synchronized(out) {
                if (stopped) lateCallbacks++ else {
                    if (first == 0L) first = (System.nanoTime() - t0) / 1_000_000
                    out.append(partial ?: "")
                    val complete = spec.stopAtJson && edu.aub.helpagent.core.agent.AgentOutputParser.extractJsonObject(out.toString()) != null
                    if (done || complete || out.length > spec.maxReplyChars) { stopped = true; enough.countDown() }
                }
            }
            if (done) ended.countDown()
        }
        enough.await(120, TimeUnit.SECONDS)
        val total = (System.nanoTime() - t0) / 1_000_000
        synchronized(out) { stopped = true }
        // Closing a session while the native side is still generating crashes the process, so
        // cancel and then wait until generation has really ended before closing.
        if (ended.count > 0) {
            val c0 = System.nanoTime()
            runCatching { session.cancelGenerateResponseAsync() }.onFailure { Log.w(TAG, "cancel failed: ${it.message}") }
            val endedInTime = ended.await(60, TimeUnit.SECONDS) || runCatching { future.get(1, TimeUnit.SECONDS) }.isSuccess
            Log.i(TAG, "cancel ${c.id}: ended=$endedInTime after ${(System.nanoTime() - c0) / 1_000_000} ms, lateCallbacks=$lateCallbacks, futureDone=${future.isDone}")
            if (endedInTime) { Thread.sleep(100); session.close() }
        } else session.close()
        return Result(c.id, tokens, first, total, synchronized(out) { out.toString() })
    }

    private const val TAG = "HelpAgentBench"
}
