package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Call-first workflow on top of main's "Start incident calls first" (CallOnStartTest covers calling):
 * the second way to begin, "Help me find where I am", the location card on the call, and the guided
 * checks staying quiet while the phone rings.
 */
class CallFirstStartTest {
    // Explain-first is on, as on the phone: the chosen start must not depend on it.
    private fun app(fix: LocationFix? = LocationFix(33.8996, 35.4799, 12.0, 1)): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
            controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = fix }

    @Test
    fun `calling first has the location card ready to read to the dispatcher`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true))
        assertEquals(1, h.dialer.dialed.size)
        assertNotNull(h.state.location.card, "the card is on screen while it rings")
    }

    @Test
    fun `find location reads the card and calls nobody until asked`() = runTest {
        val h = app()
        h.send(Event.Start(findLocation = true))
        assertTrue(h.dialer.dialed.isEmpty(), "nobody called yet")
        val said = h.speaker.spoken.joinToString(" ")
        assertTrue("Here's where you are." in said && "Plus Code" in said && "Tap Call help" in said, said)
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.dialer.dialed.size, "Call help still calls at once")
    }

    @Test
    fun `find location without GPS asks what the user can see`() = runTest {
        val h = app(fix = null)
        h.send(Event.Start(findLocation = true))
        assertTrue(h.dialer.dialed.isEmpty())
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.any { "still finding your position" in it }, h.speaker.spoken.toString())
    }

    @Test
    fun `find location then describing the incident starts the call`() = runTest {
        val h = app()
        h.send(Event.Start(findLocation = true))
        h.send(Event.UserSpeech("my father fell down the stairs and is bleeding"))
        assertEquals(1, h.dialer.dialed.size, h.speaker.spoken.toString())
    }

    @Test
    fun `a vague report that starts the call is not checked aloud, the first check comes when nobody answers`() = runTest {
        val h = app()
        h.start()
        val before = h.speaker.spoken.size
        h.send(Event.UserSpeech("my friend isn't feeling well"))
        assertEquals(1, h.dialer.dialed.size)
        assertTrue(h.speaker.spoken.drop(before).none { "respond" in it.lowercase() }, "checked over the call: ${h.speaker.spoken.drop(before)}")
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind)
        assertFalse(h.state.checksDone)

        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        val after = h.speaker.spoken.joinToString(" ")
        assertTrue("respond" in after.lowercase(), "the first check is said once the call ends: $after")
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `starting without a choice keeps the configured explain-first behaviour`() = runTest {
        val h = app()
        h.start()
        assertTrue(h.dialer.dialed.isEmpty())
        assertEquals("I'm here with you. Tell me what happened.", h.speaker.spoken.first())
    }
}
