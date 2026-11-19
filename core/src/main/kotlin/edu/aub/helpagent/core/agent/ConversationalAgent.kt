package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.tools.PlaceResolver
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.ToolResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Free conversation with a larger on-device model (Gemma 3n class, text + photos). The model talks:
 * it answers in its own words and may suggest basic first-aid steps. It does not act: recording
 * what the user said, finding the place, calling, retrying and timing stay with the deterministic
 * tools and the policy, and every fact about location, calls and arrival time is handed to the
 * model from the incident record so it has nothing to invent.
 */
class ConversationalAgent(
    private val llm: LlmClient,
    private val executor: ToolExecutor,
    private val ctx: ToolContext,
    private val logger: StepLogger = NoopStepLogger,
    private val sequencer: RuleBasedController = RuleBasedController(ctx, executor),
    /** Receives the reply while it is being written, so the UI can show it live ("" = finished). */
    private val onDraft: (String) -> Unit = {},
) : Controller {
    override val id = "agent-chat:${llm.id}"

    override suspend fun handle(event: Event): ControllerOutcome {
        val pending = ctx.store.current.pendingQuestion?.kind
        return when {
            event is Event.UserPhoto -> respond(event, "The bystander sent this photo of the scene.", event.path)
            event is Event.UserSpeech && pending !in setOf(QuestionKind.PLACE_CLARIFY, QuestionKind.CALL_OUTCOME, QuestionKind.HANDOVER_CORRECTION) -> respond(event, event.text, null)
            else -> sequencer.handle(event)
        }
    }

    private suspend fun respond(event: Event, userText: String, imagePath: String?): ControllerOutcome {
        val results = mutableListOf<ToolResult>()
        suspend fun run(tool: String, vararg args: Pair<String, Any>) = executor.run(
            ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString())) } }),
        ).also { results += it }

        // 1. Deterministic bookkeeping first, so nothing depends on the model.
        val journal = ctx.store.current.journal
        val sinceEvent = journal.drop(journal.indexOfLast { it.type == "event" } + 1)
        val alreadyUsed = sinceEvent.any { (it.type == "location" && it.text.startsWith("clarified")) || it.type == "observation" }
        if (imagePath == null && !alreadyUsed) {
            run(ToolNames.RECORD_OBSERVATION, "text" to userText, "source" to "USER", "confirmed" to false)
            val s = ctx.store.current
            val locationOpen = s.location.status !in setOf(LocationStatus.GPS_FIX, LocationStatus.RESOLVED)
            val namesLandmark = PlaceResolver.resolve(userText, ctx.config.landmarks.landmarks).isNotEmpty()
            if (locationOpen && (namesLandmark || s.pendingQuestion?.kind == QuestionKind.LOCATION && looksLikePlace(userText))) {
                run(ToolNames.RESOLVE_PLACE, "query" to userText)
                // Two landmarks share that name: the tool asked which one; wait for the answer.
                if (ctx.store.current.location.status == LocationStatus.AMBIGUOUS) return ControllerOutcome(steps = results.size, toolResults = results)
            }
        }

        // 2. The model writes the reply.
        val state = ctx.store.current
        val prompt = buildPrompt(state, userText, imagePath != null)
        val response = try {
            llm.complete(LlmRequest("", prompt, maxTokens = 160, freeText = true, imagePath = imagePath, onPartial = { onDraft(clean(it)) }))
        } catch (e: Exception) {
            ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(120)}")
            null
        } finally { onDraft("") }
        val reply = response?.text?.let(::clean)?.takeIf { it.length >= 2 }
        logger.log(StepRecord(ctx.clock.now(), state.incidentId, event.describe(), 1, prompt.length, response?.text?.take(500) ?: "", if (reply != null) "ok" else "no usable reply", "say", null, null, response?.latencyMs ?: 0, 0, llm.id))

        // 3. Speak it; if the model failed, answer from the record instead of staying silent.
        val spoken = reply ?: if (imagePath != null) "I couldn't make out the photo. Tell me what you see instead." else StatusAnswers.answer(userText, state, ctx.config, ctx.clock.now())
        if (imagePath != null && reply != null) run(ToolNames.RECORD_OBSERVATION, "text" to "photo, as described by the assistant: $reply", "source" to "SYSTEM", "confirmed" to false)
        ctx.speaker.speak(spoken)
        ctx.store.update { it.copy(lastSpoken = spoken).withJournal(ctx.clock.now(), "say", spoken) }

        val base = ControllerOutcome(spoken, steps = results.size + 1, invalidOutputs = if (reply == null) 1 else 0, toolResults = results, llmLatencyMs = response?.latencyMs ?: 0)
        // 4. The policy carries on with location -> contacts -> call.
        return base + sequencer.progress()
    }

    private fun looksLikePlace(text: String) = text.split(Regex("[^A-Za-z0-9]+")).count { it.isNotBlank() } <= 8

    /** Everything the model may rely on comes from the record; the transcript gives it the thread of the conversation. */
    fun buildPrompt(s: IncidentState, userText: String, withPhoto: Boolean): String = buildString {
        appendLine(SYSTEM)
        appendLine("FACTS (from the phone's record; do not contradict them):")
        appendLine("- Location: " + StatusAnswers.location(s))
        appendLine("- Help: " + (if (s.helpStatus == edu.aub.helpagent.core.model.HelpStatus.CONFIRMED) StatusAnswers.eta(s, ctx.config, ctx.clock.now()) else "not confirmed yet. " + StatusAnswers.progress(s, ctx.config, ctx.clock.now())))
        if (s.contactAttempts.isNotEmpty()) appendLine("- Calls: " + s.contactAttempts.takeLast(3).joinToString(" ") { StatusAnswers.describe(it, ctx.config) })
        val notes = s.observations.filter { it.field == null || it.field == "change" }.takeLast(5).map { it.value ?: it.text }
        if (notes.isNotEmpty()) appendLine("- Reported so far: " + notes.joinToString("; "))
        appendLine("CONVERSATION:")
        // The last few turns, oldest first. The current message is added below, not repeated here.
        val turns = s.journal.filter { it.type == "say" || (it.type == "event" && it.text.startsWith("user said: ")) }.takeLast(7).dropLast(0)
        turns.dropLastWhile { it.type == "event" }.takeLast(6).forEach {
            if (it.type == "say") appendLine("Assistant: " + it.text.take(160)) else appendLine("Bystander: " + it.text.removePrefix("user said: ").trim('"').take(160))
        }
        appendLine("Bystander: " + userText.take(300) + if (withPhoto) " (see the photo)" else "")
        append("Assistant:")
    }

    companion object {
        val SYSTEM = """
            You are a calm emergency assistant talking by voice with a bystander who is helping someone. The phone itself places the calls; you talk.
            Reply in 1 to 3 short spoken sentences. Plain words. No lists, no headings, no symbols.
            Say the most useful next thing to do. You may suggest basic first aid, such as pressing firmly on bleeding, the recovery position for someone breathing but unresponsive, starting chest compressions if they are not breathing, keeping them warm, and not moving someone who may have hurt their neck or back.
            Do not diagnose and do not suggest any medicine. If you are unsure, say so and suggest the safe option.
            For where they are, who was called and when help arrives, use only the FACTS. If a fact is missing, say you do not know yet.
        """.trimIndent()

        /** Makes model text safe to speak: no markup, no role labels, at most a few sentences. */
        fun clean(raw: String): String {
            var t = raw.replace(Regex("[*_#`>]"), "").replace(Regex("\\s+"), " ").trim()
            t = t.removePrefix("Assistant:").trim()
            // The model sometimes keeps going and writes the bystander's next line itself.
            listOf("Bystander:", "User:", "FACTS", "CONVERSATION:").forEach { marker -> t.indexOf(marker).takeIf { it >= 0 }?.let { t = t.substring(0, it).trim() } }
            val sentences = Regex("[^.!?]+[.!?]+").findAll(t).map { it.value.trim() }.toList()
            return if (sentences.size > 4) sentences.take(4).joinToString(" ") else t
        }
    }
}
