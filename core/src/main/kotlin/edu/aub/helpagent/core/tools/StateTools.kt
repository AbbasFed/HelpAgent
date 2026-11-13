package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.Observation
import edu.aub.helpagent.core.model.ObservationSource
import edu.aub.helpagent.core.model.Task
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.model.IncidentState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

class GetIncidentStateTool : Tool {
    override val name = ToolNames.GET_INCIDENT_STATE
    override val description = "Returns a compact summary of the incident record."
    override val args = emptyList<ArgSpec>()
    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject =
        CompactState.toJson(ctx.store.current, ctx)
}

class GetAllowedActionsTool : Tool {
    override val name = ToolNames.GET_ALLOWED_ACTIONS
    override val description = "Returns the tools allowed in the current state."
    override val args = emptyList<ArgSpec>()
    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject = buildJsonObject {
        put("allowed", buildJsonArray { ctx.policy.allowedActions(ctx.store.current).forEach { add(JsonPrimitive(it)) } })
    }
}

class RecordObservationTool : Tool {
    override val name = ToolNames.RECORD_OBSERVATION
    override val description = "Stores an observation (free text, optional structured field/value). Never invent facts."
    override val args = listOf(
        ArgSpec("text", "string", true, "what was observed, in the user's words"),
        ArgSpec("field", "string", false, "optional structured field, e.g. 'breathing', 'location', 'people_count'"),
        ArgSpec("value", "string", false, "optional value for the field"),
        ArgSpec("source", "string", true, "USER | GPS | HELPER | SYSTEM", listOf("USER", "GPS", "HELPER", "SYSTEM")),
        ArgSpec("confirmed", "boolean", true, "true only if the user explicitly confirmed it"),
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val text = args.requireStr("text")
        val source = runCatching { ObservationSource.valueOf(args.requireStr("source").uppercase()) }
            .getOrElse { throw ToolException("invalid source") }
        val confirmed = args.bool("confirmed") ?: false
        val obs = Observation(
            id = ctx.ids.next("obs"), text = text, field = args.str("field"), value = args.str("value"),
            source = source, confirmed = confirmed, timestamp = ctx.clock.now(),
        )
        ctx.store.update { it.copy(observations = it.observations + obs).withJournal(obs.timestamp, "observation", text) }
        return ok("observation_id" to obs.id)
    }
}

class UpdateTaskTool : Tool {
    override val name = ToolNames.UPDATE_TASK
    override val description = "Updates a task's status/assignee. DONE is only allowed when the user or a helper confirmed it."
    override val args = listOf(
        ArgSpec("task_id", "string", true, "id of an existing task"),
        ArgSpec("status", "string", true, "SUGGESTED | PENDING | IN_PROGRESS | DONE | BLOCKED | UNKNOWN", TaskStatus.entries.map { it.name }),
        ArgSpec("assignee", "string", false, "'user' or a helper id"),
        ArgSpec("confirmed_by", "string", false, "'user' or helper id; required for DONE"),
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val taskId = args.requireStr("task_id")
        val status = runCatching { TaskStatus.valueOf(args.requireStr("status").uppercase()) }
            .getOrElse { throw ToolException("invalid status") }
        val assignee = args.str("assignee")
        val confirmedBy = args.str("confirmed_by")
        if (status == TaskStatus.DONE && confirmedBy == null) {
            throw ToolException("DONE requires confirmed_by (user or helper id); the agent may not infer completion")
        }
        val state = ctx.store.current
        if (state.tasks.none { it.id == taskId }) throw ToolException("unknown task $taskId")
        ctx.store.update { s -> s.setTask(taskId, status, assignee, ctx.clock.now(), "tool:${confirmedBy ?: "agent"}") }
        return ok("task_id" to taskId, "status" to status)
    }
}

internal fun IncidentState.setTask(taskId: String, status: TaskStatus, assignee: String?, now: Long, source: String): IncidentState {
    val updated = tasks.map { t ->
        if (t.id == taskId) t.copy(status = status, assignee = assignee ?: t.assignee, updatedAt = now, source = source) else t
    }
    val title = tasks.firstOrNull { it.id == taskId }?.title ?: taskId
    return copy(tasks = updated).withJournal(now, "task", "$title -> ${status.name}")
}

internal fun IncidentState.addTask(id: String, title: String, now: Long, source: String, cardId: String? = null, assignee: String? = "user"): IncidentState =
    copy(tasks = tasks + Task(id = id, title = title, assignee = assignee, status = TaskStatus.SUGGESTED, updatedAt = now, source = source, cardId = cardId))
