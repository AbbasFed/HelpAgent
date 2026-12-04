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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Start incident calls for help first; what happened is asked when there is no signal or once the call ends. */
class CallOnStartTest {
    private fun app(automatic: Boolean = true): Harness =
        Harness(
            config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, automaticCalls = automatic)),
            llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) },
        ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private val ask = "Tell me what happened, and I'll guide you."

    @Test
    fun `Start incident dials at once and says nothing over the call`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        assertEquals(1, h.dialer.dialed.size)
        assertTrue(h.speaker.spoken.isEmpty(), "spoke over the call: ${h.speaker.spoken}")
        assertFalse(h.state.described)
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
    }

    @Test
    fun `nobody answers - it asks what happened, gives the steps at once, and keeps retrying`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        assertTrue(h.speaker.spoken.any { it.startsWith("Nobody picked up") }, "${h.speaker.spoken}")
        assertEquals(ask, h.speaker.spoken.last())
        assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind)
        assertNotNull(h.state.retry)

        h.send(Event.UserSpeech("my friend collapsed and his lips are turning blue"))
        assertTrue(h.state.described)
        assertTrue(h.speaker.spoken.any { "breath" in it.lowercase() && "chest" in it.lowercase() }, "no steps: ${h.speaker.spoken.takeLast(3)}")
        assertEquals(1, h.dialer.dialed.size, "the description must not start a second call while the retry waits")
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(2, h.dialer.dialed.size)
    }

    @Test
    fun `no signal - it asks what happened at once and calls when the signal returns`() = runTest {
        val h = app()
        h.signal.available = false
        h.send(Event.Start(callNow = true))
        assertTrue(h.dialer.dialed.isEmpty())
        assertTrue(h.speaker.spoken.any { "no signal" in it.lowercase() }, "${h.speaker.spoken}")
        assertEquals(ask, h.speaker.spoken.last())

        h.send(Event.UserSpeech("he fell and is bleeding from his arm"))
        assertTrue(h.speaker.spoken.any { "press" in it.lowercase() }, "no bleeding steps: ${h.speaker.spoken.takeLast(3)}")
        assertTrue(h.dialer.dialed.isEmpty())

        h.signal.available = true
        h.send(Event.SignalChanged(true))
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `answered - the call result and the instructions come first, then what happened`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 11))
        assertTrue(h.speaker.spoken.last().contains("Did they confirm that help is coming?"), "${h.speaker.spoken}")
        h.send(Event.UserSpeech("yes they're coming in 10 minutes"))
        assertEquals(QuestionKind.DISPATCH_INSTRUCTIONS, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("no"))
        assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.any { it == ask }, "${h.speaker.spoken}")
    }

    @Test
    fun `automatic calls off, or the wake phrase - nobody is called before the user speaks`() = runTest {
        val off = app(automatic = false)
        off.send(Event.Start(callNow = true))
        assertTrue(off.dialer.dialed.isEmpty())
        assertEquals("I'm here with you. Tell me what happened.", off.speaker.spoken.last())

        val wake = app()
        wake.send(Event.Start(callNow = false))
        assertTrue(wake.dialer.dialed.isEmpty())
        assertEquals(QuestionKind.DESCRIBE, wake.state.pendingQuestion?.kind)
    }
}
