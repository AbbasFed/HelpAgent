package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.tools.ToolRegistry
import kotlinx.serialization.json.JsonObject

/**
 * Builds the two prompt parts. System prompt = fixed rules (section 6). User prompt = goal,
 * compact state, allowed actions with their arg specs, latest event, and this turn's scratchpad
 * (previous steps for the same event). Kept short for a 1B model.
 */
class PromptBuilder(private val config: AppConfig, private val registry: ToolRegistry) {

    val systemPrompt: String = buildString {
        appendLine("You are an offline emergency-coordination assistant on a phone. You coordinate; you are not a medic.")
        appendLine("Rules:")
        appendLine("1. Reply with ONE JSON object only. Either {\"thought\":\"...\",\"action\":{\"tool\":\"name\",\"args\":{...}}} or {\"thought\":\"...\",\"say\":\"short spoken sentence\"}.")
        appendLine("2. Use only tools listed under ALLOWED_TOOLS, with exactly their args. Never invent tools or args.")
        appendLine("3. Never give medical instructions yourself. For guidance use show_card with a known card id only.")
        appendLine("4. Never assume outcomes. A call result comes only from request_call_outcome. A task is DONE only when the user says so.")
        appendLine("5. Unknown stays unknown: never invent a location, an ETA or a fact.")
        appendLine("6. If the user's input is ambiguous, ask ONE short clarification (say or request_location). Do not re-ask facts marked [confirmed].")
        appendLine("7. 'say' must be under 20 words, plain language.")
        appendLine("8. Typical order: show_card -> get_location -> (request_location / resolve_place if needed) -> find_assistance_contacts -> call_demo_contact -> request_call_outcome.")
        appendLine("9. If a tool result says 'waiting_for: user', stop (reply with a short say) and wait.")
        append("Card ids: ").append(config.cards.cards.joinToString { it.id }).append(". ")
        append("Timer ids: ").append(config.cards.timers.joinToString { it.id }).append(".")
    }

    fun userPrompt(
        goal: String,
        compactState: JsonObject,
        allowed: Set<String>,
        latestEvent: String,
        scratchpad: List<String>,
    ): String = buildString {
        appendLine("GOAL: $goal")
        appendLine("STATE: $compactState")
        appendLine("ALLOWED_TOOLS:")
        for (name in allowed) {
            val t = registry[name] ?: continue
            append("- ").append(name)
            if (t.args.isNotEmpty()) {
                append("(").append(t.args.joinToString(", ") { a -> a.name + (if (a.required) "" else "?") + ":" + a.type }).append(")")
            }
            append(" - ").appendLine(t.description.take(110))
        }
        appendLine("EVENT: $latestEvent")
        if (scratchpad.isNotEmpty()) {
            appendLine("STEPS_THIS_TURN:")
            scratchpad.takeLast(6).forEach { appendLine("- $it") }
        }
        append("Reply with one JSON object.")
    }

    fun repairPrompt(raw: String, reason: String): String =
        "Your previous reply was not valid ($reason). Previous reply: ${raw.take(300)}\n" +
            "Return ONLY one JSON object of the form {\"thought\":\"...\",\"action\":{\"tool\":\"...\",\"args\":{}}} or {\"thought\":\"...\",\"say\":\"...\"}."
}
