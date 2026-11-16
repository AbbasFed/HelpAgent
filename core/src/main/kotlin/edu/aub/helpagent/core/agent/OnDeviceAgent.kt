package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.Validation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The agent as it runs on the phone. A 1B model on a phone cannot plan over the full tool list
 * (measured: wrong or invented tools above ~250 prompt tokens, 12 s per step on CPU), so the work
 * is split by what each part is good at:
 *  - the LLM interprets free speech: one small prompt -> one tool call (resolve_place /
 *    record_observation) or a short reply, checked by the same validator as everything else;
 *  - the policy sequences the fixed steps (location -> contacts -> call -> outcome), where there
 *    is exactly one legal next action anyway.
 * The full ReAct loop ([AgentLoop]) stays available for larger models (desktop evaluation).
 */
class OnDeviceAgent(
    private val llm: LlmClient,
    private val prompts: PromptBuilder,
    private val executor: ToolExecutor,
    private val ctx: ToolContext,
    private val logger: StepLogger = NoopStepLogger,
    private val sequencer: RuleBasedController = RuleBasedController(ctx, executor),
) : Controller {
    override val id = "agent-ondevice:${llm.id}"

    override suspend fun handle(event: Event): ControllerOutcome {
        val pending = ctx.store.current.pendingQuestion?.kind
        // Answers with a fixed meaning were already applied by the coordinator; only free speech needs the model.
        val freeSpeech = event is Event.UserSpeech && pending !in setOf(QuestionKind.PLACE_CLARIFY, QuestionKind.CALL_OUTCOME, QuestionKind.HANDOVER_CORRECTION)
        if (!freeSpeech) return sequencer.handle(event)
        val text = (event as Event.UserSpeech).text
        // "the AUB one": the coordinator already used this sentence to pick between two landmarks.
        val journal = ctx.store.current.journal
        val sinceEvent = journal.drop(journal.indexOfLast { it.type == "event" } + 1)
        if (sinceEvent.any { it.type == "location" && it.text.startsWith("clarified") }) return sequencer.progress()

        val before = ctx.store.current
        val allowed = ctx.policy.allowedActions(before)
        val offerPlace = ToolNames.RESOLVE_PLACE in allowed && before.location.status !in setOf(LocationStatus.GPS_FIX, LocationStatus.RESOLVED)
        val offered = buildSet { add(ToolNames.RECORD_OBSERVATION); if (offerPlace) add(ToolNames.RESOLVE_PLACE) }
        val prompt = prompts.interpretPrompt(text, offerPlace)

        val response = try { llm.complete(LlmRequest("", prompt, maxTokens = 80)) } catch (e: Exception) {
            ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(100)}")
            null
        }
        val parsed = response?.let { AgentOutputParser.parse(it.text) }
        val output = (parsed as? ParseResult.Ok)?.output
        // A reply that just repeats the user's sentence is the model failing to pick "record this fact".
        val echoed = output is AgentOutput.Say && norm(output.text).let { it.isNotEmpty() && (it in norm(text) || norm(text) in it) }
        val call = if (echoed) ToolCall(ToolNames.RECORD_OBSERVATION, observationArgs(text))
        else (output as? AgentOutput.Action)?.call?.let { withDefaults(it, text) }
        val problem = when {
            response == null -> "llm failure"
            parsed is ParseResult.Invalid -> parsed.reason
            call != null && call.tool !in offered -> "tool '${call.tool}' was not offered"
            // Never invent a location: the place must be made of words the user actually said.
            call != null && call.tool == ToolNames.RESOLVE_PLACE && !grounded(call, text) -> "place is not in what the user said"
            else -> null
        }
        fun log(validation: String, tool: String? = null, ok: Boolean? = null) = logger.log(
            StepRecord(ctx.clock.now(), before.incidentId, event.describe(), 1, prompt.length, response?.text?.take(500) ?: "", if (problem == null) "ok" else problem,
                validation, tool, ok, response?.latencyMs ?: 0, 0, llm.id),
        )

        var outcome = ControllerOutcome(llmLatencyMs = response?.latencyMs ?: 0)
        when {
            // The model's answer cannot be used: keep the user's words as an unconfirmed observation and carry on.
            problem != null -> {
                log("n/a")
                ctx.store.journal("agent", "model output not usable ($problem); stored the sentence as an observation")
                val r = executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, observationArgs(text)))
                say("Noted.")
                outcome += ControllerOutcome("Noted.", steps = 1, invalidOutputs = 1, toolResults = listOf(r))
            }
            output is AgentOutput.Say && !echoed -> {
                log("say")
                // A small model tends to repeat the example reply; give a useful fixed answer instead.
                val reply = if (output.text.trim().equals(PromptBuilder.EXAMPLE_REPLY, ignoreCase = true) && !text.contains("how long", ignoreCase = true)) {
                    val card = ctx.config.cards.card(before.activeCardId ?: "")?.title
                    "I can only coordinate." + (card?.let { " Follow the step on the screen: $it." } ?: "") + " Press Call help if you need it."
                } else output.text
                say(reply)
                return outcome + ControllerOutcome(reply, steps = 1)
            }
            call != null -> {
                val r = executor.run(call)
                log(if (r.validation is Validation.Ok) "ok" else "rejected", call.tool, r.ok)
                outcome += ControllerOutcome(steps = 1, toolResults = listOf(r))
                val after = ctx.store.current
                when {
                    call.tool == ToolNames.RECORD_OBSERVATION -> {
                        // The app had asked where the user is: also look the sentence up in the offline landmark list.
                        // Only when a landmark really matches, so a fact is never turned into a "reported place".
                        val landmarkInSentence = edu.aub.helpagent.core.tools.PlaceResolver.resolve(text, ctx.config.landmarks.landmarks).isNotEmpty()
                        if (pending == QuestionKind.LOCATION && offerPlace && landmarkInSentence) {
                            val lookup = executor.run(ToolCall(ToolNames.RESOLVE_PLACE, buildJsonObject { put("query", JsonPrimitive(text)) }))
                            outcome += ControllerOutcome(steps = 1, toolResults = listOf(lookup))
                            val loc = ctx.store.current.location
                            if (loc.status == LocationStatus.AMBIGUOUS) return outcome
                            say(if (loc.status == LocationStatus.RESOLVED) "Noted. You are at ${loc.label}." else "Noted.")
                        } else say("Noted.")
                    }
                    after.location.status == LocationStatus.AMBIGUOUS -> return outcome // the tool asked which one
                    after.location.status == LocationStatus.RESOLVED -> say("Got it, ${after.location.label}.")
                    else -> say("I could not match that place. I will continue anyway.")
                }
            }
        }
        return outcome + sequencer.progress()
    }

    /**
     * For an observation the model only decides "this is a fact to record"; the stored text is
     * always the user's own sentence (the model paraphrased "a lot of blood" into something else).
     */
    private fun withDefaults(call: ToolCall, userText: String): ToolCall =
        if (call.tool != ToolNames.RECORD_OBSERVATION) call
        else ToolCall(call.tool, JsonObject(call.args + observationArgs(userText)))

    private fun grounded(call: ToolCall, userText: String): Boolean {
        val said = userText.lowercase().split(Regex("[^a-z0-9]+")).toSet()
        val words = ((call.args["query"] as? JsonPrimitive)?.content ?: "").lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it != "the" }
        return words.isNotEmpty() && words.all { it in said }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun observationArgs(text: String) = buildJsonObject {
        put("text", JsonPrimitive(text)); put("source", JsonPrimitive("USER")); put("confirmed", JsonPrimitive(false))
    }

    private fun say(text: String) {
        ctx.speaker.speak(text)
        ctx.store.update { it.copy(lastSpoken = text).withJournal(ctx.clock.now(), "say", text) }
    }
}
