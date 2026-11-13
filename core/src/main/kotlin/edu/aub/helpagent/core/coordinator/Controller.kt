package edu.aub.helpagent.core.coordinator

import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.tools.ToolResult

/** Result of handling one event, used for the UI, logs and evaluation metrics. */
data class ControllerOutcome(
    val spoken: String? = null,
    val steps: Int = 0,
    val fellBack: Boolean = false,
    val invalidOutputs: Int = 0,
    val toolResults: List<ToolResult> = emptyList(),
    val llmLatencyMs: Long = 0,
) {
    val rejectedCalls: Int get() = toolResults.count { it.validation !is edu.aub.helpagent.core.tools.Validation.Ok }
    val toolErrors: Int get() = toolResults.count { it.validation is edu.aub.helpagent.core.tools.Validation.Ok && !it.ok }

    operator fun plus(o: ControllerOutcome) = ControllerOutcome(
        spoken = o.spoken ?: spoken, steps = steps + o.steps, fellBack = fellBack || o.fellBack,
        invalidOutputs = invalidOutputs + o.invalidOutputs, toolResults = toolResults + o.toolResults,
        llmLatencyMs = llmLatencyMs + o.llmLatencyMs,
    )
}

/** Either the LLM agent loop or the rule-based baseline B. */
interface Controller {
    val id: String
    suspend fun handle(event: Event): ControllerOutcome
}
