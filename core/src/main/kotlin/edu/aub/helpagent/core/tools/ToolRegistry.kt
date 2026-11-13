package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.handover.HandoverReader
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class ToolRegistry(tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }
    val all: List<Tool> get() = byName.values.toList()
    operator fun get(name: String): Tool? = byName[name]
    fun names(): Set<String> = byName.keys

    companion object {
        /** The full v1 + stretch tool set wired to one handover session. */
        fun standard(handover: HandoverSession): ToolRegistry = ToolRegistry(
            listOf(
                GetIncidentStateTool(), GetAllowedActionsTool(), RecordObservationTool(), UpdateTaskTool(),
                GetLocationTool(), RequestLocationTool(), ResolvePlaceTool(),
                FindAssistanceContactsTool(), CallDemoContactTool(), RequestCallOutcomeTool(), ScheduleRetryTool(), CancelRetryTool(),
                ShowCardTool(), StartTimerTool(),
                BuildHandoverTool(handover), SpeakHandoverTool(handover),
                CreateHelperSessionTool(), AssignTaskTool(), RequestMoreHelpersTool(),
            )
        )

        fun standard(ctxConfig: edu.aub.helpagent.core.data.AppConfig, speaker: edu.aub.helpagent.core.ports.Speaker): Pair<ToolRegistry, HandoverSession> {
            val session = HandoverSession(HandoverBuilder(ctxConfig), HandoverReader(speaker))
            return standard(session) to session
        }
    }
}

/** A tool call as proposed by the agent (or by the rule-based baseline). */
data class ToolCall(val tool: String, val args: JsonObject = JsonObject(emptyMap()))

sealed class Validation {
    data object Ok : Validation()
    data class Rejected(val reason: String) : Validation()
}

/**
 * Hard rule (section 2): every proposed tool call passes here first. Checks the allow-list from
 * the policy engine, that the tool exists, that required args are present and typed, and that
 * no unknown args sneak in.
 */
class ActionValidator(private val registry: ToolRegistry) {

    fun validate(call: ToolCall, allowed: Set<String>): Validation {
        val tool = registry[call.tool] ?: return Validation.Rejected("unknown tool '${call.tool}'")
        if (call.tool !in allowed) return Validation.Rejected("tool '${call.tool}' is not allowed in the current state; allowed: ${allowed.joinToString()}")
        for (spec in tool.args) {
            val v = call.args[spec.name]
            if (spec.required && (v == null || (v is JsonPrimitive && v.content.isBlank()))) {
                return Validation.Rejected("missing required arg '${spec.name}' for ${call.tool}")
            }
            if (v != null && v !is JsonPrimitive && spec.type != "object") {
                return Validation.Rejected("arg '${spec.name}' must be a ${spec.type}")
            }
            if (v is JsonPrimitive) {
                when (spec.type) {
                    "integer" -> if (call.args.int(spec.name) == null) return Validation.Rejected("arg '${spec.name}' must be an integer")
                    "boolean" -> if (call.args.bool(spec.name) == null) return Validation.Rejected("arg '${spec.name}' must be a boolean")
                }
                val enum = spec.enum
                if (enum != null && v.content.uppercase() !in enum.map { it.uppercase() }) {
                    return Validation.Rejected("arg '${spec.name}' must be one of ${enum.joinToString()}")
                }
            }
        }
        val known = tool.args.map { it.name }.toSet()
        val unknown = call.args.keys - known
        if (unknown.isNotEmpty()) return Validation.Rejected("unknown args ${unknown.joinToString()} for ${call.tool}")
        return Validation.Ok
    }
}

data class ToolResult(val call: ToolCall, val validation: Validation, val output: JsonObject, val durationMs: Long) {
    val ok: Boolean get() = validation is Validation.Ok && output["error"] == null
}

/** Validates, then executes. Tool exceptions become error observations (never crashes the loop). */
class ToolExecutor(
    private val registry: ToolRegistry,
    private val validator: ActionValidator,
    private val ctx: ToolContext,
) {
    suspend fun run(call: ToolCall): ToolResult {
        val allowed = ctx.policy.allowedActions(ctx.store.current)
        val t0 = System.nanoTime()
        return when (val v = validator.validate(call, allowed)) {
            is Validation.Rejected -> {
                ctx.store.journal("rejected", "${call.tool}: ${v.reason}")
                ToolResult(call, v, buildJsonObject { put("rejected", JsonPrimitive(v.reason)) }, 0)
            }
            Validation.Ok -> {
                val tool = registry[call.tool]!!
                val out = try {
                    tool.execute(call.args, ctx)
                } catch (e: ToolException) {
                    ctx.store.journal("tool_error", "${call.tool}: ${e.message}")
                    err(e.message ?: "tool error")
                } catch (e: Exception) {
                    ctx.store.journal("tool_error", "${call.tool}: ${e.javaClass.simpleName} ${e.message}")
                    err("${e.javaClass.simpleName}: ${e.message}")
                }
                ToolResult(call, Validation.Ok, out, (System.nanoTime() - t0) / 1_000_000)
            }
        }
    }
}
