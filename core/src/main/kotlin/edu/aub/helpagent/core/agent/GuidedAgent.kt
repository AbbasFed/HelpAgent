package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.guidance.GuidanceTopic
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.PendingQuestion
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
 * The agent the app runs. Nothing it says about first aid is written by a model:
 *  - guidance is fixed text from the data file, chosen by strict word matching;
 *  - questions about the incident are answered from the record;
 *  - when the sentence matches no topic, an optional model may *suggest* one, and the user is
 *    asked to confirm before anything is said. A model's guess is never acted on by itself.
 * Recording, place lookup, calling and retrying are the deterministic tools and policy.
 *
 * Works with no model at all ([llm] = null): then unmatched sentences are simply noted.
 */
class GuidedAgent(
    private val llm: LlmClient?,
    private val executor: ToolExecutor,
    private val ctx: ToolContext,
    private val logger: StepLogger = NoopStepLogger,
    private val sequencer: RuleBasedController = RuleBasedController(ctx, executor),
    /** True when [llm] can look at photos. */
    private val vision: Boolean = false,
) : Controller {
    override val id = "guided:" + (llm?.id ?: "no-model")
    private val topics get() = ctx.config.cards.guidance

    override suspend fun handle(event: Event): ControllerOutcome {
        val pending = ctx.store.current.pendingQuestion?.kind
        return when {
            event is Event.TopicChosen -> topics.firstOrNull { it.id == event.topicId }?.let { outcome(say(it.say)) } ?: ControllerOutcome()
            event is Event.UserPhoto -> photo(event)
            event is Event.UserSpeech && pending == QuestionKind.TOPIC_CONFIRM -> confirmTopic(event.text)
            // During the call-result question the coordinator only passes on sentences that are not a call result.
            event is Event.UserSpeech && pending !in setOf(QuestionKind.PLACE_CLARIFY, QuestionKind.HANDOVER_CORRECTION) -> speech(event)
            else -> sequencer.handle(event)
        }
    }

    private suspend fun speech(event: Event.UserSpeech): ControllerOutcome {
        val text = event.text
        val results = mutableListOf<ToolResult>()
        suspend fun run(tool: String, vararg args: Pair<String, Any>) = executor.run(
            ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString())) } }),
        ).also { results += it }

        val locationBefore = ctx.store.current.location.status
        // 1. Bookkeeping. The coordinator may already have stored this sentence (first report, a change).
        val journal = ctx.store.current.journal
        val sinceEvent = journal.drop(journal.indexOfLast { it.type == "event" } + 1)
        val clarified = sinceEvent.any { it.type == "location" && it.text.startsWith("clarified") }
        // A question to the app ("how long until they come?", "can I give him water?") is answered, not
        // recorded: it would otherwise be read to the responders as something observed.
        val askedWhere = ctx.store.current.pendingQuestion?.kind == QuestionKind.LOCATION
        val onlyPlace = askedWhere || edu.aub.helpagent.core.location.PlaceTalk.isOnlyAboutPlace(text)
        if (!clarified && !asksTheApp(text) && !onlyPlace && sinceEvent.none { it.type == "observation" }) run(ToolNames.RECORD_OBSERVATION, "text" to text, "source" to "USER", "confirmed" to false)
        val acknowledged = sinceEvent.any { it.type == "say" }

        // 2. Where they are: only from words that match the offline landmark list, or as the answer to "where are you?".
        if (!clarified) {
            val s = ctx.store.current
            val open = s.location.status !in setOf(LocationStatus.GPS_FIX, LocationStatus.RESOLVED)
            val namesLandmark = PlaceResolver.resolve(text, ctx.config.landmarks.landmarks).isNotEmpty()
            if (open && (namesLandmark || (s.pendingQuestion?.kind == QuestionKind.LOCATION && GuidanceMatcher.match(text, topics).isEmpty()))) {
                run(ToolNames.RESOLVE_PLACE, "query" to text)
                if (ctx.store.current.location.status == LocationStatus.AMBIGUOUS) return ControllerOutcome(steps = results.size, toolResults = results)
            }
        }

        // 2b. Words about the place ("next to the blue pharmacy") are kept with any GPS fix: GPS can be tens of
        //     metres off, and these words are what lets the responders find the door. Reported, never verified.
        val matchedHere = GuidanceMatcher.match(text, topics)
        val placeNote = if (clarified) null else if (askedWhere && matchedHere.isEmpty()) text.trim().take(120) else edu.aub.helpagent.core.location.PlaceTalk.note(text)
        if (placeNote != null) {
            ctx.store.update {
                val merged = listOfNotNull(it.location.userNote, placeNote).distinct().joinToString("; ").takeLast(240)
                it.copy(
                    location = it.location.copy(userNote = merged),
                    pendingQuestion = it.pendingQuestion?.takeIf { q -> q.kind != QuestionKind.LOCATION || it.location.status !in setOf(LocationStatus.GPS_FIX) },
                ).withJournal(ctx.clock.now(), "location", "user says: $placeNote")
            }
        }

        // 3. What to say. Fixed guidance first; then answers from the record; otherwise just acknowledge.
        val state = ctx.store.current
        val matched = matchedHere
        // Said only when this sentence is what told us the place.
        val located = if (!clarified && locationBefore != LocationStatus.RESOLVED && state.location.status == LocationStatus.RESOLVED) "Got it, you're at ${state.location.label}." else null
        val spoken: String? = when {
            matched.isNotEmpty() -> listOfNotNull(located, GuidanceMatcher.say(matched)).joinToString(" ")
            StatusAnswers.isQuestion(text) -> StatusAnswers.answer(text, state, ctx.config, ctx.clock.now())
            located != null -> located
            placeNote != null -> "Got it. I'll tell the responders where you are: ${placeNote.trim().trimEnd('.')}."
            clarified || acknowledged -> null
            else -> StatusAnswers.noted(state)
        }
        logger.log(StepRecord(ctx.clock.now(), state.incidentId, event.describe(), 1, 0, "", "ok", if (matched.isNotEmpty()) "guidance: " + matched.joinToString { it.id } else "no topic", null, null, 0, 0, "fixed"))
        // Whether a question was open BEFORE this sentence: the call placed below opens "how did the call
        // go?", and that must not stop the model from looking at the first description (found on the
        // phone: "his lips are turning blue" got no suggestion because the call had just started).
        val before = ctx.store.current
        val questionOpenBefore = before.pendingQuestion != null

        // 4. Call first. When this sentence can start the first call, nothing is read before dialling:
        //    the steps are on the screen at once and are said as soon as that call ends. When no call can
        //    be placed (no signal, nobody to call), the steps are said now, as before.
        val callExpected = before.contactAttempts.isEmpty() && before.retry == null && ctx.policy.canCallAutomatically(before) &&
            (before.described || !ctx.config.settings.explainFirst)
        var out: ControllerOutcome
        if (callExpected) {
            val progressed = sequencer.progress()
            val callPlaced = ctx.store.current.contactAttempts.size > before.contactAttempts.size && ctx.store.current.activeCall != null
            out = if (callPlaced) {
                val steps = listOfNotNull(located, if (matched.isNotEmpty()) GuidanceMatcher.say(matched) else null).joinToString(" ").ifEmpty { null }
                if (steps != null) ctx.store.update { it.copy(deferredSpeech = steps).withJournal(ctx.clock.now(), "agent", "call first: steps held until the call ends") }
                ControllerOutcome(steps = results.size + 1, toolResults = results)
            } else ControllerOutcome(spoken?.let(::say), steps = results.size + 1, toolResults = results)
            // Lets the screen offer "show me the steps" under this answer.
            if (matched.isNotEmpty()) ctx.store.journal("guidance", matched.joinToString(",") { it.id })
            out += progressed
        } else {
            out = ControllerOutcome(spoken?.let(::say), steps = results.size + 1, toolResults = results)
            if (matched.isNotEmpty()) ctx.store.journal("guidance", matched.joinToString(",") { it.id })
            out += sequencer.progress()
        }

        // 5. Nothing matched and nothing else was being asked: let the model suggest a topic, and ask.
        if (matched.isEmpty() && !StatusAnswers.isQuestion(text) && llm != null && !questionOpenBefore) out += suggest(text)
        return out
    }

    private fun asksTheApp(text: String): Boolean = StatusAnswers.isQuestionLike(text)

    /** The model may only name one topic from the list; the user decides whether it applies. */
    private suspend fun suggest(text: String): ControllerOutcome {
        val prompt = classifyPrompt(text, topics)
        val response = try { llm!!.complete(LlmRequest("", prompt, maxTokens = 12, freeText = true)) } catch (e: Exception) {
            ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(100)}"); null
        }
        val answer = response?.text?.trim()?.lowercase()?.split(Regex("[^a-z_]+"))?.firstOrNull { it.isNotBlank() }
        val topic = topics.firstOrNull { it.id == answer }
        logger.log(StepRecord(ctx.clock.now(), ctx.store.current.incidentId, "classify: ${text.take(60)}", 1, prompt.length, response?.text?.take(80) ?: "", if (response == null) "llm failure" else "ok", "suggested: ${topic?.id ?: "none"}", null, null, response?.latencyMs ?: 0, 0, llm!!.id))
        if (topic == null) return ControllerOutcome(llmLatencyMs = response?.latencyMs ?: 0, invalidOutputs = if (response == null) 1 else 0)
        val q = "Do you need steps for ${topic.title.lowercase()}?"
        ctx.store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.TOPIC_CONFIRM, q, listOf("Yes", "No")), suggestedTopicId = topic.id).withJournal(ctx.clock.now(), "ask", q) }
        ctx.speaker.speak(q)
        return ControllerOutcome(q, steps = 1, llmLatencyMs = response?.latencyMs ?: 0)
    }

    private suspend fun confirmTopic(text: String): ControllerOutcome {
        val topic = topics.firstOrNull { it.id == ctx.store.current.suggestedTopicId }
        ctx.store.update { it.copy(pendingQuestion = null, suggestedTopicId = null) }
        val reply = GuidanceMatcher.tokens(text).joinToString(" ")
        return when {
            topic != null && reply in YES && '?' !in text -> outcome(say(topic.say))
            reply in NO -> outcome(say("Okay. Tap First aid any time and pick what fits."))
            // Not a yes or no: it is a new sentence, handle it as one.
            else -> speech(Event.UserSpeech(text))
        }
    }

    /** A photo can only be described, never trusted: the description is labelled and no advice is derived from it. */
    private suspend fun photo(event: Event.UserPhoto): ControllerOutcome {
        if (llm == null || !vision) return outcome(say("I can't look at photos on this phone. Tell me what you see instead."))
        val response = try {
            llm.complete(LlmRequest("", PHOTO_PROMPT, maxTokens = 80, freeText = true, imagePath = event.path))
        } catch (e: Exception) { ctx.store.journal("agent", "LLM error: ${e.javaClass.simpleName} ${e.message?.take(100)}"); null }
        val description = response?.text?.let(::clean)?.takeIf { it.length > 3 }
        logger.log(StepRecord(ctx.clock.now(), ctx.store.current.incidentId, event.describe(), 1, PHOTO_PROMPT.length, response?.text?.take(300) ?: "", if (description != null) "ok" else "no usable reply", "photo description", null, null, response?.latencyMs ?: 0, 0, llm.id))
        if (description == null) return outcome(say("I couldn't make out the photo. Tell me what you see instead."), invalid = 1)
        val r = executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive("photo, described by the phone (not verified): $description")); put("source", JsonPrimitive("SYSTEM")); put("confirmed", JsonPrimitive(false))
        }))
        val spoken = say("I think the photo shows this, but please check it yourself: $description Tap First aid if you need steps.")
        return ControllerOutcome(spoken, steps = 2, toolResults = listOf(r), llmLatencyMs = response.latencyMs)
    }

    private fun say(text: String): String {
        ctx.speaker.speak(text)
        ctx.store.update { it.copy(lastSpoken = text).withJournal(ctx.clock.now(), "say", text) }
        return text
    }

    private fun outcome(spoken: String, invalid: Int = 0) = ControllerOutcome(spoken, steps = 1, invalidOutputs = invalid)

    companion object {
        private val YES = setOf("yes", "yeah", "yep", "ok", "okay", "sure", "yes please")
        private val NO = setOf("no", "nope", "not now", "not yet", "no thanks", "no thank you")
        const val PHOTO_PROMPT = "Describe only what is clearly visible in this photo, in one or two short plain sentences. Do not guess, do not give advice."

        fun classifyPrompt(text: String, topics: List<GuidanceTopic>): String = buildString {
            appendLine("Pick the first-aid topic for what a bystander says. Answer with exactly one word from this list: " + topics.joinToString(", ") { it.id } + ", none.")
            appendLine("\"his lips are turning blue\" -> not_breathing")
            appendLine("\"she touched the stove\" -> burn")
            appendLine("\"he looks pale\" -> none")
            append("\"" + text.replace("\"", "'").take(200) + "\" ->")
        }

        /** Model text made safe to show and speak: no markup, at most two sentences. */
        fun clean(raw: String): String {
            val t = raw.replace(Regex("[*_#`>]"), "").replace(Regex("\\s+"), " ").trim()
            val sentences = Regex("[^.!?]+[.!?]+").findAll(t).map { it.value.trim() }.toList()
            return if (sentences.size > 2) sentences.take(2).joinToString(" ") else t
        }
    }
}
