package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.tools.ArgSpec
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.ToolRegistry
import kotlinx.serialization.json.JsonObject

/**
 * Builds the two prompt parts. System prompt = fixed rules (section 6). User prompt = goal,
 * compact state, allowed actions with their arg specs, latest event, and this turn's scratchpad
 * (previous steps for the same event). Kept short for a 1B model.
 */
class PromptBuilder(private val config: AppConfig, private val registry: ToolRegistry) {

    /**
     * Deliberately tiny: on a phone CPU the model reads only ~40 tokens per second, so every
     * line here costs time on every step. One flat JSON shape, because a 1B model asked for
     * "thought, then action" tends to stop after the thought.
     */
    val systemPrompt: String = buildString {
        appendLine("You coordinate help for an emergency on a phone. You are not a medic.")
        appendLine("Reply by copying exactly ONE line from ALLOWED_TOOLS and replacing each <...> with a real value. Nothing else, no new tool names, no extra args.")
        appendLine("Rules: Never give medical instructions; use show_card instead. " +
            "Never invent a location, an ETA or a call result. Do not re-ask facts marked [confirmed].")
        appendLine("What to do next: location UNKNOWN -> get_location, and if still unknown request_location. " +
            "User names a place -> resolve_place. Location known and no help yet -> find_assistance_contacts, then call_demo_contact, then request_call_outcome. " +
            "User reports a fact -> record_observation. A tool says waiting_for user, or nothing is left to do -> say.")
        append("Cards: ").append(config.cards.cards.joinToString(", ") { it.id }).append(".")
    }

    /** Tools the model never needs to pick itself: state is already in the prompt, and buttons/policy drive the rest. */
    private val notAdvertised = setOf(
        ToolNames.GET_INCIDENT_STATE, ToolNames.GET_ALLOWED_ACTIONS, ToolNames.BUILD_HANDOVER, ToolNames.SPEAK_HANDOVER,
        ToolNames.UPDATE_TASK, ToolNames.SCHEDULE_RETRY, ToolNames.CANCEL_RETRY, ToolNames.START_TIMER,
    )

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
        // Each tool is shown as the exact JSON line to copy: a 1B model copies a template
        // reliably, but invents tool names when it only sees signatures.
        for (name in allowed) {
            if (name in notAdvertised) continue
            val t = registry[name] ?: continue
            append("{\"tool\":\"").append(name).append("\",\"args\":{")
            append(t.args.filter { it.required }.joinToString(",") { a -> "\"${a.name}\":" + placeholder(a) })
            append("}}  // ").appendLine(t.description.substringBefore(". ").take(55))
        }
        appendLine("{\"say\":\"<short sentence for the user>\"}")
        appendLine("EVENT: $latestEvent")
        if (scratchpad.isNotEmpty()) {
            appendLine("STEPS_THIS_TURN:")
            scratchpad.takeLast(6).forEach { appendLine("- $it") }
        }
        append("Copy one ALLOWED_TOOLS line, filled in:")
    }

    private fun placeholder(a: ArgSpec): String = when {
        a.enum != null -> "\"${a.enum.first()}\""
        a.type == "boolean" -> "false"
        a.type == "integer" -> "1"
        else -> "\"<${a.name}>\""
    }

    fun repairPrompt(raw: String, reason: String): String =
        "Your previous reply was not valid ($reason). Previous reply: ${raw.take(300)}\n" +
            "Return ONLY one JSON object of the form {\"tool\":\"...\",\"args\":{}} or {\"say\":\"...\"}."
}
