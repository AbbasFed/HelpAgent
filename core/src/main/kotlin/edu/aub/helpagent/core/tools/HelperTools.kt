package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.HelperSessionInfo
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.TaskStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Stretch (M6). Helpers only ever receive a task title; never observations or patient details. */

class CreateHelperSessionTool : Tool {
    override val name = ToolNames.CREATE_HELPER_SESSION
    override val description = "Starts the offline hotspot + helper web page and shows QR codes. n = how many helpers are wanted. Ends the agent turn."
    override val args = listOf(ArgSpec("n", "integer", true, "number of helpers wanted (1-6)"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val n = (args.int("n") ?: ctx.config.policy.defaultHelpersWanted).coerceIn(1, 6)
        val existing = ctx.store.current.helperSession
        if (existing != null) {
            ctx.store.update { it.copy(helperSession = existing.copy(wanted = n)) }
            ctx.helperHub.announceWanted(n)
            return ok("already_running" to true, "wanted" to n, "url" to existing.url)
        }
        val start = ctx.helperHub.start() ?: throw ToolException("helper session unavailable on this device (hotspot not permitted)")
        val now = ctx.clock.now()
        ctx.store.update {
            it.copy(helperSession = HelperSessionInfo(start.ssid, start.passphrase, start.url, now, n))
                .withJournal(now, "helpers", "helper session started, wanted $n")
        }
        ctx.helperHub.announceWanted(n)
        val msg = "I need $n ${if (n == 1) "person" else "people"} to scan this code."
        ctx.speaker.speak(msg)
        return ok("wanted" to n, "ssid" to start.ssid, "url" to start.url, "announced" to msg)
    }
}

class AssignTaskTool : Tool {
    override val name = ToolNames.ASSIGN_TASK
    override val description = "Assigns an existing task to a joined helper (helper sees only the task title)."
    override val args = listOf(
        ArgSpec("helper_id", "string", true, "id of a joined helper"),
        ArgSpec("task_id", "string", true, "id of an existing task"),
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val helperId = args.requireStr("helper_id")
        val taskId = args.requireStr("task_id")
        val s = ctx.store.current
        val helper = s.helpers.firstOrNull { it.id == helperId && it.status != HelperStatus.LEFT }
            ?: throw ToolException("no active helper $helperId")
        val task = s.tasks.firstOrNull { it.id == taskId } ?: throw ToolException("unknown task $taskId")
        if (task.status == TaskStatus.DONE) throw ToolException("task already DONE")
        val now = ctx.clock.now()
        ctx.store.update { st ->
            st.copy(tasks = st.tasks.map { t -> if (t.id == taskId) t.copy(assignee = helperId, status = TaskStatus.PENDING, updatedAt = now, source = "assign") else t })
                .withJournal(now, "helpers", "assigned '${task.title}' to ${helper.name}")
        }
        ctx.helperHub.pushAssignment(helperId, taskId, task.title)
        return ok("helper" to helper.name, "task" to task.title)
    }
}

class RequestMoreHelpersTool : Tool {
    override val name = ToolNames.REQUEST_MORE_HELPERS
    override val description = "Raises the number of helpers wanted and re-announces the QR code."
    override val args = listOf(ArgSpec("n", "integer", true, "additional helpers wanted"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val n = (args.int("n") ?: 1).coerceIn(1, 6)
        val session = ctx.store.current.helperSession ?: throw ToolException("no helper session; use create_helper_session")
        val wanted = (session.wanted + n).coerceAtMost(12)
        ctx.store.update { it.copy(helperSession = session.copy(wanted = wanted)).withJournal(ctx.clock.now(), "helpers", "wanted now $wanted") }
        ctx.helperHub.announceWanted(wanted)
        val msg = "I need $n more ${if (n == 1) "person" else "people"} to scan this code."
        ctx.speaker.speak(msg)
        return buildJsonObject { put("ok", JsonPrimitive(true)); put("wanted", JsonPrimitive(wanted)); put("announced", JsonPrimitive(msg)) }
    }
}
