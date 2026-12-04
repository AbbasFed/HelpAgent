package edu.aub.helpagent.core.baseline

import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.ControllerOutcome
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.ToolResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Baseline B: a fixed rule-based app with no LLM. Uses the same tools, validator and policy as
 * the agent so the evaluation compares decision-making only. Free text is stored as an
 * observation but never interpreted beyond keyword checks for location answers.
 */
class RuleBasedController(
    private val ctx: ToolContext,
    private val executor: ToolExecutor,
) : Controller {
    override val id = "baseline"

    override suspend fun handle(event: Event): ControllerOutcome {
        val results = mutableListOf<ToolResult>()
        var spoken: String? = null
        suspend fun run(tool: String, vararg args: Pair<String, String>): ToolResult {
            val r = executor.run(ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))
            results += r
            return r
        }
        fun say(text: String) {
            spoken = text
            ctx.speaker.speak(text)
            ctx.store.update { it.copy(lastSpoken = text).withJournal(ctx.clock.now(), "say", text) }
        }

        when (event) {
            is Event.Start, Event.Restored -> {
                if (event is Event.Restored) say("Resuming where we left off.")
                progressTowardsHelp(::run, ::say)
            }
            is Event.UserSpeech -> {
                val s = ctx.store.current
                when (s.pendingQuestion?.kind) {
                    QuestionKind.LOCATION -> {
                        run(ToolNames.RESOLVE_PLACE, "query" to event.text)
                        val after = ctx.store.current
                        when (after.location.status) {
                            LocationStatus.RESOLVED -> { say("Got it, you're at ${after.location.label}."); progressTowardsHelp(::run, ::say) }
                            LocationStatus.AMBIGUOUS -> Unit // tool already asked the clarification
                            else -> { say("I couldn't find that place in my list, but I've noted it. Let's keep going."); progressTowardsHelp(::run, ::say) }
                        }
                    }
                    QuestionKind.PLACE_CLARIFY -> {
                        // Coordinator resolved it deterministically when it could; otherwise re-ask.
                        if (ctx.store.current.location.status == LocationStatus.RESOLVED) progressTowardsHelp(::run, ::say)
                        else say(ctx.store.current.pendingQuestion?.text ?: "Which one?")
                    }
                    else -> {
                        run(ToolNames.RECORD_OBSERVATION, "text" to event.text, "source" to "USER", "confirmed" to "false")
                        say(edu.aub.helpagent.core.agent.StatusAnswers.noted(ctx.store.current))
                        progressTowardsHelp(::run, ::say)
                    }
                }
            }
            is Event.Button -> when (event.kind) {
                ButtonKind.DONE -> {
                    val next = ctx.policy.cardFor("after_task_done")
                    val s = ctx.store.current
                    if (next != null && s.activeCardId != next && s.helpStatus == HelpStatus.CONFIRMED) run(ToolNames.SHOW_CARD, "card_id" to next)
                    else progressTowardsHelp(::run, ::say)
                }
                ButtonKind.NOT_DONE -> say("No problem. Tell me when it's done.")
                else -> Unit
            }
            is Event.CallOutcome -> {
                when (event.result) {
                    AttemptResult.ACCEPTED -> ctx.policy.cardFor("waiting_for_help")?.takeIf { it != ctx.store.current.activeCardId }?.let { run(ToolNames.SHOW_CARD, "card_id" to it) } // the coordinator may already have shown it
                    else -> Unit // retries are scheduled by the coordinator/policy
                }
            }
            is Event.TimerFinished -> ctx.policy.cardFor("timer_${event.timerId}")?.let { run(ToolNames.SHOW_CARD, "card_id" to it) }
            is Event.HelperJoined -> {
                val s = ctx.store.current
                // A job meant for a bystander comes first; the coordinator gives it out right after this.
                if (edu.aub.helpagent.core.helpers.HelperAdvice.waitingTask(s, ctx.config) == null) {
                    val task = s.tasks.firstOrNull { it.status in setOf(TaskStatus.SUGGESTED, TaskStatus.PENDING) && (it.assignee == null || it.assignee == "user") && it.cardId != s.activeCardId }
                    if (task != null) run(ToolNames.ASSIGN_TASK, "helper_id" to event.helperId, "task_id" to task.id)
                    else say("${event.name} joined. No task to assign yet.")
                }
            }
            is Event.HelperLeft -> {
                val s = ctx.store.current
                val free = s.helpers.filter { it.status == edu.aub.helpagent.core.model.HelperStatus.ACTIVE }
                val task = s.tasks.firstOrNull { it.assignee == null && it.status == TaskStatus.PENDING }
                if (task != null && free.isNotEmpty()) run(ToolNames.ASSIGN_TASK, "helper_id" to free.first().id, "task_id" to task.id)
                else if (task != null && s.helperSession != null) run(ToolNames.REQUEST_MORE_HELPERS, "n" to "1")
            }
            is Event.HelperUpdate -> Unit
            is Event.UserPhoto -> say("I can't look at photos in this mode. Tell me what you see instead.")
            is Event.TopicChosen -> ctx.config.cards.topic(event.topicId)?.let { say(it.say) }
            is Event.GpsUpdate -> progressTowardsHelp(::run, ::say) // the position just came in: carry on towards the call
            is Event.RetryDue, is Event.SignalChanged, is Event.CallEnded, is Event.GuideOpened, Event.CancelRetries -> Unit
        }
        return ControllerOutcome(spoken, steps = results.size, toolResults = results)
    }

    /** Runs the fixed sequence once, outside an event (used by the on-device agent after it interpreted speech). */
    suspend fun progress(): ControllerOutcome {
        val results = mutableListOf<ToolResult>()
        var spoken: String? = null
        progressTowardsHelp(
            { tool, args -> executor.run(ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })).also { results += it } },
            { text -> spoken = text; ctx.speaker.speak(text); ctx.store.update { it.copy(lastSpoken = text).withJournal(ctx.clock.now(), "say", text) } },
        )
        return ControllerOutcome(spoken, steps = results.size, toolResults = results)
    }

    /** Fixed sequence: location -> contacts -> call. Never blocks on location. */
    private suspend fun progressTowardsHelp(run: suspend (String, Array<out Pair<String, String>>) -> ToolResult, say: (String) -> Unit) {
        suspend fun r(tool: String, vararg args: Pair<String, String>) = run(tool, args)
        var s = ctx.store.current
        if (s.helpStatus == HelpStatus.CONFIRMED || s.activeCall != null || s.phase != edu.aub.helpagent.core.model.IncidentPhase.ACTIVE) return
        // Explain first: nobody is called until the user has said what happened or pressed Call help.
        if (ctx.config.settings.explainFirst && !s.described) return
        if (s.location.status == LocationStatus.UNKNOWN) {
            r(ToolNames.GET_LOCATION)
            s = ctx.store.current
            if (s.location.status == LocationStatus.UNKNOWN) {
                r(ToolNames.REQUEST_LOCATION, "prompt" to "Where are you right now? Tell me a landmark or a street nearby.")
                // Wait for the answer; the Call-help button is always available meanwhile (never blocked).
                return
            }
        }
        s = ctx.store.current
        if (s.contactAttempts.isEmpty() && ctx.policy.canCallAutomatically(s) && s.retry == null) {
            r(ToolNames.FIND_ASSISTANCE_CONTACTS, "need" to "ambulance")
            val contact = ctx.policy.nextContact(ctx.store.current) ?: run { say("I don't have anyone left to call right now."); return }
            val call = r(ToolNames.CALL_DEMO_CONTACT, "contact_id" to contact.id)
            val attemptId = (call.output["attempt_id"] as? JsonPrimitive)?.content
            if (call.ok && attemptId != null) r(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to attemptId)
        }
    }
}
