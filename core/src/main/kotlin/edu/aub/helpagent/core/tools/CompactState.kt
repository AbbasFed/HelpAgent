package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.TaskStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * The compact incident view handed to the LLM. Small on purpose: a 1B model gets confused by
 * long state dumps, and the full record is always available through the store.
 */
object CompactState {

    fun toJson(s: IncidentState, ctx: ToolContext): JsonObject = buildJsonObject {
        put("phase", JsonPrimitive(s.phase.name))
        put("help_status", JsonPrimitive(s.helpStatus.name))
        s.etaMin?.let { put("eta_min", JsonPrimitive(it)) }
        put("location", buildJsonObject {
            put("status", JsonPrimitive(s.location.status.name))
            s.location.label?.let { put("label", JsonPrimitive(it)) }
            if (s.location.candidates.isNotEmpty()) {
                put("candidates", buildJsonArray {
                    s.location.candidates.forEach { id ->
                        add(JsonPrimitive(ctx.config.landmarks.landmarks.firstOrNull { l -> l.id == id }?.let { l -> "${l.id}: ${l.name} (${l.area})" } ?: id))
                    }
                })
            }
        })
        // Empty / default fields are left out: every token costs time on the phone.
        s.activeCardId?.let { put("active_card", JsonPrimitive(it)) }
        s.activeCall?.let { put("active_call", JsonPrimitive("${it.id} to ${it.contactId}")) }
        if (s.contactAttempts.isNotEmpty()) put("attempts", buildJsonArray {
            s.contactAttempts.takeLast(4).forEach { a ->
                add(JsonPrimitive("${a.id}:${a.contactId}:${a.result.name}"))
            }
        })
        if (s.retry != null) put("retry_scheduled", JsonPrimitive(true))
        if (!s.signalAvailable) put("signal", JsonPrimitive(false))
        if (s.timers.any { !it.finished }) put("timers", buildJsonArray {
            s.timers.filter { !it.finished }.forEach { add(JsonPrimitive(it.timerId)) }
        })
        if (s.tasks.isNotEmpty()) put("tasks", buildJsonArray {
            s.tasks.takeLast(4).forEach { t -> add(JsonPrimitive("${t.id}:${t.title}:${t.status.name}")) }
        })
        if (s.observations.isNotEmpty()) put("observations", buildJsonArray {
            s.observations.takeLast(6).forEach { o ->
                add(JsonPrimitive((if (o.confirmed) "[confirmed] " else "[reported] ") + (o.field?.let { f -> "$f=${o.value ?: o.text}" } ?: o.text)))
            }
        })
        s.pendingQuestion?.let { put("pending_question", JsonPrimitive(it.kind.name + ": " + it.text)) }
        if (s.helperSession != null) {
            put("helpers", buildJsonArray {
                s.helpers.forEach { h -> add(JsonPrimitive("${h.id}:${h.name}:${h.status.name}")) }
            })
            put("helpers_wanted", JsonPrimitive(s.helperSession.wanted))
        }
    }
}
