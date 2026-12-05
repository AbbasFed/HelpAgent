package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.Harness
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A call that comes due in the middle of the conversation waits for the current question or step, then goes out;
 * after it, the conversation goes on where it was (unless the person on the call gave instructions).
 */
class CallResumeTest {
    private fun app(): Harness = Harness(
        config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, automaticCalls = true)),
        llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) },
    ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private fun Harness.journal() = state.journal.takeLast(8).joinToString(" | ") { it.type + ": " + it.text }

    /** First call not answered, then a vague report: the checks ask "Do they respond?" while the retry waits. */
    private suspend fun inTheChecks(): Harness {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        h.send(Event.UserSpeech("my friend collapsed"))
        assertEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind, h.journal())
        return h
    }

    /** The retry comes due during a check: held, then placed right after the answer. */
    private suspend fun callAfterTheAnswer(h: Harness) {
        val dialled = h.dialer.dialed.size
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled, h.dialer.dialed.size, "the call must wait for the current question: ${h.journal()}")
        assertNotNull(h.state.retryHeldSince)
        h.send(Event.UserSpeech("no"))   // "Do they respond?" -> no; the next check is "Are they breathing normally?"
        assertEquals(dialled + 1, h.dialer.dialed.size, "the call goes out after the answer: ${h.journal()}")
        assertTrue("breathing normally" in (h.state.resumeQuestion?.text ?: ""), "${h.state.resumeQuestion}")
        assertNull(h.state.retryHeldSince)
    }

    @Test
    fun `not answered - after the call it goes back to the question it was on, and the checks carry on`() = runTest {
        val h = inTheChecks()
        callAfterTheAnswer(h)
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        assertTrue(h.speaker.spoken.any { it.startsWith("Nobody picked up") }, "${h.speaker.spoken.takeLast(3)}")
        assertEquals("Back to where we were. Are they breathing normally?", h.speaker.last)
        assertEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("no"))
        assertTrue(h.speaker.spoken.takeLast(3).any { "chest" in it.lowercase() }, "the checks went on to CPR: ${h.speaker.spoken.takeLast(3)}")
    }

    @Test
    fun `answered with no instructions - help confirmed, then back to the question it was on`() = runTest {
        val h = inTheChecks()
        callAfterTheAnswer(h)
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 12))
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("yes in ten minutes"))
        assertEquals(QuestionKind.DISPATCH_INSTRUCTIONS, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("no"))
        assertTrue("Back to where we were. Are they breathing normally?" in h.speaker.spoken, h.journal())
        assertTrue(h.speaker.last!!.endsWith("Are they breathing normally?"), "the question is the last thing heard: ${h.speaker.last}")
        assertEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind)
    }

    @Test
    fun `answered with instructions - their instructions take over, as before`() = runTest {
        val h = inTheChecks()
        callAfterTheAnswer(h)
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 12))
        h.send(Event.UserSpeech("yes in ten minutes"))
        h.send(Event.UserSpeech("they told me to do CPR"))
        assertNull(h.state.resumeQuestion)
        assertNotEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind)
        assertEquals("not_breathing", h.state.guideRequest?.topicId)
        assertTrue(h.speaker.spoken.none { it.startsWith("Back to where we were") })
    }

    @Test
    fun `while a step is read aloud the call waits for it, then goes out`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        h.send(Event.UserSpeech("he is bleeding a lot from his leg"))
        assertNull(h.state.pendingQuestion, h.journal())
        val dialled = h.dialer.dialed.size
        h.speaker.speakingNow = true
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled, h.dialer.dialed.size, "waits while the step is read")
        assertEquals(h.clock.now() + 3_000, h.state.retry?.dueAt)
        h.speaker.speakingNow = false
        h.clock.advance(3_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled + 1, h.dialer.dialed.size)
    }

    @Test
    fun `a question nobody answers holds the call for at most a minute`() = runTest {
        val h = inTheChecks()
        val dialled = h.dialer.dialed.size
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled, h.dialer.dialed.size)
        h.clock.advance(60_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled + 1, h.dialer.dialed.size, "help is not delayed longer than a minute")
        assertTrue("respond" in (h.state.resumeQuestion?.text ?: ""), "the unanswered question comes back after the call")
    }

    @Test
    fun `stop automatic calls still stops a held call`() = runTest {
        val h = inTheChecks()
        val dialled = h.dialer.dialed.size
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.Button(edu.aub.helpagent.core.events.ButtonKind.CANCEL))
        assertEquals(dialled, h.dialer.dialed.size)
    }

    @Test
    fun `an unanswered tell-me-what-happened does not hold the call`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind)
        val dialled = h.dialer.dialed.size
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(dialled + 1, h.dialer.dialed.size, "the retry goes out on time")
    }
}
