package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.tools.CompactState
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.ToolResult
import edu.aub.helpagent.core.tools.Validation

/**
 * ReAct loop (section 6). For one event: prompt -> LLM -> parse (+1 repair) -> validate -> execute
 * -> observation -> repeat, at most [maxSteps] times, then a deterministic fallback prompt.
 * Nothing the LLM says reaches the phone without passing the validator/executor.
 */
class AgentLoop(
    private val llm: LlmClient,
    private val prompts: PromptBuilder,
    private val executor: ToolExecutor,
    private val ctx: ToolContext,
    private val logger: StepLogger = NoopStepLogger,
    private val maxSteps: Int = 6,
) : Controller {
    override val id = "agent:${llm.id}"

    override suspend fun handle(event: Event): ControllerOutcome {
        val scratch = mutableListOf<String>()
        val results = mutableListOf<ToolResult>()
        var steps = 0
        var invalid = 0
        var llmMs = 0L
        val eventText = event.describe()
        val incidentId = ctx.store.current.incidentId

        while (steps < maxSteps) {
            steps++
            val state = ctx.store.current
            val allowed = ctx.policy.allowedActions(state)
            val user = prompts.userPrompt(state.goal, CompactState.toJson(state, ctx), allowed, eventText, scratch)
            var response = safeComplete(LlmRequest(prompts.systemPrompt, user)) ?: run {
                return fallback(steps, invalid, results, llmMs, "llm failure")
            }
            llmMs += response.latencyMs
            var parsed = AgentOutputParser.parse(response.text)
            var parseLabel = if (parsed is ParseResult.Ok) "ok" else (parsed as ParseResult.Invalid).reason

            if (parsed is ParseResult.Invalid) {
                // One repair attempt (no grammar constraints available on the phone runtime).
                val repairReq = LlmRequest(prompts.systemPrompt, user + "\n\n" + prompts.repairPrompt(response.text, parsed.reason))
                val repaired = safeComplete(repairReq)
                if (repaired != null) {
                    llmMs += repaired.latencyMs
                    response = repaired
                    parsed = AgentOutputParser.parse(repaired.text)
                    parseLabel = if (parsed is ParseResult.Ok) "repaired" else "repair failed: " + (parsed as ParseResult.Invalid).reason
                }
            }

            when (parsed) {
                is ParseResult.Invalid -> {
                    invalid++
                    logger.log(StepRecord(ctx.clock.now(), incidentId, eventText, steps, response.promptChars, response.text.take(500), parseLabel, "n/a", llmLatencyMs = response.latencyMs, llm = llm.id))
                    ctx.store.journal("agent", "invalid output: ${parsed.reason}")
                    scratch += "your output was invalid (${parsed.reason}); reply with one JSON object"
                    if (invalid >= 2) return fallback(steps, invalid, results, llmMs, "two invalid outputs")
                }
                is ParseResult.Ok -> when (val out = parsed.output) {
                    is AgentOutput.Say -> {
                        ctx.speaker.speak(out.text)
                        ctx.store.update { it.copy(lastSpoken = out.text).withJournal(ctx.clock.now(), "say", out.text) }
                        logger.log(StepRecord(ctx.clock.now(), incidentId, eventText, steps, response.promptChars, response.text.take(500), parseLabel, "say", llmLatencyMs = response.latencyMs, llm = llm.id))
                        return ControllerOutcome(out.text, steps, false, invalid, results, llmMs)
                    }
                    is AgentOutput.Action -> {
                        val r = executor.run(out.call)
                        results += r
                        val validation = when (val v = r.validation) { is Validation.Ok -> "ok"; is Validation.Rejected -> "rejected: ${v.reason}" }
                        logger.log(StepRecord(ctx.clock.now(), incidentId, eventText, steps, response.promptChars, response.text.take(500), parseLabel, validation, out.call.tool, r.ok, response.latencyMs, r.durationMs, llm.id))
                        scratch += "${out.call.tool}(${out.call.args}) -> ${r.output.toString().take(220)}"
                        if (r.ok && out.call.tool in ToolNames.TERMINAL) {
                            return ControllerOutcome(ctx.store.current.pendingQuestion?.text, steps, false, invalid, results, llmMs)
                        }
                    }
                }
            }
        }
        return fallback(steps, invalid, results, llmMs, "max steps")
    }

    private suspend fun safeComplete(req: LlmRequest): LlmResponse? = try {
        llm.complete(req)
    } catch (e: Exception) {
        ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(100)}")
        null
    }

    private fun fallback(steps: Int, invalid: Int, results: List<ToolResult>, llmMs: Long, why: String): ControllerOutcome {
        ctx.speaker.speak(FALLBACK_PROMPT)
        ctx.store.update { it.copy(lastSpoken = FALLBACK_PROMPT).withJournal(ctx.clock.now(), "fallback", "deterministic fallback ($why)") }
        return ControllerOutcome(FALLBACK_PROMPT, steps, true, invalid, results, llmMs)
    }

    companion object {
        const val FALLBACK_PROMPT = "I am not sure what to do next. Press Call help, or tell me what changed."
    }
}
