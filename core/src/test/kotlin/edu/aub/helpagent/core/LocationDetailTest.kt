package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.location.PlaceTalk
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GPS can be tens of metres off: the user's own words about the place are kept and passed on. */
class LocationDetailTest {
    private fun app(accuracy: Double? = 8.0): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = accuracy?.let { a -> LocationFix(33.8995, 35.4810, a, 2) } }

    private fun Harness.summary() = HandoverBuilder(config).build(state, clock.now()).fullText(moreDetail = true)

    @Test
    fun `imprecise GPS - the agent asks once for something nearby and passes the answer on as reported`() = runTest {
        val h = app(accuracy = 100.0); h.start()
        h.send(Event.UserSpeech("my friend fell and hit his head"))
        assertEquals(1, h.dialer.dialed.size, "the call is not held up by the question")
        h.send(Event.CallEnded(h.state.activeCall!!.id, 20, 0))
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind, "${h.speaker.spoken}")
        assertTrue(h.speaker.spoken.any { "only accurate to about 100 metres" in it })
        h.send(Event.UserSpeech("the blue building next to Spinneys"))
        assertNull(h.state.pendingQuestion)
        val t = h.summary()
        assertTrue("The user says: the blue building next to Spinneys (reported)" in t, t)
        assertFalse(Regex("At \\d\\d:\\d\\d: the blue building").containsMatchIn(t), "a place is not an observation about the person: $t")
        h.send(Event.UserSpeech("he is still awake"))
        assertEquals(1, h.speaker.spoken.count { "only accurate to about" in it }, "asked only once")
    }

    @Test
    fun `a place said in passing is kept, and the description is still recorded`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("he collapsed, we are next to the pharmacy on Bliss Street"))
        assertEquals("next to the pharmacy on Bliss Street", h.state.location.userNote)
        assertTrue("First report: he collapsed, we are next to the pharmacy on Bliss Street" in h.summary())
        assertTrue("Location verified by GPS" in h.summary())
    }

    @Test
    fun `a sentence only about the place is acknowledged and not stored as an observation`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fainted"))
        h.send(Event.UserSpeech("we are in front of the main gate"))
        assertTrue(h.speaker.spoken.last().startsWith("Got it. I'll tell the responders where you are"), h.speaker.spoken.last())
        val t = h.summary()
        assertTrue("The user says: we are in front of the main gate (reported)" in t, t)
        assertTrue("No other observations recorded" in t, t)
    }

    @Test
    fun `a better GPS fix replaces a worse one and keeps the user's words, a worse one is ignored`() = runTest {
        val h = app(accuracy = 100.0); h.start(); h.send(Event.UserSpeech("he fell near the main gate"))
        h.send(Event.GpsUpdate(33.90001, 35.48120, 8.0))
        assertEquals(8.0, h.state.location.accuracyM)
        assertEquals("near the main gate", h.state.location.userNote)
        h.send(Event.GpsUpdate(33.90002, 35.48121, 60.0))
        assertEquals(8.0, h.state.location.accuracyM, "a worse fix replaced a better one")
    }

    @Test
    fun `no GPS at first - when a fix arrives the question is dropped and the call goes out`() = runTest {
        val h = app(accuracy = null); h.start(); h.send(Event.UserSpeech("my friend collapsed"))
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        assertEquals(0, h.dialer.dialed.size)
        h.send(Event.GpsUpdate(33.8995, 35.4810, 12.0))
        assertEquals(LocationStatus.GPS_FIX, h.state.location.status)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `place phrases, distances and directions`() {
        assertEquals("next to the blue pharmacy", PlaceTalk.note("he fell next to the blue pharmacy"))
        assertEquals(null, PlaceTalk.note("he is bleeding from his arm"))
        assertTrue(PlaceTalk.isOnlyAboutPlace("we're on the second floor of the building opposite the bank"))
        assertFalse(PlaceTalk.isOnlyAboutPlace("he is not breathing"))
        val (d, dir) = PlaceTalk.distanceAndDirection(33.8995, 35.4810, 33.9035, 35.4810)
        assertTrue(d in 430..460, "$d"); assertEquals("north", dir)
        assertEquals("east", PlaceTalk.distanceAndDirection(33.8995, 35.4810, 33.8995, 35.4900).second)
    }
}
