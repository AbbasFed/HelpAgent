package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A deterministic stand-in for the on-device model, used by the scenario suite when no
 * llama.cpp server is available. It reads the same prompt the real model gets (STATE, ALLOWED_TOOLS,
 * EVENT, STEPS_THIS_TURN) and answers the way a competent small model should. Scenario files can
 * override individual replies (e.g. to inject a malformed or forbidden action).
 */
class HeuristicLlmClient(private val overrides: ArrayDeque<String> = ArrayDeque()) : LlmClient {
    override val id = "heuristic"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        overrides.removeFirstOrNull()?.let { return LlmResponse(it, 0, request.user.length) }
        return LlmResponse(decide(request.user), 0, request.user.length)
    }

    private fun act(tool: String, vararg args: Pair<String, String>) =
        """{"thought":"heuristic","action":{"tool":"$tool","args":{${args.joinToString(",") { (k, v) -> "\"$k\":\"${v.replace("\"", "'")}\"" }}}}}"""
    private fun say(t: String) = """{"thought":"heuristic","say":"${t.replace("\"", "'")}"}"""

    private fun decide(user: String): String {
        val stateLine = user.lineSequence().firstOrNull { it.startsWith("STATE: ") }?.removePrefix("STATE: ") ?: "{}"
        val state = runCatching { json.parseToJsonElement(stateLine).jsonObject }.getOrNull()
        val allowed = user.lineSequence().filter { it.startsWith("- ") }.map { it.removePrefix("- ").substringBefore("(").substringBefore(" ").trim() }.toSet()
        val event = user.lineSequence().firstOrNull { it.startsWith("EVENT: ") }?.removePrefix("EVENT: ") ?: ""
        val steps = user.lineSequence().dropWhile { !it.startsWith("STEPS_THIS_TURN") }.drop(1).filter { it.startsWith("- ") }.toList()
        // Only successful steps count; rejected/errored calls are retried differently, not repeated.
        fun did(tool: String) = steps.any { it.startsWith("- $tool(") && !it.contains("\"rejected\"") && !it.contains("\"error\"") }
        fun stepOut(tool: String) = steps.lastOrNull { it.startsWith("- $tool(") && !it.contains("\"rejected\"") && !it.contains("\"error\"") }?.substringAfter("-> ") ?: ""

        val locStatus = state?.get("location")?.jsonObject?.get("status")?.jsonPrimitive?.content ?: "UNKNOWN"
        val help = state?.get("help_status")?.jsonPrimitive?.content ?: "NOT_STARTED"
        val pending = state?.get("pending_question")?.jsonPrimitive?.content
        val activeCall = state?.get("active_call")?.let { if (it is JsonPrimitive && it.content != "null") it.content else null }
        val activeCard = state?.get("active_card")?.let { if (it is JsonPrimitive && it.content != "null") it.content else null }
        val attempts = (state?.get("attempts") as? JsonArray)?.size ?: 0
        val helpers = (state?.get("helpers") as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        val tasks = (state?.get("tasks") as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        val userSaid = Regex("user said: \"(.*)\"").find(event)?.groupValues?.get(1)

        // Terminal tools already executed this turn -> the loop ends by itself; be safe and say.
        if (did(ToolNames.REQUEST_CALL_OUTCOME) || did(ToolNames.REQUEST_LOCATION)) return say("Waiting for you.")

        // A call is active: ask for the outcome.
        if (activeCall != null && ToolNames.REQUEST_CALL_OUTCOME in allowed) {
            val id = activeCall.substringBefore(" to ")
            return act(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to id)
        }

        // Helper events
        if (event.startsWith("helper joined")) {
            val helperId = Regex("\\((h-[^)]+|[^)]+)\\)").find(event)?.groupValues?.get(1)
            val openTask = tasks.firstOrNull { !it.endsWith(":DONE") && !it.contains(":IN_PROGRESS") }?.substringBefore(":")
            if (helperId != null && openTask != null && ToolNames.ASSIGN_TASK in allowed && !did(ToolNames.ASSIGN_TASK)) {
                return act(ToolNames.ASSIGN_TASK, "helper_id" to helperId, "task_id" to openTask)
            }
            return say("Thanks for joining.")
        }
        if (event.startsWith("helper left")) {
            val active = helpers.firstOrNull { it.endsWith(":ACTIVE") }?.substringBefore(":")
            val openTask = tasks.firstOrNull { it.contains(":PENDING") }?.substringBefore(":")
            if (active != null && openTask != null && ToolNames.ASSIGN_TASK in allowed && !did(ToolNames.ASSIGN_TASK)) return act(ToolNames.ASSIGN_TASK, "helper_id" to active, "task_id" to openTask)
            if (ToolNames.REQUEST_MORE_HELPERS in allowed && !did(ToolNames.REQUEST_MORE_HELPERS)) return act(ToolNames.REQUEST_MORE_HELPERS, "n" to "1")
            return say("A helper left; I will reassign when someone joins.")
        }

        // User speech while a location question is open -> resolve the place.
        if (userSaid != null && (pending?.startsWith("LOCATION") == true) && !did(ToolNames.RESOLVE_PLACE) && ToolNames.RESOLVE_PLACE in allowed) {
            return act(ToolNames.RESOLVE_PLACE, "query" to userSaid)
        }
        if (did(ToolNames.RESOLVE_PLACE)) {
            val out = stepOut(ToolNames.RESOLVE_PLACE)
            if (out.contains("AMBIGUOUS")) return say("Which one do you mean?")
            if (out.contains("NO_MATCH") && !did(ToolNames.FIND_ASSISTANCE_CONTACTS) && help == "NOT_STARTED") {
                return if (ToolNames.FIND_ASSISTANCE_CONTACTS in allowed) act(ToolNames.FIND_ASSISTANCE_CONTACTS, "need" to "ambulance") else say("I could not match that place.")
            }
        }

        // Free-text from the user that is not a location answer: record it once.
        val lastObs = (state?.get("observations") as? JsonArray)?.lastOrNull()?.jsonPrimitive?.content ?: ""
        val justClarified = lastObs.contains("location=")
        if (userSaid != null && pending == null && !did(ToolNames.RECORD_OBSERVATION) && !justClarified && ToolNames.RECORD_OBSERVATION in allowed) {
            val lower = userSaid!!.lowercase()
            val field = when {
                "breath" in lower -> "breathing"; "respond" in lower || "conscious" in lower || "awake" in lower -> "responsive"
                "bleed" in lower -> "bleeding"; else -> null
            }
            return if (field != null) act(ToolNames.RECORD_OBSERVATION, "text" to userSaid, "field" to field, "value" to lower.take(40), "source" to "USER", "confirmed" to "false")
            else act(ToolNames.RECORD_OBSERVATION, "text" to userSaid, "source" to "USER", "confirmed" to "false")
        }

        // Help confirmed: show the waiting card once, then wait.
        if (help == "CONFIRMED") {
            if (activeCard != "waiting_for_help" && ToolNames.SHOW_CARD in allowed && !did(ToolNames.SHOW_CARD)) return act(ToolNames.SHOW_CARD, "card_id" to "waiting_for_help")
            if (userSaid != null && !did(ToolNames.RECORD_OBSERVATION) && ToolNames.RECORD_OBSERVATION in allowed) return act(ToolNames.RECORD_OBSERVATION, "text" to userSaid, "source" to "USER", "confirmed" to "false")
            return say("Help is on the way. Stay with the person.")
        }

        // Main path towards help.
        if (locStatus == "UNKNOWN" && !did(ToolNames.GET_LOCATION) && ToolNames.GET_LOCATION in allowed) return act(ToolNames.GET_LOCATION)
        if (locStatus == "UNKNOWN" && did(ToolNames.GET_LOCATION) && stepOut(ToolNames.GET_LOCATION).contains("no fix") && ToolNames.REQUEST_LOCATION in allowed) {
            return act(ToolNames.REQUEST_LOCATION, "prompt" to "Where are you? Name a nearby landmark or street.")
        }
        if (attempts == 0 && help in setOf("NOT_STARTED", "ATTEMPTING") && ToolNames.CALL_DEMO_CONTACT in allowed) {
            if (!did(ToolNames.FIND_ASSISTANCE_CONTACTS)) return act(ToolNames.FIND_ASSISTANCE_CONTACTS, "need" to "ambulance")
            val first = Regex("\"contact_id\":\"([^\"]+)\"").find(stepOut(ToolNames.FIND_ASSISTANCE_CONTACTS))?.groupValues?.get(1)
            if (first != null && !did(ToolNames.CALL_DEMO_CONTACT)) return act(ToolNames.CALL_DEMO_CONTACT, "contact_id" to first)
        }
        if (did(ToolNames.CALL_DEMO_CONTACT)) {
            val id = Regex("\"attempt_id\":\"([^\"]+)\"").find(stepOut(ToolNames.CALL_DEMO_CONTACT))?.groupValues?.get(1)
            if (id != null && ToolNames.REQUEST_CALL_OUTCOME in allowed) return act(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to id)
        }
        if (event.contains("NO_ANSWER") || event.contains("UNSURE") || event.contains("REACHED")) return say("I will retry automatically. Stay with the person.")
        if (event.contains("timer finished")) return say("Time check: tell me if anything changed.")
        if (event.startsWith("app restarted")) return say("I am back. Continuing where we left off.")
        if (event.contains("pressed DONE")) return say("Thank you. Keep going.")
        if (event.contains("pressed NOT_DONE")) return say("Okay, the task stays open.")
        return say("Okay. Tell me if anything changes.")
    }
}
