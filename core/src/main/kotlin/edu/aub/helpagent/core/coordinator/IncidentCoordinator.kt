package edu.aub.helpagent.core.coordinator

import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.Helper
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.Observation
import edu.aub.helpagent.core.model.ObservationSource
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.PendingQuestion
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.RetryPlan
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.helpers.HelperAdvice
import edu.aub.helpagent.core.tools.CallDemoContactTool
import edu.aub.helpagent.core.tools.RequestCallOutcomeTool
import edu.aub.helpagent.core.tools.HandoverSession
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.setTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The event queue + deterministic layer around the controller (agent or baseline).
 *
 * Safety-critical transitions (call outcomes, retries, signal, the Call-help button, phase
 * confirmations, handover) are applied here deterministically BEFORE the controller sees the
 * event, so they keep working if the LLM stalls, crashes or talks nonsense.
 */
class IncidentCoordinator(
    private val ctxProvider: () -> ToolContext,
    private val executorProvider: () -> ToolExecutor,
    private val handoverProvider: () -> HandoverSession,
    private val controllerProvider: () -> Controller,
) {
    constructor(ctx: ToolContext, executor: ToolExecutor, handover: HandoverSession, controllerProvider: () -> Controller) :
        this({ ctx }, { executor }, { handover }, controllerProvider)

    // Read on every use: when the settings change the app rebuilds these, and the Call-help button
    // and retries must use the numbers in the settings now, not the ones from when the app started.
    private val ctx get() = ctxProvider()
    private val executor get() = executorProvider()
    private val handover get() = handoverProvider()
    private val store get() = ctx.store
    private val policy get() = ctx.policy
    private val queue = Channel<Event>(Channel.UNLIMITED)
    private val listeners = mutableListOf<(Event, ControllerOutcome) -> Unit>()

    /** Interactions = questions asked to the user + things spoken; used by the evaluation suite. */
    var interactions: Int = 0
        private set

    fun onProcessed(l: (Event, ControllerOutcome) -> Unit) { listeners += l }

    private val _busy = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** True while an event is being worked on (the UI shows "thinking"). */
    val busy: kotlinx.coroutines.flow.StateFlow<Boolean> = _busy

    /** Non-blocking submit from UI / scheduler / phone callbacks. */
    fun submit(event: Event) { queued.incrementAndGet(); queue.trySend(event) }
    private val queued = java.util.concurrent.atomic.AtomicLong()
    private val handled = java.util.concurrent.atomic.AtomicLong()

    /** Waits until every submitted event has been processed (and saved), or the timeout passes. */
    suspend fun awaitIdle(timeoutMs: Long): Boolean = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
        while (handled.get() < queued.get()) kotlinx.coroutines.delay(20)
        true
    } ?: false

    /** Runs the queue forever on the given scope (app). Tests call [process] directly instead. */
    fun start(scope: CoroutineScope) {
        scope.launch {
            for (e in queue) {
                _busy.value = true
                runCatching { process(e) }.onFailure { ctx.store.journal("error", "${it.javaClass.simpleName}: ${it.message}") }
                handled.incrementAndGet()
                _busy.value = !queue.isEmpty
            }
        }
    }

    fun startIncident(goal: String? = null, callNow: Boolean = false, findLocation: Boolean = false) {
        store.reset(goal)
        ctx.scheduler.cancelAll()
        submit(Event.Start(goal ?: store.current.goal, callNow, findLocation))
    }

    /** Called once on app start when a persisted incident exists: re-arms timers/retries and tells the controller. */
    suspend fun restore(): ControllerOutcome {
        val s = store.current
        if (s.phase.isClosed || !s.hasStarted) return ControllerOutcome()
        // Helpers who joined before the restart must still be able to reach the phone.
        if (s.helperSession != null && !ctx.helperHub.isRunning()) ctx.helperHub.start()
        s.retry?.let { if (it.dueAt > ctx.clock.now()) ctx.scheduler.scheduleRetry(it.dueAt, it.contactId) else submit(Event.RetryDue(it.contactId)) }
        s.timers.filter { !it.finished }.forEach { t ->
            if (t.endsAt > ctx.clock.now()) ctx.scheduler.scheduleTimer(t.timerId, t.endsAt) else submit(Event.TimerFinished(t.timerId))
        }
        return process(Event.Restored)
    }

    /** Processes one event fully (deterministic effects, then controller). Sequential by design. */
    suspend fun process(event: Event): ControllerOutcome {
        val initial = store.current
        // A background connection event must not open an incident or start its guidance.
        if (event is Event.SignalChanged && !canReactToSignal(initial)) {
            handleSignal(event.available, ctx.clock.now())
            return ControllerOutcome().also { outcome -> listeners.forEach { it(event, outcome) } }
        }
        if (initial.phase.isClosed && event !is Event.CallEnded && event !is Event.Start) return ControllerOutcome()
        store.journal("event", event.describe())
        val forController = preprocess(event)
        var outcome = ControllerOutcome()
        if (forController != null) {
            outcome = controllerProvider().handle(forController)
        }
        val current = store.current
        val spokenByController = current.lastSpoken
        if (event is Event.UserSpeech && !initial.described && current.described && policy.automaticCalls &&
            current.phase == IncidentPhase.ACTIVE && !current.signalAvailable && current.helpStatus == HelpStatus.NOT_STARTED
        ) {
            handleSignalLoss(ctx.clock.now())
        }
        matchHelpers()
        askPlaceDetail()
        // A guided-check or topic question ("Do they respond?") must be the last thing heard, not buried under notices said after it.
        store.current.let { after ->
            val q = after.pendingQuestion
            if ((q?.kind == QuestionKind.CHECK || q?.kind == QuestionKind.TOPIC_CONFIRM) && after.lastSpoken != spokenByController) {
                ctx.speaker.speak(q.text)
                store.update { it.copy(lastSpoken = q.text) }
            }
        }
        interactions += countInteractions(outcome)
        listeners.forEach { it(event, outcome) }
        return outcome
    }

    private fun countInteractions(o: ControllerOutcome): Int =
        (if (o.spoken != null) 1 else 0)

    // ----------------------------------------------------------------------------------------
    // Deterministic pre-processing. Returns the event to hand to the controller, or null when
    // it was handled completely here.
    // ----------------------------------------------------------------------------------------
    private suspend fun preprocess(event: Event): Event? {
        val now = ctx.clock.now()
        return when (event) {
            is Event.Start -> {
                store.update { it.copy(goal = event.goal) }
                if (event.findLocation) {
                    // Handled completely here: the controller's own start sequence would ask or call.
                    startFindingLocation(now)
                    return null
                }
                if (event.callNow && policy.automaticCalls) {
                    // Call first: help is called before anything is asked. What happened is asked once there is
                    // no signal, nobody to call, or the call has ended (IncidentCoordinator.askWhatHappened).
                    store.update { it.copy(signalAvailable = ctx.signal.cellularAvailable()).withJournal(now, "agent", "call first: calling before asking what happened") }
                    callHelpNow(now)
                    if (store.current.activeCall == null) askWhatHappened(now)
                    runTool(ToolNames.GET_LOCATION)
                } else if (ctx.config.settings.explainFirst) {
                    // Ask first; look for a GPS fix quietly meanwhile. Nobody is called until the user
                    // has said what happened, or presses Call help (which always calls at once).
                    val q = "I'm here with you. Tell me what happened."
                    store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.DESCRIBE, q)).withJournal(now, "ask", q) }
                    ctx.speaker.speak(q); interactions++
                    runTool(ToolNames.GET_LOCATION)
                } else {
                    store.update { it.copy(described = true) }
                    speak("Okay, I'm with you. Let's get help.")
                    policy.cardFor("incident_start")?.let { runTool(ToolNames.SHOW_CARD, "card_id" to it) }
                }
                handleSignal(ctx.signal.cellularAvailable(), now)
                event
            }

            is Event.Button -> handleButton(event.kind, now)

            is Event.CancelRetries -> { cancelRetries(now, byUser = true); speak("Okay, I've stopped the automatic calls. Tap Call help whenever you want me to try again."); null }

            is Event.CallOutcome -> {
                applyOutcome(event.attemptId, event.result, event.etaMin, now)
                event
            }

            is Event.RetryDue -> { handleRetryDue(event.contactId, now); null }

            is Event.CallEnded -> { handleCallEnded(event, now); null }

            is Event.SignalChanged -> { handleSignal(event.available, now); null }

            is Event.GpsUpdate -> gpsUpdate(event, now)

            is Event.TimerFinished -> {
                val label = store.current.timers.firstOrNull { it.timerId == event.timerId }?.label ?: event.timerId
                store.update { s -> s.copy(timers = s.timers.map { t -> if (t.timerId == event.timerId) t.copy(finished = true) else t }).withJournal(now, "timer", "$label finished") }
                speak("Time check. It's been a little while. How are they doing? Tell me if anything changed.")
                event
            }

            is Event.UserSpeech -> interpretSpeech(event, now)

            is Event.UserPhoto -> { store.journal("photo", event.path); event }

            is Event.TopicChosen -> event

            is Event.GuideOpened -> {
                ctx.config.cards.topic(event.topicId)?.let { store.journal("guide", it.title) }
                null
            }

            is Event.HelperJoined -> {
                store.update { s ->
                    val existing = s.helpers.firstOrNull { it.id == event.helperId }
                    val h = existing?.copy(status = HelperStatus.ACTIVE, lastHeartbeat = now, name = event.name)
                        ?: Helper(event.helperId, event.name, now, now, HelperStatus.ACTIVE)
                    s.copy(helpers = s.helpers.filter { it.id != event.helperId } + h).withJournal(now, "helpers", "${event.name} joined")
                }
                event
            }

            is Event.HelperUpdate -> {
                // Only a helper who is still taking part can report, and only on their own task. A
                // task that is done stays done: a late or repeated reply cannot reopen it.
                val helper = store.current.helpers.firstOrNull { it.id == event.helperId }
                if (helper == null || helper.status == HelperStatus.LEFT) {
                    store.journal("helpers", "ignored a message from ${event.helperId}: not an active helper"); return null
                }
                store.update { s ->
                    var n = s.copy(helpers = s.helpers.map { if (it.id == event.helperId) it.copy(lastHeartbeat = now, status = HelperStatus.ACTIVE) else it })
                    if (event.taskId != null && n.tasks.any { it.id == event.taskId && it.assignee == event.helperId && it.status != TaskStatus.DONE }) {
                        // Helper confirmation is a legitimate completion source (invariant: user/helper only).
                        n = n.setTask(event.taskId, event.status, null, now, "helper:${event.helperId}")
                    }
                    n
                }
                event
            }

            is Event.HelperLeft -> {
                store.update { s ->
                    s.copy(
                        helpers = s.helpers.map { if (it.id == event.helperId) it.copy(status = HelperStatus.LEFT, lastHeartbeat = now) else it },
                        tasks = s.tasks.map { t ->
                            if (t.assignee == event.helperId && t.status != TaskStatus.DONE) t.copy(assignee = null, status = TaskStatus.PENDING, updatedAt = now, source = "helper_left") else t
                        },
                    ).withJournal(now, "helpers", "${event.helperId} left; tasks unassigned")
                }
                event
            }

            Event.Restored -> event
        }
    }

    private suspend fun handleButton(kind: ButtonKind, now: Long): Event? {
        val s = store.current
        return when (kind) {
            ButtonKind.REPEAT -> {
                val text = s.pendingQuestion?.text ?: s.lastSpoken ?: ctx.config.cards.card(s.activeCardId ?: "")?.text ?: "Nothing to repeat yet."
                ctx.speaker.speak(text)
                null
            }
            ButtonKind.DONE -> {
                val task = s.activeTask
                if (task != null) {
                    store.update { it.setTask(task.id, TaskStatus.DONE, null, now, "user") }
                    speak("Great, thank you.")
                    Event.Button(kind)
                } else {
                    speak("There's nothing to confirm right now."); null
                }
            }
            ButtonKind.NOT_DONE -> {
                val task = s.activeTask
                if (task != null) store.update { it.setTask(task.id, TaskStatus.PENDING, null, now, "user") }
                speak(if (task != null) "No problem. Tell me when it's done." else "Okay.")
                Event.Button(kind)
            }
            ButtonKind.SOMETHING_CHANGED -> {
                val q = "Okay, what changed? Tell me in your own words."
                store.update { it.copy(awaitingChangeDescription = true, pendingQuestion = PendingQuestion(QuestionKind.FREE_TEXT, q)).withJournal(now, "ask", q) }
                ctx.speaker.speak(q)
                null
            }
            ButtonKind.CALL_HELP -> {
                // An explicit call goes ahead without marking the incident as described.
                store.update { it.copy(pendingQuestion = it.pendingQuestion?.takeIf { q -> q.kind != QuestionKind.DESCRIBE }) }
                callHelpNow(now); null
            }
            ButtonKind.PREPARE_HANDOVER -> {
                runTool(ToolNames.BUILD_HANDOVER)
                runTool(ToolNames.SPEAK_HANDOVER)
                null
            }
            ButtonKind.RESPONDER_ARRIVED -> {
                store.update { it.copy(phase = IncidentPhase.RESPONDER_ARRIVED, pendingQuestion = null).withJournal(now, "phase", "responder arrived (user confirmed)") }
                runTool(ToolNames.BUILD_HANDOVER)
                runTool(ToolNames.SPEAK_HANDOVER)
                null
            }
            ButtonKind.HANDED_OVER, ButtonKind.END_INCIDENT -> {
                val handedOver = kind == ButtonKind.HANDED_OVER
                ctx.speaker.stop()
                cancelRetries(now, byUser = false)
                ctx.scheduler.cancelAll()
                if (ctx.helperHub.isRunning()) ctx.helperHub.stop()
                val phase = if (handedOver) IncidentPhase.HANDED_OVER else IncidentPhase.ENDED
                val record = if (handedOver) "handed over (user confirmed)" else "incident ended by user"
                store.update { it.copy(phase = phase, pendingQuestion = null).withJournal(now, "phase", record) }
                if (handedOver) speak("That's everything handed over. Thank you, you did well.")
                null
            }
            ButtonKind.CANCEL -> { cancelRetries(now, byUser = true); speak("Okay, I've stopped the automatic calls. Tap Call help whenever you want me to try again."); null }
        }
    }

    /** The Call-help button never depends on the LLM or on location. */
    /**
     * Call-first start. CALL_NOW dials before anything is asked: the dispatcher is the expert, and the
     * location card is read from GPS that was already warming up. FIND_LOCATION tells the user where
     * the phone is first; nobody is called until they press Call help or say what happened.
     */
    /** "Help me find where I am": read the location card (or ask what they can see); nobody is called until asked. */
    private suspend fun startFindingLocation(now: Long) {
        runTool(ToolNames.GET_LOCATION)
        handleSignal(ctx.signal.cellularAvailable(), now)
        store.journal("start", "find location first")
        val card = store.current.location.card
        val q = if (card != null) {
            "Here's where you are. ${card.text()} Check it against what you see. Tap Call help when you're ready, or tell me what happened."
        } else {
            "I'm still finding your position. Tell me anything you can see, like a shop, a mosque or a street sign. Tap Call help whenever you're ready."
        }
        store.update { it.copy(pendingQuestion = PendingQuestion(if (card != null) QuestionKind.DESCRIBE else QuestionKind.LOCATION, q)).withJournal(now, "ask", q) }
        ctx.speaker.speak(q); interactions++
    }

    suspend fun callHelpNow(now: Long) {
        val s = store.current
        if (s.activeCall != null) { runTool(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to s.activeCall!!.id); return }
        if (!s.signalAvailable) {
            // With automatic calls off nothing would call when the signal returns, so nothing is promised.
            if (!policy.automaticCalls) { speak("There's no signal right now. Tap Call help again once it's back."); return }
            store.update { it.copy(helpStatus = if (it.helpStatus == HelpStatus.CONFIRMED) it.helpStatus else HelpStatus.PENDING_NO_SIGNAL) }
            speak("There's no signal right now. I'll call the moment it's back."); return
        }
        if (s.helpStatus == HelpStatus.CONFIRMED) { speak("Help is already on the way. " + edu.aub.helpagent.core.agent.StatusAnswers.eta(s, ctx.config, now)); return }
        val contact = policy.nextContact(s, s.retry?.contactId)
        if (contact == null || !policy.canCall(s)) { speak(policy.noCallReason(s) ?: "I can't place a call right now."); return }
        val r = runTool(ToolNames.CALL_DEMO_CONTACT, "contact_id" to contact.id)
        val attemptId = (r?.output?.get("attempt_id") as? JsonPrimitive)?.content
        if (attemptId != null && r.ok) runTool(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to attemptId)
        // Refused before dialling (e.g. the number is no longer allowed): the tool said nothing yet.
        else if (r == null || !r.ok) speak(CallDemoContactTool.notPlaced(contact.name))
    }

    /**
     * A job meant for a bystander (e.g. guiding the responders in) is never left to the user to
     * notice: a free helper gets it at once; with nobody to give it to, the user is told once that
     * people nearby could do it. The same rule for every controller.
     */
    private suspend fun matchHelpers() {
        val s = store.current
        // Explain first: nothing else is asked of the user before they have said what happened.
        if (!s.described) return
        val task = HelperAdvice.waitingTask(s, ctx.config) ?: return
        val free = HelperAdvice.freeHelper(s)
        if (free != null) {
            if (runTool(ToolNames.ASSIGN_TASK, "helper_id" to free.id, "task_id" to task.id)?.ok == true) {
                speak("I've given ${free.name} a job: ${HelperAdvice.job(task)}. I'll tell you when it's done.")
            }
            return
        }
        if (task.id in s.helperOffers) return
        // Offered after the user has said what they were told on the call, not in the middle of it.
        if (s.pendingQuestion?.kind == QuestionKind.DISPATCH_INSTRUCTIONS) return
        store.update { it.copy(helperOffers = it.helperOffers + task.id) }
        speak(
            if (s.helperSession == null) "Are there people near you? One of them could ${HelperAdvice.job(task)}. Tap \"Show the code\" and let them scan it; I'll text them the job."
            else "The next person who scans the code will get this job: ${HelperAdvice.job(task)}."
        )
    }

    /**
     * A better GPS position during the incident: kept, silently. A place the user named stays the
     * position until GPS is precise (30 m or better); what the user said about the place is always kept.
     */
    private fun gpsUpdate(e: Event.GpsUpdate, now: Long): Event? {
        val s = store.current
        if (s.phase.isClosed) return null
        val loc = s.location
        if (loc.status == LocationStatus.AMBIGUOUS) return null
        if (loc.status in setOf(LocationStatus.RESOLVED, LocationStatus.USER_REPORTED) && e.accuracyM > 30) return null
        val moved = if (loc.lat != null && loc.lng != null) edu.aub.helpagent.core.location.PlaceTalk.distanceAndDirection(loc.lat, loc.lng, e.lat, e.lng).first else Int.MAX_VALUE
        val better = loc.status != LocationStatus.GPS_FIX || loc.accuracyM == null || e.accuracyM < loc.accuracyM * 0.8 - 2 || moved > maxOf(50.0, e.accuracyM)
        if (!better) return null
        val wasUnknown = loc.status == LocationStatus.UNKNOWN
        store.update {
            it.copy(location = it.location.copy(status = LocationStatus.GPS_FIX, lat = e.lat, lng = e.lng, accuracyM = e.accuracyM, fixAgeS = 0, candidates = emptyList(),
                card = ctx.locationCard(e.lat, e.lng, e.accuracyM)))
                .withJournal(now, "location", "GPS ±${e.accuracyM.toInt()} m")
        }
        // The user was being asked where they are because there was no GPS at all: GPS has answered.
        if (wasUnknown && s.pendingQuestion?.kind == QuestionKind.LOCATION && e.accuracyM <= 100) {
            store.update { it.copy(pendingQuestion = null) }
            speak("I've got your position from GPS.")
            return e
        }
        return null
    }

    /** GPS is off by more than 50 m: ask once for a shop, building or street nearby, so the responders find the exact spot. */
    private fun askPlaceDetail() {
        val s = store.current
        val acc = s.location.accuracyM ?: return
        // Asked once the person described what happened, or once help is confirmed (after the call and the
        // instructions): either way the responders are about to need the exact spot.
        if (!(s.described || s.helpStatus == HelpStatus.CONFIRMED) || s.phase != IncidentPhase.ACTIVE || s.placeDetailAsked || s.location.userNote != null || s.pendingQuestion != null) return
        if (s.location.status != LocationStatus.GPS_FIX || acc <= 50) return
        // Not right after "I can only help with a medical emergency": that answer must be the last thing heard.
        if (s.lastSpoken == edu.aub.helpagent.core.agent.GuidedAgent.OFF_TOPIC) return
        val ask = "Your GPS is only accurate to about ${(acc.toInt() / 10) * 10} metres. Tell me something nearby, like a shop, a building or a street, so the responders find you."
        // Journalled once, as a question: speak() would add it again as "say", and the chat showed it twice.
        store.update { it.copy(placeDetailAsked = true, lastSpoken = ask, pendingQuestion = PendingQuestion(QuestionKind.LOCATION, ask)).withJournal(ctx.clock.now(), "ask", ask) }
        ctx.speaker.speak(ask); interactions++
    }

    private fun applyOutcome(attemptId: String, result: AttemptResult, etaRaw: Int?, now: Long, lead: String = "") {
        // A result can only be given once, to a call that is still open. Late, repeated or unknown
        // events must never change what is already recorded (e.g. undo a confirmation).
        val open = store.current.contactAttempts.any { it.id == attemptId && it.isActive }
        if (!open) { store.journal("outcome", "ignored a result for a call that is not open ($attemptId)"); return }
        val etaMin = etaRaw?.takeIf { result == AttemptResult.ACCEPTED && it in 1..600 }
        val effect = policy.applyOutcome(store.current, attemptId, result, etaMin, now)
        var s = effect.state.copy(pendingQuestion = if (effect.state.pendingQuestion?.kind == QuestionKind.CALL_OUTCOME) null else effect.state.pendingQuestion)
        if (effect.cancelRetries) { ctx.scheduler.cancelRetry(); s = s.copy(retry = null) }
        if (effect.scheduleRetry) {
            val contact = policy.nextContact(s)
            if (contact != null) {
                val due = now + policy.policy.retry.afterS * 1000L
                ctx.scheduler.scheduleRetry(due, contact.id)
                s = s.copy(retry = RetryPlan(due, contact.id))
            }
        }
        val contactName = ctx.config.directory.contacts.firstOrNull { c -> c.id == s.contactAttempts.firstOrNull { it.id == attemptId }?.contactId }?.name ?: "the contact"
        s = s.withJournal(now, "outcome", "$contactName: ${result.name}" + (etaMin?.let { ", ETA $it min" } ?: ""))
        store.update { s }
        when (result) {
            AttemptResult.ACCEPTED -> {
                speak("Good, help is confirmed. " + (etaMin?.let { "They said about $it minutes." } ?: "They didn't give a time."))
                policy.cardFor("help_confirmed")?.let { kotlinx.coroutines.runBlocking { runTool(ToolNames.SHOW_CARD, "card_id" to it) } }
            }
            AttemptResult.NO_ANSWER -> speak(lead.ifEmpty { "Okay, no answer. " } + retryMessage(s))
            AttemptResult.UNSURE -> speak("Okay, we're not sure about that one. " + retryMessage(s))
            AttemptResult.REACHED_NOT_CONFIRMED -> speak("Okay, they answered but didn't confirm help. " + retryMessage(s))
            AttemptResult.INITIATED -> Unit
        }
        // Somebody answered: they may have told the user what to do. Asked, so it can be repeated back clearly.
        // Their instructions come first; the app's own held steps wait until the user says there were none.
        val answered = result == AttemptResult.ACCEPTED || result == AttemptResult.REACHED_NOT_CONFIRMED ||
            (result == AttemptResult.UNSURE && store.current.contactAttempts.firstOrNull { it.id == attemptId }?.let { (it.connectedS ?: 0) > 0 } == true)
        if (answered && store.current.pendingQuestion == null && store.current.phase == IncidentPhase.ACTIVE) {
            val ask = "Did they give you any instructions? If they did, tell me what they said."
            store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.DISPATCH_INSTRUCTIONS, ask, listOf("Yes", "No"))) }
            speak(ask)
        } else {
            // Nobody answered (or nobody to ask): the held steps follow the result.
            speakHeldSteps(now)
            // Called before anything was said: now is the time to ask, while the retry waits.
            if (result != AttemptResult.ACCEPTED || store.current.pendingQuestion == null) askWhatHappened(now)
        }
    }

    /** After a call placed before anything was described: "Tell me what happened", so the steps can start. */
    private fun askWhatHappened(now: Long) {
        val s = store.current
        if (s.described || s.phase != IncidentPhase.ACTIVE || s.pendingQuestion != null || s.activeCall != null) return
        val q = "Tell me what happened, and I'll guide you."
        store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.DESCRIBE, q)).withJournal(now, "ask", q) }
        speak(q)
    }

    /** Repeats what the person on the call said as numbered steps, and opens the illustrated guide that shows how. */
    private fun giveInstructions(text: String, now: Long) {
        val steps = DispatcherInstructions.steps(text)
        val guide = DispatcherInstructions.topics(text, ctx.config.cards.guidance)
            .firstNotNullOfOrNull { id -> ctx.config.cards.topic(id)?.takeIf { it.steps.isNotEmpty() } }
        val words = listOf("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten")
        val list = if (steps.size == 1) "They told you to: ${steps[0]}."
            else "Here is what they told you to do. " + steps.mapIndexed { i, st -> "${words.getOrElse(i) { "${i + 1}" }}: $st." }.joinToString(" ")
        val show = guide?.let { " I'm opening the ${it.title.lowercase()} steps with pictures so you can see how. If anything is different, do what they told you." } ?: ""
        store.update {
            it.copy(
                pendingQuestion = null,
                dispatcherInstructions = it.dispatcherInstructions + steps,
                guideRequest = guide?.let { g -> edu.aub.helpagent.core.model.GuideRequest(g.id, now) } ?: it.guideRequest,
                // Their instructions replace the app's general steps, which stay on screen as tiles.
                deferredSpeech = null,
            ).withJournal(now, "dispatcher", "instructions: " + steps.joinToString("; ") + (guide?.let { g -> " (guide: ${g.id})" } ?: ""))
        }
        speak(list + show)
    }

    /**
     * The phone saw the call end. Its duration is recorded; a call the phone's log shows was never
     * connected is NO_ANSWER without asking. An answered call still needs the user: only they
     * know whether help was promised.
     */
    private fun handleCallEnded(event: Event.CallEnded, now: Long) {
        val attempt = store.current.contactAttempts.firstOrNull { it.id == event.attemptId } ?: return
        val name = ctx.config.directory.contacts.firstOrNull { it.id == attempt.contactId }?.name?.removeSuffix(" (demo)") ?: "the contact"
        val total = edu.aub.helpagent.core.agent.StatusAnswers.duration(event.totalS)
        store.update { s ->
            s.copy(contactAttempts = s.contactAttempts.map { if (it.id == event.attemptId) it.copy(totalS = event.totalS, connectedS = event.connectedS) else it })
                .withJournal(now, "call", "call to $name ended after $total" + when {
                    event.connectedS == null -> ""
                    event.connectedS == 0 -> "; not answered (phone log)"
                    else -> "; answered, connected ${edu.aub.helpagent.core.agent.StatusAnswers.duration(event.connectedS)} (phone log)"
                })
        }
        if (!attempt.isActive || store.current.phase != IncidentPhase.ACTIVE) return
        ctx.speaker.stop()
        // Call first: the steps held back while this call was placed come before its result when nobody
        // answered. After an answered call they wait: the person on the line may have said what to do.
        if (event.connectedS == 0) speakHeldSteps(now)
        when {
            event.connectedS == 0 -> {
                applyOutcome(event.attemptId, AttemptResult.NO_ANSWER, null, now, lead = "Nobody picked up at $name. It rang for $total. ")
            }
            event.connectedS != null -> {
                val q = "$name picked up, and you were on the line for ${edu.aub.helpagent.core.agent.StatusAnswers.duration(event.connectedS)}. Did they confirm that help is coming?"
                store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.CALL_OUTCOME, q, listOf("Accepted", "Reached, not confirmed", "Not sure"))).withJournal(now, "ask", q) }
                ctx.speaker.speak(q)
                interactions++
            }
            else -> {
                val options = RequestCallOutcomeTool.OUTCOME_OPTIONS
                val existing = store.current.pendingQuestion?.takeIf { it.kind == QuestionKind.CALL_OUTCOME && it.options == options }
                val question = existing ?: PendingQuestion(QuestionKind.CALL_OUTCOME, "How did the call to $name go?", options)
                if (existing == null) {
                    store.update { it.copy(pendingQuestion = question).withJournal(now, "ask", question.text) }
                }
                ctx.speaker.speak("That call lasted $total. ${question.text}")
                interactions++
            }
        }
        // A model suggestion asked while the phone was ringing was held with everything else. It is asked
        // again only when nobody answered: after an answered call the open question is the call result, and
        // a "yes" must never be read as two different answers.
        store.current.pendingQuestion?.takeIf { it.kind == QuestionKind.TOPIC_CONFIRM }?.let { ctx.speaker.speak(it.text) }
    }

    private fun speakHeldSteps(now: Long) {
        val text = store.current.deferredSpeech ?: return
        store.update { it.copy(deferredSpeech = null, lastSpoken = text).withJournal(now, "say", text) }
        ctx.speaker.speak(text)
    }

    private fun retryMessage(s: edu.aub.helpagent.core.model.IncidentState): String {
        val r = s.retry
        return if (r != null) {
            val name = ctx.config.directory.contacts.firstOrNull { it.id == r.contactId }?.name ?: "next contact"
            "I'll try ${name.removeSuffix(" (demo)")} in about ${(((r.dueAt - ctx.clock.now()) / 1000 + 4) / 5 * 5).coerceAtLeast(5)} seconds."
        } else policy.noCallReason(s) ?: when (val d = policy.retryEligibility(s)) {
            is PolicyEngine.RetryDecision.NotEligible -> "I won't call again by myself, because ${d.reason}. Tap Call help if you want me to try."
            PolicyEngine.RetryDecision.Eligible -> "Tap Call help if you want me to try again."
        }
    }

    private suspend fun handleRetryDue(contactId: String?, now: Long) {
        val s = store.current
        store.update { it.copy(retry = null) }
        when (val d = policy.retryEligibility(store.current)) {
            is PolicyEngine.RetryDecision.NotEligible -> {
                if (!s.signalAvailable && policy.automaticCalls) {
                    store.update { it.copy(helpStatus = if (it.helpStatus == HelpStatus.CONFIRMED) it.helpStatus else HelpStatus.PENDING_NO_SIGNAL, retry = RetryPlan(now, contactId)) }
                    speak("There's no signal right now. I'll try again the moment it's back.")
                } else {
                    store.journal("retry", "retry skipped: ${d.reason}")
                }
            }
            PolicyEngine.RetryDecision.Eligible -> {
                val contact = policy.nextContact(store.current, contactId) ?: return
                store.journal("retry", "trying ${contact.name} again")
                val r = runTool(ToolNames.CALL_DEMO_CONTACT, "contact_id" to contact.id)
                val attemptId = (r?.output?.get("attempt_id") as? JsonPrimitive)?.content
                if (attemptId != null && r.ok) runTool(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to attemptId)
            }
        }
    }

    // Once help is confirmed no call will follow, so a signal change must not promise one.
    private fun canReactToSignal(state: IncidentState): Boolean =
        state.phase == IncidentPhase.ACTIVE && !state.retryCancelledByUser && state.helpStatus != HelpStatus.CONFIRMED &&
            policy.automaticCalls && !policy.limitReached(state) &&
            (state.described || (state.hasStarted && state.helpStatus == HelpStatus.PENDING_NO_SIGNAL))

    private suspend fun handleSignal(available: Boolean, now: Long) {
        val before = store.current
        // Android can report the same state twice; saying "no signal" twice helps nobody.
        if (available == before.signalAvailable) return
        val reacts = canReactToSignal(before)
        store.update {
            val status = if (available && !reacts && it.phase == IncidentPhase.ACTIVE && it.helpStatus == HelpStatus.PENDING_NO_SIGNAL) {
                if (it.contactAttempts.isEmpty()) HelpStatus.NOT_STARTED else HelpStatus.ATTEMPTING
            } else {
                it.helpStatus
            }
            it.copy(signalAvailable = available, helpStatus = status)
        }
        if (!reacts) return
        if (!available) {
            handleSignalLoss(now)
        } else {
            store.journal("signal", "signal back")
            // The "No signal" step no longer applies; go back to the standing instruction.
            if (store.current.activeCardId == policy.cardFor("no_signal")) {
                (policy.cardFor("after_task_done") ?: policy.cardFor("incident_start"))?.let { runTool(ToolNames.SHOW_CARD, "card_id" to it) }
            }
            val s = store.current
            val wantsRetry = s.helpStatus == HelpStatus.PENDING_NO_SIGNAL || (before.retry != null && s.helpStatus != HelpStatus.CONFIRMED)
            if (wantsRetry && policy.retryEligibility(s) is PolicyEngine.RetryDecision.Eligible) {
                store.update { it.copy(helpStatus = HelpStatus.ATTEMPTING) }
                speak("The signal is back.")
                handleRetryDue(s.retry?.contactId, now)
            }
        }
    }

    private suspend fun handleSignalLoss(now: Long) {
        ctx.scheduler.cancelRetry()
        store.update { s ->
            val waitingForSignal = s.helpStatus in setOf(HelpStatus.ATTEMPTING, HelpStatus.NOT_STARTED) && s.activeCall == null
            s.copy(helpStatus = if (waitingForSignal) HelpStatus.PENDING_NO_SIGNAL else s.helpStatus)
                .withJournal(now, "signal", "signal lost")
        }
        policy.cardFor("no_signal")?.let { runTool(ToolNames.SHOW_CARD, "card_id" to it) }
    }

    private fun cancelRetries(now: Long, byUser: Boolean) {
        ctx.scheduler.cancelRetry()
        store.update { it.copy(retry = null, retryCancelledByUser = byUser || it.retryCancelledByUser).withJournal(now, "retry", if (byUser) "retries cancelled by user" else "retries cancelled") }
    }

    /**
     * Deterministic interpretation of speech while a structured question is open. Anything we
     * cannot map with confidence goes to the controller untouched.
     */
    private suspend fun interpretSpeech(event: Event.UserSpeech, now: Long): Event? {
        val s = store.current
        val text = event.text.trim().take(MAX_SPEECH_CHARS)
        // Nothing was said (an empty recognition result, stray punctuation): not an event at all.
        if (text.none { it.isLetterOrDigit() }) return null
        // What is handed on is the cleaned sentence, so nothing downstream stores an oversized one.
        val said = Event.UserSpeech(text)
        val lower = text.lowercase()
        val q = s.pendingQuestion
        if (UNRELATED_CHAT_REQUEST.containsMatchIn(lower) &&
            edu.aub.helpagent.core.guidance.GuidanceMatcher.match(text, ctx.config.cards.guidance).isEmpty()
        ) {
            val next = q?.text ?: "Tell me what happened to the person."
            speak("I can help with the incident. $next")
            return null
        }
        // "Are the responders with you now?" Arrival is only ever confirmed by the user.
        if (q?.kind == QuestionKind.RESPONDER_CONFIRM) {
            store.update { it.copy(pendingQuestion = null) }
            val w = lower.trim(' ', '.', '!')
            return when {
                SpeechParsers.isYes(w) -> handleButton(ButtonKind.RESPONDER_ARRIVED, now)
                SpeechParsers.isNo(w) -> {
                    speak("Okay. Tap Responders are here when they arrive.")
                    // A call result was still being asked: ask it again.
                    store.current.activeCall?.let { runTool(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to it.id) }
                    null
                }
                else -> interpretSpeech(event, now)
            }
        }
        // "Did they give you any instructions?" A no, a bare yes (then: what did they say?), the instructions, or
        // something else: a question is answered with the question left open; a new sign ("he's bleeding") closes
        // the question and is handled as usual, so a report is never mistaken for an instruction.
        if (q?.kind == QuestionKind.DISPATCH_INSTRUCTIONS) {
            val w = lower.trim(' ', '.', '!', ',')
            when {
                DispatcherInstructions.isNone(w) -> {
                    store.update { it.copy(pendingQuestion = null).withJournal(now, "dispatcher", "no instructions given") }
                    // No instructions from the call: now the app's own steps, held since the call started.
                    when {
                        store.current.deferredSpeech != null -> speakHeldSteps(now)
                        // Called before anything was said: ask now.
                        !store.current.described -> askWhatHappened(now)
                        else -> speak("Okay.")
                    }
                }
                DispatcherInstructions.isYesOnly(w) -> {
                    val ask = "What did they tell you to do?"
                    store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.DISPATCH_INSTRUCTIONS, ask, listOf("No"))) }
                    speak(ask)
                }
                edu.aub.helpagent.core.agent.StatusAnswers.isQuestionLike(text) -> return said
                DispatcherInstructions.looksLikeInstructions(text) -> giveInstructions(text, now)
                SpeechParsers.isHedgedConfirmation(text) -> speak(StatusAnswers.eta(s, ctx.config, now) + " " + q.text)
                else -> {
                    store.update { it.copy(pendingQuestion = null).withJournal(now, "dispatcher", "no instructions reported") }
                    speakHeldSteps(now)
                    return interpretSpeech(said, now)
                }
            }
            return null
        }
        // "The ambulance is here": asked, never assumed.
        if (s.phase == IncidentPhase.ACTIVE && s.described && SpeechParsers.respondersHere(lower)) {
            val ask = "Are the responders with you now?"
            store.update { it.copy(pendingQuestion = PendingQuestion(QuestionKind.RESPONDER_CONFIRM, ask, listOf("Yes", "No"))).withJournal(now, "ask", ask) }
            speak(ask)
            return null
        }
        // "Call 112", "call an ambulance": a request to call, not a description of what happened. The app
        // never dials an emergency number; it says so and calls the help contacts, like the Call help button.
        if (SpeechParsers.asksToCall(lower) && !edu.aub.helpagent.core.agent.StatusAnswers.isQuestion(text) && q?.kind != QuestionKind.CALL_OUTCOME) {
            store.journal("ask", "user asked to call: $text")
            if (SpeechParsers.namesEmergencyNumber(lower)) speak("I can't dial emergency numbers from this app. I'll call your help contacts instead.")
            callHelpNow(now)
            if (!store.current.described && store.current.activeCall == null) speak("Tell me what happened.")
            return null
        }
        // Before anything is described, a question with nothing about the person in it ("how long will
        // they take?", "what is the weather?") is answered, and the user is asked again what happened.
        // It is not kept as the report, and nobody is called on it.
        if (!s.described && (q == null || q.kind == QuestionKind.DESCRIBE) && edu.aub.helpagent.core.agent.StatusAnswers.isQuestionLike(text) &&
            edu.aub.helpagent.core.guidance.GuidanceMatcher.match(text, ctx.config.cards.guidance).isEmpty()) {
            store.journal("agent", "question before a description: $text")
            val answer = if (edu.aub.helpagent.core.agent.StatusAnswers.isQuestion(text)) edu.aub.helpagent.core.agent.StatusAnswers.answer(text, s, ctx.config, now) + " "
                else "I'm here for the emergency. "
            speak(answer + "Tell me what happened to the person.")
            return null
        }
        // The first thing the user says about the incident is kept as the initial report.
        if (!s.described && (q == null || q.kind == QuestionKind.DESCRIBE)) {
            store.update {
                it.copy(
                    described = true,
                    pendingQuestion = it.pendingQuestion?.takeIf { p -> p.kind != QuestionKind.DESCRIBE },
                    observations = it.observations + Observation(ctx.ids.next("obs"), text, "report", text, ObservationSource.USER, confirmed = false, timestamp = now),
                ).withJournal(now, "observation", "what happened: $text")
            }
            return said
        }
        if (q?.kind == QuestionKind.CALL_OUTCOME) {
            val attempt = s.activeCall
            // After a call the phone knows was answered, the question is yes/no: "did they confirm?".
            val yesNo = if (attempt?.answered == true) lower.trim(' ', '.', '!').let { w ->
                when (w) { "yes", "yeah", "yep", "they did", "yes they did" -> AttemptResult.ACCEPTED; "no", "nope", "they didn't", "no they didn't" -> AttemptResult.REACHED_NOT_CONFIRMED
                    else -> if (SpeechParsers.isLeadingYes(lower)) AttemptResult.ACCEPTED else null }
            } else null
            val outcome = yesNo ?: SpeechParsers.outcome(lower)
            if (attempt != null && outcome != null) {
                val eta = if (outcome == AttemptResult.ACCEPTED) SpeechParsers.etaMinutes(lower) else null
                applyOutcome(attempt.id, outcome, eta, now)
                return Event.CallOutcome(attempt.id, outcome, eta)
            }
            // Not a call result, but it may be something that matters more: a first-aid sign or a
            // question. Hand it on instead of answering "I didn't get that"; the question stays open.
            if (edu.aub.helpagent.core.guidance.GuidanceMatcher.match(text, ctx.config.cards.guidance).isNotEmpty() ||
                edu.aub.helpagent.core.agent.StatusAnswers.isQuestionLike(text) ||
                edu.aub.helpagent.core.location.PlaceTalk.note(text) != null) return said
            // Could not map: re-ask once with the four options, stay deterministic.
            ctx.speaker.speak("Sorry, I didn't get that. Did nobody answer, did they accept, or did they answer without confirming?")
            store.journal("ask", "re-asked call outcome")
            return null
        }
        if (q?.kind == QuestionKind.PLACE_CLARIFY && s.location.candidates.isNotEmpty()) {
            val candidates = s.location.candidates.mapNotNull { id -> ctx.config.landmarks.landmarks.firstOrNull { it.id == id } }
            // Tokens that identify exactly one candidate (area words + aliases), e.g. "lau", "aub", "manara".
            fun tokens(c: edu.aub.helpagent.core.data.Landmark) =
                (c.area.split(Regex("\\W+")) + c.aliases.flatMap { it.split(Regex("\\W+")) }).map { it.lowercase() }.filter { it.length >= 3 }.toSet()
            val all = candidates.map { tokens(it) }
            val said = lower.split(Regex("\\W+")).toSet()
            val scored = candidates.mapIndexed { i, c ->
                val distinctive = all[i] - all.filterIndexed { j, _ -> j != i }.flatten().toSet()
                c to distinctive.count { it in said }
            }
            val best = scored.maxOfOrNull { it.second } ?: 0
            val pick = scored.filter { it.second == best && best > 0 }.let { if (it.size == 1) it.first().first else null }
                ?: Regex("(first|second|third|1|2|3)").find(lower)?.value?.let { w ->
                    val idx = when (w) { "first", "1" -> 0; "second", "2" -> 1; else -> 2 }
                    candidates.getOrNull(idx)
                }
            if (pick != null) {
                store.update { st ->
                    st.copy(
                        location = edu.aub.helpagent.core.model.Location(edu.aub.helpagent.core.model.LocationStatus.RESOLVED, pick.lat, pick.lng, null, null, pick.id, pick.name),
                        pendingQuestion = null,
                        observations = st.observations + Observation(ctx.ids.next("obs"), "user clarified location: ${pick.name} (${pick.area})", "location", pick.name, ObservationSource.USER, confirmed = true, timestamp = now),
                    ).withJournal(now, "location", "clarified -> ${pick.name}")
                }
                speak("Got it, ${pick.name} in ${pick.area}.")
                return Event.UserSpeech(text) // controller continues (e.g. find contacts)
            }
        }
        if (s.awaitingChangeDescription) {
            store.update {
                it.copy(
                    awaitingChangeDescription = false,
                    pendingQuestion = if (it.pendingQuestion?.kind == QuestionKind.FREE_TEXT) null else it.pendingQuestion,
                    observations = it.observations + Observation(ctx.ids.next("obs"), "change: $text", "change", text, ObservationSource.USER, confirmed = false, timestamp = now),
                ).withJournal(now, "observation", "change reported: $text")
            }
            // A change to something life-threatening ("now she is not breathing"): the steps come first, at once.
            val urgent = edu.aub.helpagent.core.guidance.GuidanceMatcher.match(text, ctx.config.cards.guidance).any { it.urgent }
            if (!urgent) speak("Okay, I've noted that change. I'll include it for the responders.")
        }
        // Handover voice commands while a handover is loaded.
        if (handover.reader.report != null && s.phase != IncidentPhase.ACTIVE) {
            handover.reader.handleCommand(lower)?.let { return null }
            if (lower.startsWith("correct") || lower.startsWith("correction") || lower.startsWith("actually")) {
                store.update {
                    it.copy(observations = it.observations + Observation(ctx.ids.next("obs"), "correction: $text", "correction", text, ObservationSource.USER, confirmed = true, timestamp = now))
                        .withJournal(now, "handover", "user correction: $text")
                }
                val current = handover.reader.currentSection?.id
                handover.reader.correct(handover.rebuild(ctx), current)
                speak("Noted. " + (handover.reader.speakNext() ?: ""))
                return null
            }
        }
        return said
    }

    /** "10 minutes", "ten min", "about fifteen minutes" -> minutes; null when nothing was said. */
    private fun speak(text: String) {
        ctx.speaker.speak(text)
        store.update { it.copy(lastSpoken = text).withJournal(ctx.clock.now(), "say", text) }
        interactions++
    }

    private suspend fun runTool(name: String, vararg args: Pair<String, String>) = executor.run(
        ToolCall(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })
    )
}

/** Longer than anyone says in one breath; protects the record and the model prompt. */
private const val MAX_SPEECH_CHARS = 500

// Recognize clear requests for unrelated generated content before storing the text as an incident report.
private val UNRELATED_CHAT_REQUEST = Regex(
    """^(?:(?:please|can you|could you|would you)\s+)*(?:tell|write|give|show|make|generate|create)\s+(?:(?:me|us)\s+)?(?:(?:a|an|the|some)\s+)?(?:[\p{L}][\p{L}\p{M}'’-]*\s+){0,3}(?:jokes?|recipes?|poems?|songs?|short stories)\b""",
)
