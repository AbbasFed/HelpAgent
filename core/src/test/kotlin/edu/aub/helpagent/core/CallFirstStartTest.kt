package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.events.StartMode
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Call-first workflow, phase 2: the two ways to begin from the home screen. */
class CallFirstStartTest {
    // Explain-first is on, as on the phone: the chosen start must not depend on it.
    private fun app(fix: LocationFix? = LocationFix(33.8996, 35.4799, 12.0, 1)): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
            controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = fix }

    @Test
    fun `call now dials at once without asking what happened`() = runTest {
        val h = app()
        h.send(Event.Start(mode = StartMode.CALL_NOW))
        assertEquals(1, h.dialer.dialed.size, "one call, placed immediately: ${h.speaker.spoken}")
        assertTrue(h.state.described, "nothing is waiting for a description")
        assertTrue(h.speaker.spoken.none { "Tell me what happened." == it }, "no explain-first question: ${h.speaker.spoken}")
        assertNotNull(h.state.location.card, "the location card is ready to read to the dispatcher")
        assertTrue(h.speaker.spoken.first().startsWith("Calling for help now"), h.speaker.spoken.toString())
    }

    @Test
    fun `call now is placed only once even though the assistant also moves towards help`() = runTest {
        val h = app()
        h.send(Event.Start(mode = StartMode.CALL_NOW))
        h.send(Event.UserSpeech("my friend fainted, he is breathing"))
        assertEquals(1, h.dialer.dialed.size, "the call already ringing is not repeated: ${h.speaker.spoken}")
    }

    @Test
    fun `call now with no signal says so and waits for signal`() = runTest {
        val h = app(); h.signal.available = false
        h.send(Event.Start(mode = StartMode.CALL_NOW))
        assertTrue(h.dialer.dialed.isEmpty())
        assertEquals(HelpStatus.PENDING_NO_SIGNAL, h.state.helpStatus)
        assertTrue(h.speaker.spoken.any { "no signal" in it.lowercase() }, h.speaker.spoken.toString())
    }

    @Test
    fun `find location reads the card and calls nobody until asked`() = runTest {
        val h = app()
        h.send(Event.Start(mode = StartMode.FIND_LOCATION))
        assertTrue(h.dialer.dialed.isEmpty(), "nobody called yet")
        val said = h.speaker.spoken.joinToString(" ")
        assertTrue("Here's where you are." in said && "Plus Code" in said && "Tap Call help" in said, said)
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.dialer.dialed.size, "Call help still calls at once")
    }

    @Test
    fun `find location without GPS asks what the user can see`() = runTest {
        val h = app(fix = null)
        h.send(Event.Start(mode = StartMode.FIND_LOCATION))
        assertTrue(h.dialer.dialed.isEmpty())
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.any { "still finding your position" in it }, h.speaker.spoken.toString())
    }

    @Test
    fun `find location then describing the incident starts the call`() = runTest {
        val h = app()
        h.send(Event.Start(mode = StartMode.FIND_LOCATION))
        h.send(Event.UserSpeech("my father fell down the stairs and is bleeding"))
        assertEquals(1, h.dialer.dialed.size, h.speaker.spoken.toString())
    }

    @Test
    fun `starting without a choice keeps the configured explain-first behaviour`() = runTest {
        val h = app()
        h.start()
        assertTrue(h.dialer.dialed.isEmpty())
        assertEquals("I'm here with you. Tell me what happened.", h.speaker.spoken.first())
    }
}
