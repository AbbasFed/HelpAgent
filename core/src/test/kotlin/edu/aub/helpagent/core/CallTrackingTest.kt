package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.ContactAttempt
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.tools.OutgoingCallLog
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the phone itself can verify about a call: that it ended, how long it took, whether it was answered. */
class CallTrackingTest {
    private fun started(): Harness = Harness(llm = null).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test
    fun `call the phone log shows was never connected is NO_ANSWER without asking and retries`() = runTest {
        val h = started(); h.start()
        val attempt = h.state.activeCall!!
        assertEquals(h.dialer.dialed.single(), attempt.dialedNumber)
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
        assertNull(h.state.retry)
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion!!.kind)
    }

    @Test
    fun `unknown call log restores outcome input when a different question was open`() = runTest {
        val h = started()
        h.start()
        val attemptId = h.state.activeCall!!.id
        h.send(Event.Button(ButtonKind.SOMETHING_CHANGED))
        assertEquals(QuestionKind.FREE_TEXT, h.state.pendingQuestion?.kind)

        h.send(Event.CallEnded(attemptId, totalS = 15, connectedS = null))
        assertNull(h.state.retry)
        val question = assertNotNull(h.state.pendingQuestion)
        assertEquals(QuestionKind.CALL_OUTCOME, question.kind)
        assertTrue("No answer" in question.options)
        h.send(Event.UserSpeech("nobody answered"))

        assertEquals(AttemptResult.NO_ANSWER, h.state.contactAttempts.single().result)
        assertNotNull(h.state.retry)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `late call end preserves a closed handover without speaking or arming a retry`() = runTest {
        val h = started()
        h.start()
        val attemptId = h.state.activeCall!!.id
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        val spokenBefore = h.speaker.spoken.toList()

        h.send(Event.CallEnded(attemptId, totalS = 15, connectedS = 0))

        assertEquals(IncidentPhase.HANDED_OVER, h.state.phase)
        assertEquals(15, h.state.contactAttempts.single().totalS)
        assertNull(h.state.pendingQuestion)
        assertNull(h.state.retry)
        assertEquals(spokenBefore, h.speaker.spoken)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `outgoing log selects the destination in the attempt window rather than the newest row`() {
        val attempt = ContactAttempt("attempt", "contact", 1_000L, dialedNumber = "+96170000001")
        val matched = OutgoingCallLog.Entry("+961 70 000 001", 1_001L, 0)
        val unrelated = OutgoingCallLog.Entry("+96170000002", 1_030L, 27)
        val stale = OutgoingCallLog.Entry(attempt.dialedNumber, 999L, 48)
        val future = OutgoingCallLog.Entry(attempt.dialedNumber, 2_001L, 18)

        assertEquals(0, OutgoingCallLog.connectedSeconds(attempt, 2_000L, sequenceOf(unrelated, stale, matched, future)))
        assertNull(OutgoingCallLog.connectedSeconds(attempt, 2_000L, sequenceOf(unrelated, stale, future)))
    }

    @Test
    fun `ambiguous or incomplete log evidence leaves the answer unknown`() {
        val attempt = ContactAttempt("attempt", "contact", 1_000L, dialedNumber = "+96170000001")
        val first = OutgoingCallLog.Entry(attempt.dialedNumber, 1_001L, 0)
        val second = OutgoingCallLog.Entry(attempt.dialedNumber, 1_100L, 40)

        assertNull(OutgoingCallLog.connectedSeconds(attempt, 2_000L, sequenceOf(first, second)))
        assertNull(OutgoingCallLog.connectedSeconds(attempt, 2_000L, sequenceOf(first.copy(connectedSeconds = null))))
        assertNull(OutgoingCallLog.connectedSeconds(attempt.copy(dialedNumber = null), 2_000L, sequenceOf(first)))
        assertEquals(40, OutgoingCallLog.connectedSeconds(attempt, 2_000L, sequenceOf(second)))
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
