package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.Harness
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** No call limit by default, one test number for every contact, and the "Automatic calls" switch in Settings. */
class CallSettingsTest {
    private val oneNumber = mapOf("test1" to "+96170000001", "test2" to "+96170000001", "test3" to "+96170000001")

    private fun app(automatic: Boolean = true): Harness =
        Harness(
            config = ConfigLoader.fromResources(TEST_SETTINGS.copy(testNumbers = oneNumber, explainFirst = true, automaticCalls = automatic)),
            llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) },
        ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private suspend fun Harness.noAnswerThenRetry() {
        val call = state.activeCall ?: return
        send(Event.CallOutcome(call.id, AttemptResult.NO_ANSWER))
        state.retry?.let { r -> clock.advance(31_000); send(Event.RetryDue(r.contactId)) }
    }

    @Test
    fun `with no call limit the agent keeps trying past every contact until help is confirmed`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fell and is not answering"))
        repeat(9) { h.noAnswerThenRetry() }
        // 6 contacts x 2 failures would have stopped the old app; now the list starts again.
        assertTrue(h.dialer.dialed.size >= 10, "dialled ${h.dialer.dialed.size} times")
        assertTrue(h.dialer.dialed.all { it == "+96170000001" }, "called a number other than the one test phone: ${h.dialer.dialed}")
        assertNotNull(h.state.activeCall)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertNull(h.state.retry)
        val dialled = h.dialer.dialed.size
        h.clock.advance(120_000); h.send(Event.RetryDue(null)); h.send(Event.UserSpeech("call an ambulance"))
        assertEquals(dialled, h.dialer.dialed.size, "called again after help was confirmed")
    }

    @Test
    fun `Stop automatic calls still stops an unlimited retry`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fell"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertNotNull(h.state.retry)
        h.send(Event.Button(ButtonKind.CANCEL))
        val dialled = h.dialer.dialed.size
        h.clock.advance(120_000); h.send(Event.RetryDue(null))
        assertEquals(dialled, h.dialer.dialed.size)
    }

    @Test
    fun `with automatic calls off the agent never dials by itself, but Call help still calls once`() = runTest {
        val h = app(automatic = false); h.start()
        h.send(Event.UserSpeech("my friend fell and his lips are turning blue"))
        assertTrue(h.dialer.dialed.isEmpty(), "dialled after the description: ${h.dialer.dialed}")
        // The steps are said at once (no call to wait for).
        assertTrue(h.speaker.spoken.any { "breathing" in it.lowercase() }, "${h.speaker.spoken}")

        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.dialer.dialed.size)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertNull(h.state.retry, "scheduled an automatic retry")
        assertTrue(h.speaker.spoken.last().contains("automatic calls are off"), h.speaker.spoken.last())
        h.clock.advance(120_000); h.send(Event.RetryDue(null))
        assertEquals(1, h.dialer.dialed.size)

        // "Call an ambulance" is a request from the person, so it calls.
        h.send(Event.UserSpeech("call an ambulance"))
        assertEquals(2, h.dialer.dialed.size)
    }

    @Test
    fun `with automatic calls off, losing and regaining signal places no call and promises none`() = runTest {
        val h = app(automatic = false); h.start()
        h.send(Event.SignalChanged(false))
        h.send(Event.UserSpeech("he collapsed"))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.SignalChanged(true))
        assertTrue(h.dialer.dialed.isEmpty())
        assertTrue(h.speaker.spoken.none { "moment it's back" in it || "second it comes back" in it }, "${h.speaker.spoken}")
        assertTrue(h.speaker.spoken.any { "Tap Call help again once it's back" in it }, "${h.speaker.spoken}")
    }
}
