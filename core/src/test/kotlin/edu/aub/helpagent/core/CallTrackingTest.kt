package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the phone itself can verify about a call: that it ended, how long it took, whether it was answered. */
class CallTrackingTest {
    private fun started(): Harness = Harness(llm = null).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test
    fun `call the phone log shows was never connected is NO_ANSWER without asking and retries`() = runTest {
        val h = started(); h.start()
        val attempt = h.state.activeCall!!
        h.send(Event.CallEnded(attempt.id, totalS = 27, connectedS = 0))
        val a = h.state.contactAttempts.single()
        assertEquals(AttemptResult.NO_ANSWER, a.result)
        assertEquals(27, a.totalS); assertEquals(false, a.answered)
        assertNotNull(h.state.retry, "policy retry must be scheduled")
        assertTrue(h.state.pendingQuestion?.kind != QuestionKind.CALL_OUTCOME)
    }

    @Test
    fun `answered call still needs the user to say whether help was confirmed`() = runTest {
        val h = started(); h.start()
        val attempt = h.state.activeCall!!
        h.send(Event.CallEnded(attempt.id, totalS = 70, connectedS = 48))
        assertEquals(AttemptResult.INITIATED, h.state.contactAttempts.single().result, "answered is not accepted")
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED)
        val q = h.state.pendingQuestion!!
        assertEquals(QuestionKind.CALL_OUTCOME, q.kind)
        assertTrue("48 seconds" in q.text && "No answer" !in q.options)
        h.send(Event.CallOutcome(attempt.id, AttemptResult.ACCEPTED, 10))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
    }

    @Test
    fun `unknown answer state keeps the normal outcome question`() = runTest {
        val h = started(); h.start()
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 15, connectedS = null))
        assertEquals(AttemptResult.INITIATED, h.state.contactAttempts.single().result)
        assertEquals(15, h.state.contactAttempts.single().totalS)
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion!!.kind)
    }

    @Test
    fun `status answers come from the record and never invent an ETA`() = runTest {
        val h = started(); h.start()
        val id = h.state.activeCall!!.id
        assertTrue("not confirmed" in StatusAnswers.answer("how long will it take", h.state, h.config, h.clock.now()))
        h.send(Event.CallEnded(id, 30, 0))
        val calls = StatusAnswers.answer("did anyone answer", h.state, h.config, h.clock.now())
        assertTrue("no answer" in calls && "rang 30 seconds" in calls, calls)
        h.clock.advance(30_000); h.send(Event.RetryDue(h.state.retry!!.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        h.clock.advance(4 * 60_000)
        val eta = StatusAnswers.answer("how long will it take", h.state, h.config, h.clock.now())
        assertTrue("10 minutes" in eta && "6 minutes left" in eta, eta)
        h.send(Event.CallOutcome(h.state.contactAttempts.last().id, AttemptResult.ACCEPTED, null))
    }
}
