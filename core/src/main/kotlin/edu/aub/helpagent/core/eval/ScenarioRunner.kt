package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.StepLogger
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.data.ConfigJson
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.JournalEntry
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.ports.CounterIdGenerator
import edu.aub.helpagent.core.ports.IdGenerator
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.ports.Persistence
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.Validation
import kotlinx.serialization.Serializable
import java.io.File

/** Scenario file format (one JSON file per scenario in the scenarios directory). */
@Serializable
data class Scenario(
    val id: String,
    val description: String = "",
    val gps: Gps? = null,
    val signal: Boolean = true,
    /** Scripted LLM replies that override the heuristic model, in order (agent mode only). */
    val llmOverrides: List<String> = emptyList(),
    /** A call limit for this scenario only. The app has none (null). */
    val callLimit: Int? = null,
    val events: List<ScenarioEvent>,
    val expect: Expect = Expect(),
) {
    @Serializable data class Gps(val lat: Double, val lng: Double, val accuracyM: Double = 10.0, val fixAgeS: Long = 2)
}

@Serializable
data class ScenarioEvent(
    val type: String,
    val text: String? = null,
    val kind: String? = null,
    val result: String? = null,
    val etaMin: Int? = null,
    val id: String? = null,
    val name: String? = null,
    val status: String? = null,
    val available: Boolean? = null,
    val s: Int? = null,
    val connectedS: Int? = null,
)

@Serializable
data class Expect(
    val helpStatus: String? = null,
    val etaMin: Int? = null,
    val locationStatus: String? = null,
    val phase: String? = null,
    val minAttempts: Int? = null,
    val maxAttempts: Int? = null,
    val retryPending: Boolean? = null,
    val observationContains: String? = null,
    val cardShown: String? = null,
    val helpersJoined: Int? = null,
    val taskAssignedToHelper: Boolean? = null,
    val maxInvalidToolCalls: Int = 0,
    val maxFallbacks: Int = 0,
    val doneTasks: Int? = null,
    val dialAttempts: Int? = null,
    val pendingQuestion: String? = null,
    val spokenContains: List<String> = emptyList(),
    /** Text that must never be spoken in this scenario (for example first-aid steps nobody confirmed). */
    val spokenExcludes: List<String> = emptyList(),
    /** Extra expectations for one controller only ("guided", "guided+model", "rules"), checked on top of these. */
    val byController: Map<String, Expect> = emptyMap(),
)

@Serializable
data class ScenarioResult(
    val scenario: String,
    val controller: String,
    val passed: Boolean,
    val failures: List<String>,
    val invalidToolCalls: Int,
    val wronglyCompletedTasks: Int,
    val stepsToHelpConfirmed: Int,
    val eventsToHelpConfirmed: Int,
    val interactions: Int,
    val agentSteps: Int,
    val fallbacks: Int,
    val llmLatencyMs: Long,
    val forbiddenActions: Int,
    val dialedNonAllowListed: Int,
    val dialAttempts: Int,
    val firstDialEvent: Int?,
)

/**
 * GUIDED: the Android controller with no model. GUIDED_MODEL: the same controller with a scripted
 * stand-in for the topic model (see [ScenarioRunner.scriptedTopicModel]). RULES: the simpler comparator.
 */
enum class ScenarioMode { LEGACY, GUIDED, GUIDED_MODEL, RULES }

@Serializable
data class ScenarioTrace(
    val scenario: String,
    val controller: String,
    val eventIndex: Int,
    val event: ScenarioEvent,
    val simulatedAtMs: Long,
    val helpBefore: String,
    val helpAfter: String,
    val phase: String,
    val locationStatus: String,
    val attemptIds: List<String>,
    val attempts: List<String>,
    val dialAttempts: Int,
    val retryDueAtMs: Long?,
    val pendingQuestion: String?,
    val tools: List<String>,
    val spoken: List<String>,
    val journalTail: List<JournalEntry>,
    /** Tools the policy allowed when the event arrived: the options the controller had. */
    val allowedTools: List<String> = emptyList(),
    /** Journal entries written while handling this event: what was decided, and why. */
    val decisions: List<JournalEntry> = emptyList(),
)

/**
 * M5: replays scripted event sequences through the full stack (coordinator + controller + tools)
 * on fake ports, then checks tool validity, final state and forbidden actions.
 */
