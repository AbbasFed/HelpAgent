package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.baseline.RuleBasedController
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.CheckAnswer
import edu.aub.helpagent.core.guidance.CheckEngine
import edu.aub.helpagent.core.guidance.CheckNode
import edu.aub.helpagent.core.guidance.CheckStep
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
 *  - when the words don't say which guidance applies ("he collapsed", "she isn't well", "what do I
 *    do?"), the guided checks ask fixed questions (responding? breathing normally?) and code picks
 *    the guidance from the answers. Not sure always takes the safer branch;
 *  - when the sentence matches no topic after the checks, an optional model may *suggest* one, and
 *    the user is asked to confirm before anything is said. A model's guess is never acted on by itself.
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
    /** The decision model (ml/). When set, it picks the guide from what was said; unsure, the word matcher does. */
    private val classifier: edu.aub.helpagent.core.guidance.CaseClassifier? = null,
) : Controller {
    override val id = "guided:" + (llm?.id ?: "no-model")
    private val topics get() = ctx.config.cards.guidance
    private val flow get() = ctx.config.cards.checks
    private var lastText: String? = null
    private var lastMatch: List<GuidanceTopic> = emptyList()
    /** What the model decided for [lastText] ("sure", "several", "unsure: ..."), and whether to ask for a clearer description. */
    private var lastKind: String = ""
    private var lastClarify = false

    /** Guides for a sentence: the decision model when there is one, else strict word matching. One run per sentence. */
    private fun match(text: String): List<GuidanceTopic> {
        val c = classifier ?: return GuidanceMatcher.match(text, topics)
        if (text == lastText) return lastMatch
        val d = runCatching { edu.aub.helpagent.core.guidance.ModelMatcher.decide(text, topics, c) }
            .getOrElse { return GuidanceMatcher.match(text, topics) }
        val s = ctx.store.current
        // Not sure, before any guide or check: ask ONCE for a short, clear description (CLARIFY). Already asked, or
        // so unsure the model has no idea ("very low"): no more questions that cost time, the safety checks decide.
        val early = s.journal.none { it.type == "guidance" } && !s.checksDone
        val asked = s.journal.any { it.type == "agent" && it.text.startsWith(ASKED_AGAIN) }
        lastClarify = d.kind == "unsure: word matcher" && early && !asked
        lastKind = d.kind
        lastText = text
        lastMatch = when {
            lastClarify -> emptyList()
            d.kind == "unsure: very low" && early -> emptyList()
            else -> d.topics
        }
        ctx.store.journal("model", d.kind + ": " + d.ranked.take(3).joinToString { (id, p) -> "$id %.2f".format(p) } +
            (if (d.kind == "several") " | several: " + d.topics.joinToString { it.id } else ""))
        return lastMatch
    }

    /** Guides said for this sentence go in the record; for several emergencies only the first, the rest as the plan. */
    private fun journalGuides(matched: List<GuidanceTopic>, several: Boolean) {
        if (matched.isEmpty()) return
        if (!several) { ctx.store.journal("guidance", matched.joinToString(",") { it.id }); return }
        ctx.store.journal("plan", matched.joinToString(",") { it.id })
        ctx.store.journal("guidance", matched.first().id)
    }

    /** Several emergencies at once: name them all, then the most urgent one's steps; "next" gives the following one. */
    private fun severalSay(ts: List<GuidanceTopic>): String =
        "I see ${ts.size} problems: ${ts.joinToString(", ") { it.title.lowercase() }}. Most urgent first, ${ts.first().title.lowercase()}: " +
            ts.first().say + " When that is under control, tell me \"next\" and I'll give you the next one."


    override suspend fun handle(event: Event): ControllerOutcome {
        val pending = ctx.store.current.pendingQuestion?.kind
        return when {
            event is Event.TopicChosen -> {
                // Picking a topic on the screen answers the checks too.
                if (pending == QuestionKind.CHECK) endChecks()
                topics.firstOrNull { it.id == event.topicId }?.let { outcome(say(it.say)) } ?: ControllerOutcome()
            }
            event is Event.UserSpeech && pending == QuestionKind.CHECK -> checkReply(event.text)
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
            // A weak GPS fix (worse than 50 m) is less exact than a known place the person names ("we're at AUB Bechtel"):
            // the named place becomes the location. A good fix later (30 m or better) takes over again.
            // Only a name that matches exactly one known place: "the main gate" (several) stays a note next to the GPS.
            val weakGps = s.location.status == LocationStatus.GPS_FIX && (s.location.accuracyM ?: 0.0) > 50
            val namesOnePlace = PlaceResolver.resolve(text, ctx.config.landmarks.landmarks).size == 1
            if ((weakGps && namesOnePlace) || (open && (namesLandmark || (s.pendingQuestion?.kind == QuestionKind.LOCATION && match(text).isEmpty())))) {
                run(ToolNames.RESOLVE_PLACE, "query" to text)
                if (ctx.store.current.location.status == LocationStatus.AMBIGUOUS) return ControllerOutcome(steps = results.size, toolResults = results)
            }
        }

        // 2b. Words about the place ("next to the blue pharmacy") are kept with any GPS fix: GPS can be tens of
        //     metres off, and these words are what lets the responders find the door. Reported, never verified.
        // Retelling the story after a guide was given ("he wasn't breathing, I did CPR, now he's breathing again")
        // names the old case again; that is an update to answer (FollowUp), not a new emergency to restart.
        val givenBefore = ctx.store.current.journal.filter { it.type == "guidance" }.flatMap { it.text.split(",") }.map { it.trim() }.toSet()
        val matchedRaw = match(text)
        val retell = givenBefore.isNotEmpty() && matchedRaw.isNotEmpty() && matchedRaw.all { it.id in givenBefore } && FollowUp.kind(text) != null
        val matchedHere = if (retell) emptyList() else matchedRaw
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
        // A topic whose text covers several situations ("he collapsed": awake? breathing?) is decided by its
        // checks instead, unless the words already name where the checks would lead ("collapsed, not breathing").
        val several = classifier != null && lastText == text && lastKind == "several" && matchedHere.size >= 2
        val checked = if (several) null else matchedHere.firstOrNull { it.check != null && flow?.node(it.check) != null }
            ?.takeIf { t -> flow?.let { f -> matchedHere.none { m -> m.id != t.id && m.id in CheckEngine.reachableTopics(f, t.check!!) } } == true }
        // "What do I do?" before any first-aid step was given: the checks are the answer.
        val wantsSteps = matchedHere.isEmpty() && isNextStepQuestion(text) && flow != null && !state.checksDone &&
            state.journal.none { it.type == "guidance" }
        val matched = matchedHere - setOfNotNull(checked)
        // A condition the app has no steps for ("I think he has an infection"): one honest fixed line, kept in the
        // record, instead of a guessed topic or a round of questions. Never when a topic matched (urgent first).
        val noTopic = ctx.config.cards.noTopic?.takeIf { n -> matchedHere.isEmpty() && !StatusAnswers.isQuestion(text) && n.names(text) }
        // A guide was already given and this is an update or question about it ("he's better", "what now?",
        // "there's no help"): answered from the record and the current guide, not as a new report (FollowUp).
        val givenIds = state.journal.filter { it.type == "guidance" }.flatMap { it.text.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
        // Several emergencies were listed: "better" / "next" moves on to the next one; the wrap-up only after the last.
        val planned = state.journal.lastOrNull { it.type == "plan" }?.text?.split(",")?.map { it.trim() }.orEmpty()
        val nextPlanned = planned.firstOrNull { it !in givenIds }?.let { id -> topics.firstOrNull { it.id == id } }
        var planStep: GuidanceTopic? = null
        val followUp = if (matchedHere.isEmpty() && noTopic == null && givenIds.isNotEmpty() && !clarified && !onlyPlace)
            FollowUp.kind(text)?.let { k ->
                val more = nextPlanned?.let { n -> planned.count { it !in givenIds } > 1 }
                val step = nextPlanned?.let { n -> FollowUp.nextInPlan(k, n, more == true) }
                if (step != null) { planStep = nextPlanned; return@let step }
                val given = givenIds.distinct().let { ids -> ids.sortedBy { givenIds.lastIndexOf(it) } }.mapNotNull { id -> topics.firstOrNull { it.id == id } }
                val mayMentionCall = state.contactAttempts.isEmpty() && state.journal.none { it.type == "say" && "tap Call help once" in it.text }
                FollowUp.reply(k, given, mayMentionCall)
            } else null
        planStep?.let { ctx.store.journal("guidance", it.id) }
        // The model was not sure what this is: ask once for a short, clear description (the user guidelines).
        val clarify = classifier != null && lastText == text && lastClarify && matchedHere.isEmpty() && noTopic == null && followUp == null &&
            placeNote == null && !onlyPlace && !clarified && !StatusAnswers.isQuestion(text) && !isNextStepQuestion(text)
        if (clarify) ctx.store.journal("agent", "$ASKED_AGAIN (model: $lastKind)")
        // Not about anyone being hurt or unwell ("we're playing tennis"): say what the app is for, instead of
        // starting the checks or noting it. The model decides when it is loaded; a fixed word list otherwise.
        val offTopic = matchedHere.isEmpty() && noTopic == null && followUp == null && !clarify && placeNote == null && !onlyPlace && !clarified &&
            !StatusAnswers.isQuestion(text) && !isNextStepQuestion(text) && isOffTopic(text)
        // Not an emergency, so not "what happened": it is not read to the responders, and "Tell me what happened"
        // stays open (nothing that waits for a description, like the place follow-up, starts from it).
        if (offTopic) ctx.store.update { st ->
            val tookAsReport = sinceEvent.any { it.type == "observation" && it.text == "what happened: $text" }
            st.copy(
                described = if (tookAsReport) false else st.described,
                observations = st.observations.filterNot { o -> o.source == edu.aub.helpagent.core.model.ObservationSource.USER && o.text == text },
                // Kept in the log, but no longer as an observation the handover timeline would read out.
                journal = st.journal.map { j -> if (j.type == "observation" && j.text == "what happened: $text") j.copy(type = "agent", text = "not an emergency: $text") else j },
                pendingQuestion = if (tookAsReport) st.pendingQuestion ?: PendingQuestion(QuestionKind.DESCRIBE, OFF_TOPIC) else st.pendingQuestion,
            ).withJournal(ctx.clock.now(), "agent", "not an emergency: not kept as an observation")
        }
        // Said only when this sentence is what told us the place.
        val located = if (!clarified && locationBefore != LocationStatus.RESOLVED && state.location.status == LocationStatus.RESOLVED) "Got it, you're at ${state.location.label}." else null
        val spoken: String? = when {
            matched.isNotEmpty() -> listOfNotNull(located, if (several) severalSay(matched) else GuidanceMatcher.say(matched)).joinToString(" ")
            followUp != null -> listOfNotNull(located, followUp).joinToString(" ")
            clarify -> listOfNotNull(located, CLARIFY).joinToString(" ")
            checked != null || wantsSteps -> located
            StatusAnswers.isQuestion(text) -> StatusAnswers.answer(text, state, ctx.config, ctx.clock.now())
            noTopic != null -> listOfNotNull(located, noTopic.say).joinToString(" ")
            offTopic -> OFF_TOPIC
            located != null -> located
            placeNote != null -> "Got it. I'll tell the responders where you are: ${placeNote.trim().trimEnd('.')}."
            clarified || acknowledged -> null
            // Nothing recognisable and nobody on the phone with them: the checks will ask instead of "noted".
            willCheck(text, matchedHere, placeNote, onlyPlace) -> null
            else -> StatusAnswers.noted(state)
        }
        logger.log(StepRecord(ctx.clock.now(), state.incidentId, event.describe(), 1, 0, "", "ok", if (matchedHere.isNotEmpty()) "guidance: " + matchedHere.joinToString { it.id } else "no topic", null, null, 0, 0, "fixed"))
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
                val steps = listOfNotNull(located, when {
                    matched.isNotEmpty() -> if (several) severalSay(matched) else GuidanceMatcher.say(matched)
                    clarify -> CLARIFY
                    else -> noTopic?.say
                }).joinToString(" ").ifEmpty { null }
                if (steps != null) ctx.store.update { it.copy(deferredSpeech = steps).withJournal(ctx.clock.now(), "agent", "call first: steps held until the call ends") }
                ControllerOutcome(steps = results.size + 1, toolResults = results)
            } else ControllerOutcome(spoken?.let(::say), steps = results.size + 1, toolResults = results)
            // Lets the screen offer "show me the steps" under this answer.
            journalGuides(matched, several)
            out += progressed
        } else {
            out = ControllerOutcome(spoken?.let(::say), steps = results.size + 1, toolResults = results)
            journalGuides(matched, several)
            out += sequencer.progress()
        }

        // 5. Which guidance applies is still open and nothing else is being asked: the guided checks ask.
        //    During a call the app is quiet: what it would say is held and said when the call ends
        //    (IncidentCoordinator.speakHeldSteps), and the user's answer then starts the checks.
        val inCall = ctx.store.current.activeCall != null
        val free = ctx.store.current.pendingQuestion == null && !inCall
        val vague = !offTopic && followUp == null && !clarify && willCheck(text, matchedHere, placeNote, onlyPlace, duringCall = inCall)
        when {
            checked != null && free -> return out + startChecks(checked.check!!, text)
            checked != null && inCall -> { holdUntilCallEnds(checked.say); ctx.store.journal("guidance", checked.id) }
            checked != null -> out += ControllerOutcome(say(checked.say), steps = 1).also { ctx.store.journal("guidance", checked.id) }
            wantsSteps && free -> return out + startChecks(flow!!.start, text)
            (wantsSteps || vague) && inCall -> flow?.let { f -> f.node(f.start) }?.let { holdUntilCallEnds("When you can, tell me: ${it.ask}") }
        }
        // 6. Nothing recognisable: the checks ask first ("Do they respond?"). On the phone the small model's
        //    guesses for vague reports were often an urgent topic ("not ok" -> not breathing), so it never goes first.
        if (free && vague) return out + startChecks(flow!!.start, text)
        // 7. After the checks: let the model suggest a topic, and ask.
        //    Not for a condition the app knows it has no steps for: any topic the model named would be a wrong answer.
        if (matched.isEmpty() && checked == null && noTopic == null && !offTopic && !vague && !StatusAnswers.isQuestion(text) && llm != null && classifier == null && !questionOpenBefore) out += suggest(text)
        return out
    }

    /** True when the sentence is about something other than an emergency. Never when it has a sign of one. */
    private suspend fun isOffTopic(text: String): Boolean {
        val lower = text.lowercase()
        // Any sign of an emergency, or nothing that sounds like everyday talk: never off-topic, and the model is not asked.
        if (EMERGENCY_CUE.containsMatchIn(lower) || !EVERYDAY.containsMatchIn(lower)) return false
        // Everyday talk ("my friend is playing football"): the model, when loaded, has the last word.
        llm?.let { m ->
            val r = try { m.complete(LlmRequest("", offTopicPrompt(text), maxTokens = 4, freeText = true)) } catch (e: Exception) { null }
            val word = r?.text?.trim()?.lowercase()?.split(Regex("[^a-z_]+"))?.firstOrNull { it.isNotBlank() }
            ctx.store.journal("agent", "model on off-topic: ${word ?: "no answer"}")
            if (word == "emergency") return false
        }
        return true
    }

    /** An unrecognised statement about the person, before the checks have run: the checks find out what applies. */
    private fun willCheck(text: String, matched: List<GuidanceTopic>, placeNote: String?, onlyPlace: Boolean, duringCall: Boolean = false): Boolean {
        val s = ctx.store.current
        // A clear condition with no topic is not vague, unless it also hints they may not respond ("very drowsy").
        val noTopic = ctx.config.cards.noTopic
        if (noTopic != null && noTopic.names(text) && !noTopic.mayMeanUnresponsive(text)) return false
        return flow != null && !s.checksDone && matched.isEmpty() && placeNote == null && !onlyPlace &&
            !StatusAnswers.isQuestionLike(text) && s.phase == edu.aub.helpagent.core.model.IncidentPhase.ACTIVE &&
            (s.pendingQuestion == null || s.pendingQuestion.kind == QuestionKind.CHECK || (duringCall && s.pendingQuestion.kind == QuestionKind.CALL_OUTCOME))
    }

    /** Said when the call ends, after anything already held (the app stays quiet while the phone rings). */
    private fun holdUntilCallEnds(text: String) {
        ctx.store.update {
            if (it.deferredSpeech?.contains(text) == true) it
            else it.copy(deferredSpeech = listOfNotNull(it.deferredSpeech, text).joinToString(" "))
                .withJournal(ctx.clock.now(), "agent", "held until the call ends: $text")
        }
    }

    // ---- guided checks ----

    /** Starts the checks at [nodeId]. What was already said may answer the first question ("he's unconscious"). */
    private suspend fun startChecks(nodeId: String, said: String): ControllerOutcome {
        val f = flow ?: return ControllerOutcome()
        val node = f.node(nodeId) ?: return ControllerOutcome()
        ctx.store.journal("check", "start at ${node.id}")
        val answered = if (node.free) null else CheckEngine.answerFromReport(node, said)
        if (answered != null) {
            ctx.store.journal("check", "${node.id}: ${answered.name.lowercase()} (from what was said)")
            return apply(CheckEngine.follow(f, node, answered, topics), node, answered)
        }
        return ask(node, first = true)
    }

    private suspend fun checkReply(text: String): ControllerOutcome {
        val f = flow
        val node = f?.node(ctx.store.current.checkNodeId)
        if (f == null || node == null) { endChecks(); return speech(Event.UserSpeech(text)) }
        var step = CheckEngine.next(f, node, text, topics)
        var answer: CheckAnswer? = if (step is CheckStep.Unclear || node.free) null else CheckEngine.answer(node, text)
        // A question to the app ("how long will they be?") is answered, and the check asked again. It is not an unclear reply.
        // Replies are read by fixed words only: on the phone the model read "blue car outside" as "no".
        if (step !is CheckStep.Topics && StatusAnswers.isQuestionLike(text)) {
            val reply = if (StatusAnswers.isQuestion(text) && !isNextStepQuestion(text)) StatusAnswers.answer(text, ctx.store.current, ctx.config, ctx.clock.now()) + " " else ""
            return outcome(say(reply + node.ask))
        }
        // "What's wrong?" answered in words no topic knows, about someone who is awake: the model may suggest a topic,
        // which the user confirms. A No carries on with the checks (see confirmTopic).
        // What the user says is wrong goes in the record for the responders, in their words.
        if (node.free) executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive(text.trim().take(200))); put("source", JsonPrimitive("USER")); put("confirmed", JsonPrimitive(false))
        }))
        // Not with the decision model loaded: on the phone the small LLM's topic guesses were often wrong.
        if (node.free && step !is CheckStep.Topics && llm != null && classifier == null) {
            val asked = suggest(text)
            if (ctx.store.current.pendingQuestion?.kind == QuestionKind.TOPIC_CONFIRM) return asked
        }
        if (step is CheckStep.Unclear) {
            val s = ctx.store.current
            if (s.checkReasks < f.maxReasks) {
                ctx.store.update { it.copy(checkReasks = it.checkReasks + 1) }
                return ControllerOutcome(say("Sorry, I didn't catch that. " + node.ask + if (node.free) "" else " Yes, no, or not sure?"), steps = 1)
            }
            // Asked twice with no clear answer: never stall in an emergency. Take the not-sure branch, which is the safer one.
            ctx.store.journal("check", "${node.id}: no clear answer, took the not-sure branch")
            answer = if (node.free) null else CheckAnswer.UNSURE
            step = if (node.free) CheckEngine.go(f, node.fallback, topics) ?: CheckStep.Unclear else CheckEngine.follow(f, node, CheckAnswer.UNSURE, topics)
        }
        // What was answered goes in the record for the responders.
        if (!node.free) executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive("asked \"${node.ask}\": ${answer?.name?.lowercase()?.let { a -> if (a == "unsure") "not sure" else a } ?: "see words"} (\"${text.trim().take(80)}\")"))
            put("source", JsonPrimitive("USER")); put("confirmed", JsonPrimitive(false))
        }))
        ctx.store.journal("check", "${node.id}: ${answer?.name?.lowercase() ?: "words"} -> ${describe(step)}")
        return apply(step, node, answer)
    }

    private suspend fun apply(step: CheckStep, from: CheckNode, answer: CheckAnswer?): ControllerOutcome = when (step) {
        is CheckStep.Ask -> ask(step.node, first = true)
        is CheckStep.Topics -> {
            endChecks(done = true)
            val out = outcome(say(GuidanceMatcher.say(step.topics)))
            ctx.store.journal("guidance", step.topics.joinToString(",") { it.id })
            out + sequencer.progress()
        }
        is CheckStep.Leaf -> {
            endChecks(done = true)
            val out = outcome(say(step.leaf.say))
            step.leaf.topic?.let { ctx.store.journal("guidance", it) }
            out + sequencer.progress()
        }
        // Only with broken data (a branch to nowhere); the data test forbids it. Fall back to asking the same question.
        CheckStep.Unclear -> ask(from, first = false)
    }

    private fun ask(node: CheckNode, first: Boolean): ControllerOutcome {
        val options = if (node.free) emptyList() else listOf("Yes", "No", "Not sure")
        ctx.store.update {
            it.copy(pendingQuestion = PendingQuestion(QuestionKind.CHECK, node.ask, options), checkNodeId = node.id, checkReasks = 0)
                .withJournal(ctx.clock.now(), "ask", node.ask)
        }
        val text = listOfNotNull(node.lead.takeIf { first }, node.ask).joinToString(" ")
        ctx.speaker.speak(text)
        ctx.store.update { it.copy(lastSpoken = text) }
        return ControllerOutcome(text, steps = 1)
    }

    private fun endChecks(done: Boolean = false) = ctx.store.update {
        it.copy(
            pendingQuestion = it.pendingQuestion?.takeIf { q -> q.kind != QuestionKind.CHECK },
            checkNodeId = null, checkReasks = 0, checksDone = it.checksDone || done,
        )
    }

    private fun describe(step: CheckStep) = when (step) {
        is CheckStep.Ask -> "ask ${step.node.id}"
        is CheckStep.Topics -> "guidance " + step.topics.joinToString(",") { it.id }
        is CheckStep.Leaf -> "say ${step.leaf.id}"
        CheckStep.Unclear -> "unclear"
    }

    private fun asksTheApp(text: String): Boolean = StatusAnswers.isQuestionLike(text)

    private fun isNextStepQuestion(text: String): Boolean = text.lowercase().replace('’', '\'').let { t -> NEXT_STEP.any { it in t } }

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
        // Suggested during the checks (at "What's wrong?"): yes ends them with that topic, no carries on with them.
        val within = flow?.node(ctx.store.current.checkNodeId)
        if (within != null) return when {
            topic != null && reply in YES && '?' !in text -> { endChecks(done = true); outcome(say(topic.say)).also { ctx.store.journal("guidance", topic.id) } + sequencer.progress() }
            reply in NO -> apply(CheckEngine.go(flow!!, within.fallback, topics) ?: CheckStep.Unclear, within, null)
            else -> {
                ctx.store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.CHECK, within.ask)) }
                checkReply(text)
            }
        }
        return when {
            topic != null && reply in YES && '?' !in text -> outcome(say(topic.say))
            // Not that topic: the checks find out what does apply, once per incident.
            reply in NO && flow != null && !ctx.store.current.checksDone -> outcome(say("Okay.")) + startChecks(flow!!.start, "")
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
        private val NEXT_STEP = listOf("what should i do", "what do i do", "what can i do", "what do we do", "what should we do", "what now", "help me", "how do i help", "how can i help")

        const val PHOTO_PROMPT = "Describe only what is clearly visible in this photo, in one or two short plain sentences. Do not guess, do not give advice."

        /** Asked once when the decision model is not sure: the user guidelines (GUIDE.md) in one line. */
        const val CLARIFY = "I'm not sure I understood. Tell me again in one short sentence, in simple words: who is hurt, and what you see right now. " +
            "Are they awake? Breathing? Bleeding? For example: \"my dad fell, he is awake, his leg is bleeding a lot.\" " +
            "If you don't know, say \"I don't know\" and I'll ask you simple questions."
        const val ASKED_AGAIN = "asked to describe again"
        const val OFF_TOPIC = "I can only help with a medical emergency. If someone is hurt or unwell, tell me what happened."
        /** Any sign that someone may be hurt or unwell: such a sentence is never called off-topic. */
        private val EMERGENCY_CUE = Regex(
            "\\b(hurt\\w*|pain\\w*|injur\\w*|fell|fall\\w*|collaps\\w*|faint\\w*|pass(ed)? out|blood\\w*|bleed\\w*|breath\\w*|unconscious|" +
                "not ok\\w*|not well|unwell|sick|ill|vomit\\w*|throw\\w* up|seiz\\w*|shak\\w*|chok\\w*|burn\\w*|cut|broke\\w*|dizzy|weak|help|" +
                "emergency|accident|hit|crash\\w*|stroke|heart|chest|allerg\\w*|swell\\w*|drown\\w*|attack\\w*|stab\\w*|shot|dead|dying|die\\w*|" +
                "wak\\w*|moving|respond\\w*|fever|sugar|diabet\\w*|pregnan\\w*|poison\\w*|overdos\\w*|swallow\\w*|drunk|cold|hot|pale|blue|scream\\w*|cry\\w*|wrong|" +
                "bit|bitten|bite\\w*|sting\\w*|stung|snake\\w*|nose\\w*|eyes?|drown\\w*|pills?|fumes|gas|asthma\\w*|wheez\\w*|inhaler|epi ?pen|" +
                "heat ?stroke|sunstroke|overheat\\w*)\\b",
        )
        /** Everyday activities and small talk. Only these are ever called off-topic, and only with no sign of an emergency. */
        private val EVERYDAY = Regex(
            "\\b(play\\w*|football|soccer|tennis|basketball|volleyball|game|match|movie|film|music|song|weather|homework|study\\w*|" +
                "shopping|cooking|dinner|lunch|breakfast|joke|tv|party|holiday|vacation|capital|president|hello|how are you|thanks|thank you)\\b",
        )

        fun offTopicPrompt(text: String): String = buildString {
            appendLine("Is this sentence from a bystander about someone who is hurt, unwell or in danger? Answer with exactly one word: emergency or other.")
            appendLine("\"my friend fell off his bike\" -> emergency")
            appendLine("\"he looks pale and is sweating\" -> emergency")
            appendLine("\"my friend is playing football\" -> other")
            appendLine("\"what is the capital of France\" -> other")
            append("\"" + text.replace("\"", "'").take(200) + "\" ->")
        }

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
