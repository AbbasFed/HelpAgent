package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.HelpStatus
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

        // 2. Life-threatening signs get a fixed line at once; what to do then must not depend on a model.
        ctx.config.cards.redFlagFor(userText)?.takeIf { imagePath == null }?.let { flag ->
            ctx.speaker.speak(flag.say)
            ctx.store.update { it.copy(lastSpoken = flag.say).withJournal(ctx.clock.now(), "say", flag.say) }
            logger.log(StepRecord(ctx.clock.now(), ctx.store.current.incidentId, event.describe(), 1, 0, "", "ok", "red flag: ${flag.id}", null, null, 0, 0, "fixed"))
            return ControllerOutcome(flag.say, steps = results.size + 1, toolResults = results) + sequencer.progress()
        }

        // 3. Otherwise the model writes the reply. Each finished sentence is checked and spoken straight away,
        //    so the user hears the first words while the rest is still being written.
        val state = ctx.store.current
        val turn = turnText(state, userText, imagePath != null)
        val said = mutableListOf<String>()
        var consumed = 0
        var dropped = false
        fun speakReady(text: String, final: Boolean) {
            val cut = ConversationalAgent.endOfReply(text)
            val usable = if (cut >= 0) text.substring(0, cut) else text
            while (true) {
                val end = Regex("[.!?](\\s|$)").find(usable, consumed)?.range?.first ?: break
                val sentence = clean(usable.substring(consumed, end + 1)); consumed = end + 1
                if (sentence.length < 2 || said.size >= MAX_SENTENCES) continue
                if (!grounded(sentence, state)) { dropped = true; continue }
                said += sentence
                ctx.speaker.speak(sentence)
            }
            if (final && consumed < usable.length && said.size < MAX_SENTENCES) {
                val rest = clean(usable.substring(consumed)); consumed = usable.length
                if (rest.length >= 2 && grounded(rest, state)) { said += rest; ctx.speaker.speak(rest) }
            }
            onDraft(said.joinToString(" "))
        }
        val response = try {
            llm.complete(LlmRequest(SYSTEM, turn, maxTokens = 160, freeText = true, imagePath = imagePath, conversationId = state.incidentId, onPartial = { speakReady(it, false) }))
        } catch (e: Exception) {
            ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(120)}")
            null
        }
        response?.let { speakReady(it.text, true) }
        onDraft("")
        logger.log(StepRecord(ctx.clock.now(), state.incidentId, event.describe(), 1, turn.length, response?.text?.take(500) ?: "", if (said.isNotEmpty()) "ok" else "no usable reply", if (dropped) "say (ungrounded sentence removed)" else "say", null, null, response?.latencyMs ?: 0, 0, llm.id))

        // 4. A sentence that contradicted the record was dropped: say the true status instead. If the
        //    model gave nothing usable, answer from the record rather than staying silent.
        val extra = when {
            said.isEmpty() && imagePath != null -> "I couldn't make out the photo. Tell me what you see instead."
            said.isEmpty() -> StatusAnswers.answer(userText, state, ctx.config, ctx.clock.now())
            dropped -> StatusAnswers.overall(state, ctx.config, ctx.clock.now())
            else -> null
        }
        extra?.let { ctx.speaker.speak(it) }
        val modelReply = said.joinToString(" ")
        val spoken = (said + listOfNotNull(extra)).joinToString(" ")
        if (imagePath != null && said.isNotEmpty()) run(ToolNames.RECORD_OBSERVATION, "text" to "photo, as described by the assistant: $modelReply", "source" to "SYSTEM", "confirmed" to false)
        ctx.store.update { it.copy(lastSpoken = spoken).withJournal(ctx.clock.now(), "say", spoken) }

        val base = ControllerOutcome(spoken, steps = results.size + 1, invalidOutputs = if (said.isEmpty()) 1 else 0, toolResults = results, llmLatencyMs = response?.latencyMs ?: 0)
        // 5. The policy carries on with location -> contacts -> call.
        return base + sequencer.progress()
    }

    private fun looksLikePlace(text: String) = text.split(Regex("[^A-Za-z0-9]+")).count { it.isNotBlank() } <= 8

    /**
     * One turn: the current facts from the record, then what the user said. The conversation so
     * far lives in the model's running session, so it is not repeated here.
     */
    fun turnText(s: IncidentState, userText: String, withPhoto: Boolean): String = buildString {
        val now = ctx.clock.now()
        // One compact line of record, then the message, then the instruction again: without the
        // reminder a small model starts analysing the record instead of answering the person.
        append("(Phone record now. Location: " + StatusAnswers.location(s))
        append(" Help: " + (if (s.helpStatus == HelpStatus.CONFIRMED) "CONFIRMED. " + StatusAnswers.eta(s, ctx.config, now)
            else "NOT confirmed, nobody is coming yet. " + StatusAnswers.progress(s, ctx.config, now)))
        if (s.contactAttempts.isNotEmpty()) append(" Calls: " + s.contactAttempts.takeLast(2).joinToString(" ") { StatusAnswers.describe(it, ctx.config) })
        appendLine(")")
        appendLine("The bystander says: \"" + userText.take(300) + "\"" + if (withPhoto) " and sends the photo." else "")
        append(if (withPhoto) "Tell them in one to three short spoken sentences what you see that matters and what to do next."
        else "Answer them directly in one to three short spoken sentences. Be serious and practical: say what to do now. Do not joke, do not guess when help arrives.")
    }

    /**
     * False reassurance is the dangerous mistake here: a sentence may not say help is coming, or
     * give an arrival time, unless the record says so.
     */
    private fun grounded(sentence: String, s: IncidentState): Boolean {
        val t = sentence.lowercase()
        val minutes = Regex("(\\d+)\\s*(minutes|minute|min)").find(t)?.groupValues?.get(1)?.toIntOrNull()
        if (s.helpStatus != HelpStatus.CONFIRMED) {
            if (HELP_COMING.containsMatchIn(t)) return false
            if (minutes != null && ("arriv" in t || "help" in t || "ambulance" in t || "they" in t)) return false
        } else if (minutes != null && s.etaMin != null && minutes > s.etaMin) return false
        return true
    }

    companion object {
        val SYSTEM = """
            You are a calm emergency assistant talking by voice with a bystander who is helping someone. The phone itself places the calls; you talk.
            Reply in 1 to 3 short spoken sentences. Plain words. No lists, no headings, no symbols.
            Say the most useful next thing to do. You may suggest basic first aid, such as pressing firmly on bleeding, the recovery position for someone breathing but unresponsive, starting chest compressions if they are not breathing, keeping them warm, and not moving someone who may have hurt their neck or back.
            Do not diagnose and do not suggest any medicine. If you are unsure, say so and suggest the safe option. Never tell them to move the person's head or neck after a fall.
            Be serious and kind. No jokes, no small talk, no "don't worry".
            Each message starts with a line from the phone's record in brackets. For where they are, who was called and when help arrives, use only that record. Do not repeat or summarise the record; just talk to the person.
            Never say that help is coming, was called, or will arrive unless the record says help is CONFIRMED. If it is not confirmed, say so honestly when asked.
        """.trimIndent()

        const val MAX_SENTENCES = 4
        private val HELP_COMING = Regex(
            "(help|ambulance|paramedic|medic|responder|emergency|they|someone|it)[a-z' ]{0,40}(on (the|its|their) way|arriv|coming|be (here|there)|been (called|sent|dispatched|notified)|is confirmed|soon|shortly)" +
                "|i(.ve| have) (called|contacted|reached)|i called|matter of (minutes|time)|won.t be long|any (minute|moment|second) now|few (more )?minutes",
        )

        /** Where the model's own reply ends if it starts writing the next turn itself (-1 = it has not). */
        fun endOfReply(text: String): Int = END_MARKERS.map { text.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: -1
        val END_MARKERS = listOf("The bystander says", "Bystander:", "User:", "(Phone record", "Phone record now")

        /** Makes model text safe to speak: no markup, no role labels, at most a few sentences. */
        fun clean(raw: String): String {
            var t = raw.replace(Regex("[*_#`>]"), "").replace(Regex("\\s+"), " ").trim()
            t = t.removePrefix("Assistant:").trim()
            // The model sometimes keeps going and writes the bystander's next line itself.
            END_MARKERS.forEach { marker -> t.indexOf(marker).takeIf { it >= 0 }?.let { t = t.substring(0, it).trim() } }
            val sentences = Regex("[^.!?]+[.!?]+").findAll(t).map { it.value.trim() }.toList()
            return if (sentences.size > 4) sentences.take(4).joinToString(" ") else t
        }
    }
}