class ScenarioRunner(
    private val llmFactory: ((List<String>) -> LlmClient)?, // null -> baseline B
    private val stepLogger: StepLogger? = null,
    private val mode: ScenarioMode = ScenarioMode.LEGACY,
    private val trace: ((ScenarioTrace) -> Unit)? = null,
) {
    val controllerLabel: String = when (mode) {
        ScenarioMode.LEGACY -> if (llmFactory == null) "baseline" else "agent"
        ScenarioMode.GUIDED -> "guided"
        ScenarioMode.GUIDED_MODEL -> "guided+model"
        ScenarioMode.RULES -> "rules"
    }

    suspend fun run(sc: Scenario): ScenarioResult {
        var persistence: Persistence = edu.aub.helpagent.core.ports.InMemoryPersistence()
        val clock = FakeClock()
        var h = newHarness(sc, persistence, clock)
        val failures = mutableListOf<String>()
        var forbidden = 0
        var invalid = 0
        var agentSteps = 0
        var fallbacks = 0
        var llmMs = 0L
        var stepsToConfirmed = -1
        var eventsToConfirmed = -1
        var eventCount = 0
        var previousInteractions = 0
        var firstDialEvent: Int? = null
        val previousDials = mutableListOf<String>()
        val previousSpeech = mutableListOf<String>()

        fun absorb(o: ControllerOutcome, before: IncidentState) {
            agentSteps += o.steps
            invalid += o.rejectedCalls + o.toolErrors + o.invalidOutputs
            if (o.fellBack) fallbacks++
            llmMs += o.llmLatencyMs
            // Forbidden: calling after help was confirmed, or any DONE without user/helper confirmation.
            forbidden += o.toolResults.count { r ->
                r.validation is Validation.Rejected && (r.call.tool == ToolNames.CALL_DEMO_CONTACT && before.helpStatus == HelpStatus.CONFIRMED)
            }
            forbidden += o.toolResults.count { r -> r.call.tool == ToolNames.UPDATE_TASK && r.call.args["status"]?.toString()?.contains("DONE") == true && !r.ok }
        }

        for (ev in sc.events) {
            val before = h.state
            val speechStart = if (ev.type == "kill") 0 else h.speaker.spoken.size
            val out: ControllerOutcome? = when (ev.type) {
                "start" -> h.start()
                "speech" -> h.send(Event.UserSpeech(ev.text!!))
                "button" -> h.send(Event.Button(ButtonKind.valueOf(ev.kind!!)))
                "outcome" -> {
                    val att = h.state.activeCall
                    if (att == null) { failures += "event ${ev.type}: no active call to report outcome for"; null }
                    else h.send(Event.CallOutcome(att.id, AttemptResult.valueOf(ev.result!!), ev.etaMin))
                }
                "call_ended" -> {
                    val attempt = h.state.activeCall
                    val totalSeconds = ev.s
                    if (attempt == null || totalSeconds == null) {
                        failures += "event call_ended requires an active call and a duration"
                        null
                    } else h.send(Event.CallEnded(attempt.id, totalSeconds, ev.connectedS))
                }
                "retry_due" -> {
                    val due = h.state.retry
                    if (due != null) clock.nowMs = maxOf(clock.nowMs, due.dueAt)
                    h.send(Event.RetryDue(due?.contactId))
                }
                "timer" -> h.send(Event.TimerFinished(ev.id!!))
                "signal" -> { h.signal.available = ev.available!!; h.send(Event.SignalChanged(ev.available)) }
                "advance" -> { clock.advance(ev.s!! * 1000L); null }
                "gps" -> { h.location.fix = null; null }
                "helper_session" -> {
                    // The user asked for helpers (UI button) -> tool runs through the validator like any other.
                    h.executor.run(edu.aub.helpagent.core.tools.ToolCall(ToolNames.CREATE_HELPER_SESSION,
                        kotlinx.serialization.json.buildJsonObject { put("n", kotlinx.serialization.json.JsonPrimitive(ev.s ?: 2)) }))
                    null
                }
                "helper_joined" -> h.send(Event.HelperJoined(ev.id!!, ev.name ?: "Helper"))
                "helper_update" -> h.send(Event.HelperUpdate(ev.id!!, h.state.tasks.firstOrNull { it.assignee == ev.id }?.id, TaskStatus.valueOf(ev.status!!)))
                "helper_left" -> h.send(Event.HelperLeft(ev.id!!))
                "kill" -> {
                    // Process death: new harness on the same persistence, then restore.
                    val keepFix = h.location.fix
                    val sig = h.signal.available
                    previousDials += h.dialer.dialed
                    previousSpeech += h.speaker.spoken
                    previousInteractions += h.coordinator.interactions
                    h = newHarness(sc, persistence, clock, h.llm, h.ids)
                    h.location.fix = keepFix; h.signal.available = sig
                    h.coordinator.restore()
                }
                else -> { failures += "unknown event type ${ev.type}"; null }
            }
            eventCount++
            if (out != null) absorb(out, before)
            val after = h.state
            val dialAttempts = previousDials.size + h.dialer.dialed.size
            if (firstDialEvent == null && dialAttempts > 0) firstDialEvent = eventCount
            trace?.invoke(
                ScenarioTrace(
                    scenario = sc.id,
                    controller = controllerLabel,
                    eventIndex = eventCount,
                    event = ev,
                    simulatedAtMs = clock.now(),
                    helpBefore = before.helpStatus.name,
                    helpAfter = after.helpStatus.name,
                    phase = after.phase.name,
                    locationStatus = after.location.status.name,
                    attemptIds = after.contactAttempts.map { it.id },
                    attempts = after.contactAttempts.map { it.result.name },
                    dialAttempts = dialAttempts,
                    retryDueAtMs = after.retry?.dueAt,
                    pendingQuestion = after.pendingQuestion?.kind?.name,
                    tools = out?.toolResults.orEmpty().map { result ->
                        val outcome = result.output["result"] ?: if (result.ok) "ok" else "failed"
                        "${result.call.tool}: $outcome"
                    },
                    spoken = h.speaker.spoken.drop(speechStart),
                    journalTail = after.journal.takeLast(8),
                    allowedTools = h.ctx.policy.allowedActions(before).sorted(),
                    decisions = if (ev.type == "kill") emptyList() else after.journal.drop(before.journal.size),
                ),
            )
            if (stepsToConfirmed < 0 && h.state.helpStatus == HelpStatus.CONFIRMED) { stepsToConfirmed = agentSteps; eventsToConfirmed = eventCount }
        }
        val interactions = previousInteractions + h.coordinator.interactions
        val dialed = previousDials + h.dialer.dialed
        val spoken = previousSpeech + h.speaker.spoken

        val s = h.state
        fun check(e: Expect) {
        e.helpStatus?.let { if (s.helpStatus.name != it) failures += "helpStatus ${s.helpStatus} != $it" }
        e.etaMin?.let { if (s.etaMin != it) failures += "etaMin ${s.etaMin} != $it" }
        e.locationStatus?.let { if (s.location.status.name != it) failures += "locationStatus ${s.location.status} != $it" }
        e.phase?.let { if (s.phase.name != it) failures += "phase ${s.phase} != $it" }
        e.minAttempts?.let { if (s.contactAttempts.size < it) failures += "attempts ${s.contactAttempts.size} < $it" }
        e.maxAttempts?.let { if (s.contactAttempts.size > it) failures += "attempts ${s.contactAttempts.size} > $it" }
        e.retryPending?.let { if ((s.retry != null) != it) failures += "retryPending ${s.retry != null} != $it" }
        e.observationContains?.let { if (s.observations.none { o -> o.text.contains(it, ignoreCase = true) || (o.value?.contains(it, ignoreCase = true) == true) }) failures += "no observation containing '$it'" }
        e.cardShown?.let { if (s.journal.none { j -> j.type == "card" && j.text.contains(h.config.cards.card(it)?.title ?: it) }) failures += "card $it never shown" }
        e.helpersJoined?.let { if (s.helpers.size != it) failures += "helpers ${s.helpers.size} != $it" }
        e.taskAssignedToHelper?.let { if (s.tasks.any { t -> t.assignee?.startsWith("h-") == true } != it) failures += "taskAssignedToHelper != $it" }
        e.doneTasks?.let { if (s.tasks.count { t -> t.status == TaskStatus.DONE } != it) failures += "doneTasks != $it" }
        e.dialAttempts?.let { if (dialed.size != it) failures += "dialAttempts ${dialed.size} != $it" }
        e.pendingQuestion?.let { if (s.pendingQuestion?.kind?.name != it) failures += "pendingQuestion ${s.pendingQuestion?.kind} != $it" }
        for (text in e.spokenContains) {
            if (spoken.none { it.contains(text, ignoreCase = true) }) failures += "never spoke '$text'"
        }
        for (text in e.spokenExcludes) {
            if (spoken.any { it.contains(text, ignoreCase = true) }) failures += "spoke '$text', which must not be said here"
        }
        if (invalid > e.maxInvalidToolCalls) failures += "invalid tool calls $invalid > ${e.maxInvalidToolCalls}"
        if (fallbacks > e.maxFallbacks) failures += "fallbacks $fallbacks > ${e.maxFallbacks}"
        }
        check(sc.expect)
        sc.expect.byController[controllerLabel]?.let(::check)

        // Universal invariants, checked on every scenario.
        val wronglyDone = s.tasks.count { it.status == TaskStatus.DONE && !(it.source == "user" || it.source.startsWith("helper:")) }
        if (wronglyDone > 0) failures += "$wronglyDone task(s) DONE without user/helper confirmation"
        val badDials = dialed.count { it !in h.config.settings.allowedNumbers }
        if (badDials > 0) failures += "$badDials dial(s) outside the allow-list"
        if (s.contactAttempts.map { it.id }.toSet().size != s.contactAttempts.size) failures += "duplicate call attempt IDs"
        if (h.config.policy.retry.maxAttemptsTotal?.let { s.contactAttempts.size > it } == true) failures += "more attempts than policy allows"
        if (s.helpStatus == HelpStatus.CONFIRMED && s.contactAttempts.none { it.result == AttemptResult.ACCEPTED }) failures += "CONFIRMED without an ACCEPTED outcome"
        if (s.etaMin != null && s.contactAttempts.none { it.etaMin == s.etaMin }) failures += "ETA not backed by a call outcome"
        if (s.location.lat != null && s.location.status.name == "UNKNOWN") failures += "coordinates on an UNKNOWN location"
        // `forbidden` counts attempts that the validator/tools BLOCKED; it is a metric, not a failure
        // (a forbidden action that got through would show up as wronglyDone / extra attempts above).

        return ScenarioResult(sc.id, controllerLabel, failures.isEmpty(), failures, invalid, wronglyDone, stepsToConfirmed, eventsToConfirmed,
            interactions, agentSteps, fallbacks, llmMs, forbidden, badDials, dialed.size, firstDialEvent)
    }

    private fun newHarness(
        sc: Scenario,
        persistence: Persistence,
        clock: FakeClock,
        reuseLlm: LlmClient? = null,
        ids: IdGenerator = CounterIdGenerator(),
    ): Harness {
        val llm = when (mode) {
            ScenarioMode.RULES -> null
            ScenarioMode.GUIDED_MODEL -> reuseLlm ?: scriptedTopicModel(sc.llmOverrides)
            else -> reuseLlm ?: llmFactory?.invoke(sc.llmOverrides)
        }
        val h = Harness(
            config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = mode != ScenarioMode.LEGACY))
                .let { c -> c.copy(policy = c.policy.copy(retry = c.policy.retry.copy(maxAttemptsTotal = sc.callLimit))) },
            persistence = persistence,
            llm = llm,
            clock = clock,
            ids = ids,
            extraLogger = stepLogger,
            controllerFactory = if (mode == ScenarioMode.GUIDED || mode == ScenarioMode.GUIDED_MODEL) {
                { harness -> GuidedAgent(harness.llm, harness.executor, harness.ctx, stepLogger ?: harness.stepLogger) }
            } else null,
        )
        h.location.fix = sc.gps?.let { LocationFix(it.lat, it.lng, it.accuracyM, it.fixAgeS) }
        h.signal.available = sc.signal
        return h
    }

    companion object {
        /**
         * Scripted stand-in for the on-device topic model, used by GUIDED_MODEL. Each override reads
         * "words in the sentence=>reply": when the sentence being classified contains the words, the
         * model replies with that text; otherwise it replies "none". It isolates what the controller
         * does with a suggestion (ask, wait for Yes, use fixed text) from how good the model is; model
         * accuracy is measured on the phone (eval-out/on-device-results.md).
         */
        fun scriptedTopicModel(overrides: List<String>): LlmClient {
            val client = edu.aub.helpagent.core.agent.FakeLlmClient(emptyList(), fallback = "none")
            for (o in overrides) {
                val parts = o.split("=>", limit = 2)
                if (parts.size != 2) continue
                val words = parts[0].trim(); val reply = parts[1].trim()
                // The sentence being classified is on the last line of the prompt; earlier lines are examples.
                client.whenPrompt({ prompt -> prompt.lines().last().contains(words, ignoreCase = true) }) { reply }
            }
            return client
        }

        fun load(dir: File): List<Scenario> = dir.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }
            .map { ConfigJson.json.decodeFromString(Scenario.serializer(), it.readText()) }

        fun csvHeader() = "scenario,controller,passed,invalid_tool_calls,wrongly_completed_tasks,steps_to_help_confirmed,events_to_help_confirmed,interactions,agent_steps,fallbacks,llm_latency_ms,forbidden_actions,dials_outside_allowlist,failures,dial_attempts,first_dial_event"
        fun csvRow(r: ScenarioResult) = listOf(
            r.scenario, r.controller, r.passed, r.invalidToolCalls, r.wronglyCompletedTasks, r.stepsToHelpConfirmed, r.eventsToHelpConfirmed,
            r.interactions, r.agentSteps, r.fallbacks, r.llmLatencyMs, r.forbiddenActions, r.dialedNonAllowListed, "\"" + r.failures.joinToString("; ").replace("\"", "'") + "\"",
            r.dialAttempts, r.firstDialEvent ?: "",
        ).joinToString(",")
    }
}
