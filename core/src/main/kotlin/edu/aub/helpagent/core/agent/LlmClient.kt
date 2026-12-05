package edu.aub.helpagent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

data class LlmRequest(
    val system: String,
    val user: String,
    val maxTokens: Int = 256,
    /** false = the reply is one JSON object (generation stops when it is complete); true = ordinary sentences. */
    val freeText: Boolean = false,
    /** A photo to look at (file path); only models with vision use it. */
    val imagePath: String? = null,
    /**
     * Non-null = one running conversation: a client that can keep context reads [system] once and
     * then only each new [user] turn, instead of the whole prompt every time.
     */
    val conversationId: String? = null,
    /** Called with the reply so far while it is being generated. */
    val onPartial: ((String) -> Unit)? = null,
    /** Optional end-to-end budget for a one-line routing reply. */
    val routingBudgetMs: Long? = null,
)

data class LlmResponse(val text: String, val latencyMs: Long, val promptChars: Int)

interface LlmClient {
    val id: String
    suspend fun complete(request: LlmRequest): LlmResponse
}

/**
 * Scripted client for tests and the scenario runner. Responses are consumed in order; when the
 * script runs out, [fallback] is returned. A matcher list allows "when the prompt contains X, answer Y".
 */
class FakeLlmClient(
    responses: List<String> = emptyList(),
    private val fallback: String = """{"thought":"nothing left","say":"I am not sure what to do next. Press Call help or tell me what changed."}""",
) : LlmClient {
    override val id = "fake"
    private val queue = ArrayDeque(responses)
    private val rules = mutableListOf<Pair<(String) -> Boolean, (String) -> String>>()
    val prompts = mutableListOf<LlmRequest>()

    fun enqueue(vararg r: String) { queue.addAll(r) }
    fun whenPrompt(predicate: (String) -> Boolean, respond: (String) -> String) { rules += predicate to respond }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        prompts += request
        val text = queue.removeFirstOrNull()
            ?: rules.firstOrNull { it.first(request.user) }?.second?.invoke(request.user)
            ?: fallback
        return LlmResponse(text, 0, request.system.length + request.user.length)
    }
}

/**
 * Desktop-only client for the evaluation suite (M5): talks to a local llama.cpp `llama-server`
 * (OpenAI-compatible /v1/chat/completions) running the same Gemma model as the phone.
 * Never used inside the Android app.
 */
class LlamaServerLlmClient(
    private val baseUrl: String = "http://127.0.0.1:8080",
    private val model: String = "gemma",
    private val temperature: Double = 0.0,
) : LlmClient {
    override val id = "llama-server"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        val body = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("temperature", JsonPrimitive(temperature))
            put("max_tokens", JsonPrimitive(request.maxTokens))
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", JsonPrimitive("system")); put("content", JsonPrimitive(request.system)) })
                add(buildJsonObject { put("role", JsonPrimitive("user")); put("content", JsonPrimitive(request.user)) })
            })
            // llama-server supports JSON-schema constrained output; ask for an object.
            put("response_format", buildJsonObject { put("type", JsonPrimitive("json_object")) })
        }.toString()
        val t0 = System.nanoTime()
        val conn = (URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 120_000
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        val text = conn.inputStream.bufferedReader().readText()
        val content = json.parseToJsonElement(text).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
        return LlmResponse(content, (System.nanoTime() - t0) / 1_000_000, request.system.length + request.user.length)
    }
}
