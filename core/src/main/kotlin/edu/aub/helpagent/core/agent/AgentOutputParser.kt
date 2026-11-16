package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.tools.ToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** The two legal shapes of an agent step. */
sealed class AgentOutput {
    abstract val thought: String
    data class Action(override val thought: String, val call: ToolCall) : AgentOutput()
    data class Say(override val thought: String, val text: String) : AgentOutput()
}

sealed class ParseResult {
    data class Ok(val output: AgentOutput) : ParseResult()
    data class Invalid(val reason: String) : ParseResult()
}

/**
 * Strict parser for the ReAct JSON. We do not have grammar-constrained decoding on MediaPipe,
 * so: extract the first balanced JSON object, require exactly one of `action` / `say`,
 * and reject everything else. The loop may ask for one repair.
 */
object AgentOutputParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    const val MAX_SAY_WORDS = 24

    fun parse(raw: String): ParseResult {
        // A small model sometimes stops one brace early; close what it left open.
        val candidate = extractJsonObject(raw) ?: extractJsonObject(raw.trimEnd() + "}") ?: extractJsonObject(raw.trimEnd() + "}}")
            ?: return ParseResult.Invalid("no JSON object found in output")
        val obj = try { json.parseToJsonElement(candidate).jsonObject } catch (e: Exception) {
            return ParseResult.Invalid("malformed JSON: ${e.message?.take(80)}")
        }
        val thought = (obj["thought"] as? JsonPrimitive)?.contentOrNull ?: ""
        // Flat shape {"tool":..,"args":..} is what the on-device prompt asks for; the nested
        // ReAct shape {"thought":..,"action":{..}} is accepted too.
        val flatTool = (obj["tool"] as? JsonPrimitive)?.contentOrNull
        val action = obj["action"] ?: if (flatTool != null && flatTool != "say") obj else null
        // {"tool":"say","args":{"text":".."}} is a common small-model variant of {"say":".."}.
        val say = obj["say"] ?: if (flatTool == "say") (obj["args"] as? JsonObject)?.values?.firstOrNull() else null
        if (action != null && say != null) return ParseResult.Invalid("output has both 'action' and 'say'; use exactly one")
        if (action == null && say == null) return ParseResult.Invalid("output has neither 'action' nor 'say'")
        if (say != null) {
            val text = (say as? JsonPrimitive)?.contentOrNull ?: return ParseResult.Invalid("'say' must be a string")
            if (text.isBlank()) return ParseResult.Invalid("'say' is empty")
            val words = text.trim().split(Regex("\\s+"))
            val clipped = if (words.size > MAX_SAY_WORDS) words.take(MAX_SAY_WORDS).joinToString(" ") + "." else text.trim()
            return ParseResult.Ok(AgentOutput.Say(thought, clipped))
        }
        val a = action as? JsonObject ?: return ParseResult.Invalid("'action' must be an object with tool and args")
        val tool = (a["tool"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?: (a["name"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?: return ParseResult.Invalid("'action.tool' missing")
        if (tool.isBlank()) return ParseResult.Invalid("'action.tool' is empty")
        val args = when (val ar = a["args"] ?: a["arguments"] ?: a["parameters"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> ar
            else -> return ParseResult.Invalid("'action.args' must be an object")
        }
        return ParseResult.Ok(AgentOutput.Action(thought, ToolCall(tool, args)))
    }

    /** Finds the first balanced {...} block, tolerating code fences and leading prose. */
    fun extractJsonObject(raw: String): String? {
        val s = raw.replace("```json", "```").replace("```", "")
        val start = s.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
        }
        return null
    }
}
