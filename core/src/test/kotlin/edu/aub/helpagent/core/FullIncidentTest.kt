package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared end-to-end scenario, run through GuidedAgent (the controller the Android app uses):
 * start, explain, give the place, no answer, retry, confirm help explicitly, handover, close.
 */
class FullIncidentTest {
    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = null }

    @Test
    fun `one incident from start to handover, with the app's controller`() = runTest {
        val h = app()

        // 1. Start: nobody is called before the user explains.
        h.start()
        assertEquals(0, h.dialer.dialed.size)
        assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind)

        // 2. Explain. No GPS, so the app asks where.
        h.send(Event.UserSpeech("my friend collapsed and is not responding"))
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        assertEquals(0, h.dialer.dialed.size)

        // 3. Give the place: it is matched and the first call goes out.
        h.send(Event.UserSpeech("we are at Jafet library"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals(1, h.dialer.dialed.size)
        val first = h.state.activeCall!!

        // 4. Nobody answers (the phone's call log says it never connected): a retry is planned, nothing is confirmed.
        h.send(Event.CallEnded(first.id, 30, 0))
        assertEquals(AttemptResult.NO_ANSWER, h.state.contactAttempts.first().result)
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED)
        val retry = h.state.retry!!
        assertEquals(retry.dueAt, h.scheduler.retry!!.first)

        // 5. The retry fires 30 s later and calls again.
        h.clock.advance(30_000)
        h.send(Event.RetryDue(retry.contactId))
        assertEquals(2, h.dialer.dialed.size)
        val second = h.state.activeCall!!

        // 6. The call is answered; the user explicitly confirms help with a time.
        h.send(Event.CallEnded(second.id, 70, 45))
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED, "help must not be confirmed before the user says so")
        h.send(Event.UserSpeech("they accepted, they will be here in 8 minutes"))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertEquals(8, h.state.etaMin)
        assertNull(h.state.retry)

        // 7. Responders arrive: the summary reflects exactly what happened.
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED))
        val handover = h.speaker.spoken.joinToString(" ")
        assertTrue("my friend collapsed and is not responding" in handover, handover)
        assertTrue("Jafet" in handover, handover)
        assertTrue("reported ETA 8 minutes" in handover, handover)

        // 8. Handed over: nothing can place another call any more.
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        assertEquals(IncidentPhase.HANDED_OVER, h.state.phase)
        val dialled = h.dialer.dialed.size
        h.send(Event.RetryDue(null))
        h.send(Event.SignalChanged(false)); h.send(Event.SignalChanged(true))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.UserSpeech("he is not breathing"))
        assertEquals(dialled, h.dialer.dialed.size)
        assertEquals(2, h.state.contactAttempts.size)
    }

    @Test
    fun `handing over before help was confirmed still stops every call`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("he fell near Jafet library"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        val dialled = h.dialer.dialed.size
        h.clock.advance(60_000)
        h.send(Event.RetryDue(null))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.SignalChanged(false)); h.send(Event.SignalChanged(true))
        assertEquals(dialled, h.dialer.dialed.size, "a call was placed after the incident was handed over")
        assertFalse(h.state.helpStatus == HelpStatus.CONFIRMED)
    }
}
