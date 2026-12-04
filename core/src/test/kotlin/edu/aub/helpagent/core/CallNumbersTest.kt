package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.IncidentCoordinator
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.tools.ActionValidator
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Which number the app dials, and what it records and says when the phone refuses to dial.
 * Found on the phone: after the numbers were changed in Settings, "Call help" kept using the old
 * ones; the phone's own allow-list check refused them, the app said nothing, and logged the
 * refused calls as "no answer".
 */
class CallNumbersTest {
    private val oldNumbers = mapOf("test1" to "+96170000001", "test2" to "+96170000002", "test3" to "+96170000003")
    private val newNumbers = mapOf("test1" to "+96170000009", "test2" to "", "test3" to "")

    private fun app(callLimit: Int? = null): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)).let { c -> c.copy(policy = c.policy.copy(retry = c.policy.retry.copy(maxAttemptsTotal = callLimit))) }, llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test
    fun `after the numbers are changed in Settings, Call help and retries dial only the new number`() = runTest {
        // Starting state: the app is wired as on the phone, where changing the settings rebuilds the context.
        val h = app()
        var ctx = h.ctx
        var executor = h.executor
        var controller: Controller = GuidedAgent(null, executor, ctx)
        val coordinator = IncidentCoordinator({ ctx }, { executor }, { h.handover }) { controller }

        coordinator.process(Event.Start())
        coordinator.process(Event.UserSpeech("my friend fell"))
        assertEquals(oldNumbers["test1"], h.dialer.dialed.last())
        coordinator.process(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))

        // Input: the user changes test1 and clears the others in Settings, then presses Call help.
        val cfg = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, testNumbers = newNumbers))
        val (registry, _) = ToolRegistry.standard(cfg, h.speaker)
        ctx = ToolContext(h.store, cfg, PolicyEngine(cfg), h.clock, h.ids, h.location, h.dialer, h.speaker, h.signal, h.scheduler, h.helperHub)
        executor = ToolExecutor(registry, ActionValidator(registry), ctx)
        controller = GuidedAgent(null, executor, ctx)
        val before = h.dialer.dialed.size
        coordinator.process(Event.Button(ButtonKind.CALL_HELP))

        // Expected: the new number. Must not happen: any old number dialled after the change.
        assertEquals(listOf("+96170000009"), h.dialer.dialed.drop(before))
        coordinator.process(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.clock.advance(60_000)
        coordinator.process(Event.RetryDue(h.state.retry?.contactId))
        assertTrue(h.dialer.dialed.drop(before).all { it == "+96170000009" }, "an old number was dialled: ${h.dialer.dialed}")
    }

    @Test
    fun `a call the phone refuses is not recorded as a call, and the user is told`() = runTest {
        val h = app()
        h.dialer.fail = "number is not in the allow-list"
        h.start()
        val statusBefore = h.state.helpStatus

        // Input: the user describes what happened, so the app tries to call; the phone refuses.
        h.send(Event.UserSpeech("my friend fell"))

        // Expected: nobody called is recorded, the user hears it, and no "how did the call go" question.
        assertTrue(h.state.contactAttempts.isEmpty(), "a refused call was recorded: ${h.state.contactAttempts}")
        assertEquals(statusBefore, h.state.helpStatus)
        assertNotEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.any { "couldn't place the call" in it && "nobody was called" in it }, "${h.speaker.spoken}")

        // Input: Call help pressed; still refused.
        val spoken = h.speaker.spoken.size
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertTrue(h.state.contactAttempts.isEmpty())
        assertTrue(h.speaker.spoken.drop(spoken).any { "couldn't place the call" in it }, "Call help failed silently: ${h.speaker.spoken.drop(spoken)}")

        // Must not happen: the summary for the responders listing a call that never rang.
        val text = HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText(moreDetail = true)
        assertFalse("no answer" in text, text)
        assertTrue("No help has been requested yet" in text, text)
        assertFalse(h.state.helpStatus == HelpStatus.CONFIRMED)
    }

    @Test
    fun `after the last allowed call, the app never says that pressing Call help will try again`() = runTest {
        // The limit is optional (none by default); this checks the wording when policy.json sets one.
        val h = app(callLimit = 3); h.start(); h.send(Event.UserSpeech("my friend fell"))
        // Input: every allowed call goes unanswered, then the user presses Call help and asks about help.
        repeat(3) {
            val call = h.state.activeCall ?: run { h.send(Event.Button(ButtonKind.CALL_HELP)); h.state.activeCall!! }
            h.send(Event.CallOutcome(call.id, AttemptResult.NO_ANSWER))
            h.state.retry?.let { r -> h.clock.advance(60_000); h.send(Event.RetryDue(r.contactId)) }
        }
        assertEquals(3, h.state.contactAttempts.size)
        val dialled = h.dialer.dialed.size
        val spoken = h.speaker.spoken.size
        h.send(Event.Button(ButtonKind.CALL_HELP))
        val progress = edu.aub.helpagent.core.agent.StatusAnswers.progress(h.state, h.config, h.clock.now())

        // Expected: no call, and the true reason. Must not happen: a promise that Call help will try again.
        assertEquals(dialled, h.dialer.dialed.size)
        val said = h.speaker.spoken.drop(spoken) + progress
        assertTrue(said.all { "won't call again" in it }, "$said")
        assertTrue(said.none { "Call help" in it }, "suggested a button that does nothing: $said")
        assertTrue(h.speaker.spoken.none { "Tap Call help if you want me to try" in it && "max attempts" in it }, "${h.speaker.spoken}")
    }

    @Test
    fun `the app as shipped holds no phone number and a fresh install cannot call anyone`() = runTest {
        val shipped = ConfigLoader.fromResources()
        assertTrue(shipped.settings.allowedNumbers.isEmpty(), "the shipped settings must not contain any number: ${shipped.settings.testNumbers}")
        val h = Harness(config = shipped, llm = null, controllerFactory = { hh -> GuidedAgent(null, hh.executor, hh.ctx) })
        h.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start(); h.send(Event.UserSpeech("my friend collapsed"))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(0, h.dialer.dialed.size, "a fresh install dialled ${h.dialer.dialed}")
        assertTrue(h.speaker.spoken.any { "No phone numbers are set" in it }, "${h.speaker.spoken}")
    }

    @Test
    fun `once the phone can dial again, Call help works`() = runTest {
        val h = app()
        h.dialer.fail = "no permission"
        h.start(); h.send(Event.UserSpeech("my friend fell"))
        h.dialer.fail = null
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.state.contactAttempts.size)
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
    }
}
