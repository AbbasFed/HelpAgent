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
        put("active_card", JsonPrimitive(s.activeCardId))
        put("active_call", JsonPrimitive(s.activeCall?.let { "${it.id} to ${it.contactId}" }))
        put("attempts", buildJsonArray {
            s.contactAttempts.takeLast(4).forEach { a ->
                add(JsonPrimitive("${a.id}:${a.contactId}:${a.result.name}"))
            }
        })
        put("retry_scheduled", JsonPrimitive(s.retry != null))
        put("signal", JsonPrimitive(s.signalAvailable))
        put("timers", buildJsonArray {
            s.timers.filter { !it.finished }.forEach { add(JsonPrimitive(it.timerId)) }
        })
        put("tasks", buildJsonArray {
            s.tasks.takeLast(6).forEach { t -> add(JsonPrimitive("${t.id}:${t.title}:${t.status.name}")) }
        })
        put("observations", buildJsonArray {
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
        put("open_tasks", JsonPrimitive(s.tasks.count { it.status != TaskStatus.DONE }))
    }
}
