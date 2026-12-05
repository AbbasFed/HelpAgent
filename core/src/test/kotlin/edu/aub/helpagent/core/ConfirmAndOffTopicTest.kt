package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.Harness
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import edu.aub.helpagent.core.handover.HandoverBuilder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A yes with the arrival time is a yes; a sentence that is not about an emergency gets one honest line. */
class ConfirmAndOffTopicTest {
    private fun app(): Harness = Harness(
        config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, automaticCalls = true)),
        llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) },
    ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private suspend fun answeredCall(): Harness {
        val h = app()
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 12))
        return h
    }

    @Test
    fun `a yes followed by the time confirms help and keeps the time`() = runTest {
        for (reply in listOf("Yes, in ten minutes.", "Yes. Ten minutes.", "yes in 10 minutes", "Yeah, about fifteen minutes", "Yes, they're coming in ten minutes.")) {
            val h = answeredCall()
            h.send(Event.UserSpeech(reply))
            assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus, reply)
            assertEquals(QuestionKind.DISPATCH_INSTRUCTIONS, h.state.pendingQuestion?.kind, reply)
        }
        val h = answeredCall(); h.send(Event.UserSpeech("Yes, in ten minutes."))
        assertTrue(h.speaker.spoken.any { "10 minutes" in it }, "${h.speaker.spoken.takeLast(3)}")
    }

    @Test
    fun `a yes with a doubt, a hedge, a refusal or a question is still not a yes`() = runTest {
        for (reply in listOf("yes but I'm not sure", "yeah I hope they're coming", "yes they said they can't send anyone", "yes, are they coming?", "yeah maybe")) {
            val h = answeredCall()
            h.send(Event.UserSpeech(reply))
            assertNotEquals(HelpStatus.CONFIRMED, h.state.helpStatus, reply)
        }
    }

    @Test
    fun `a sentence about something else gets the honest line, not the checks`() = runTest {
        for (t in listOf("I am playing tennis", "my friend is playing football", "we are watching a movie")) {
            val h = app(); h.send(Event.Start(callNow = true))
            h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
            h.send(Event.UserSpeech(t))
            assertEquals(GuidedAgent.OFF_TOPIC, h.speaker.spoken.last(), t)
            assertNotEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind, t)
        }
    }

    @Test
    fun `any sign of an emergency is never off-topic`() = runTest {
        for (t in listOf("my friend was playing football and fell", "he collapsed while playing tennis", "he collapsed")) {
            val h = app(); h.send(Event.Start(callNow = true))
            h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
            h.send(Event.UserSpeech(t))
            assertTrue(h.speaker.spoken.none { it == GuidedAgent.OFF_TOPIC }, t)
        }
    }

    @Test
    fun `off-topic is not what happened - no place follow-up, nothing in the handover`() = runTest {
        val h = app(); h.location.fix = LocationFix(33.8995, 35.4810, 100.0, 2)   // a poor fix: the place follow-up would be asked
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        h.send(Event.UserSpeech("my friend is playing football"))
        assertEquals(GuidedAgent.OFF_TOPIC, h.speaker.spoken.last())
        assertFalse(h.state.described, h.state.journal.takeLast(8).joinToString(" | ") { it.type + ": " + it.text })
        assertNotEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText(moreDetail = true).let { ho -> assertFalse("football" in ho, ho) }
        // The real report that follows is what happened, as usual.
        h.send(Event.UserSpeech("he fell and is bleeding a lot from his leg"))
        assertTrue(h.state.described)
        assertTrue("bleeding" in HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText(moreDetail = true))
    }

    @Test
    fun `the place follow-up is in the chat once`() = runTest {
        val h = app(); h.location.fix = LocationFix(33.8995, 35.4810, 100.0, 2)
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        h.send(Event.UserSpeech("he fell and is bleeding a lot from his leg"))
        val ask = h.state.journal.filter { "GPS is only accurate" in it.text }
        assertEquals(1, ask.size, ask.joinToString { it.type })
    }

    @Test
    fun `with a weak GPS fix the place is asked after the call and instructions, and a named place becomes the location`() = runTest {
        val h = app(); h.location.fix = LocationFix(33.9012, 35.4819, 100.0, 2)
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 29, connectedS = 11))
        h.send(Event.UserSpeech("yes in ten minutes"))
        h.send(Event.UserSpeech("no"))
        // Depending on the settings the app may first ask what happened; the place question follows either way.
        if (h.state.pendingQuestion?.kind == QuestionKind.DESCRIBE) h.send(Event.UserSpeech("he fell and is bleeding a lot from his leg"))
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind, h.state.journal.takeLast(6).joinToString(" | ") { it.type + ": " + it.text })
        h.send(Event.UserSpeech("we are at the aub bechtel"))
        assertEquals(edu.aub.helpagent.core.model.LocationStatus.RESOLVED, h.state.location.status, h.state.journal.takeLast(4).joinToString(" | ") { it.type + ": " + it.text })
        assertTrue("Bechtel" in (h.state.location.label ?: ""), "${h.state.location.label}")
    }

    @Test
    fun `a named place said without being asked also replaces a weak GPS fix, but not a good one`() = runTest {
        val weak = app(); weak.location.fix = LocationFix(33.9012, 35.4819, 100.0, 2)
        weak.send(Event.Start(callNow = true)); weak.send(Event.CallEnded(weak.state.activeCall!!.id, totalS = 25, connectedS = 0))
        weak.send(Event.UserSpeech("he fell and is bleeding a lot from his leg"))
        weak.send(Event.UserSpeech("we are at the aub bechtel"))
        assertEquals(edu.aub.helpagent.core.model.LocationStatus.RESOLVED, weak.state.location.status, weak.state.journal.takeLast(5).joinToString(" | ") { it.type + ": " + it.text })
        val good = app()   // 8 m fix
        good.send(Event.Start(callNow = true)); good.send(Event.CallEnded(good.state.activeCall!!.id, totalS = 25, connectedS = 0))
        good.send(Event.UserSpeech("he fell and is bleeding a lot from his leg"))
        good.send(Event.UserSpeech("we are at the aub bechtel"))
        assertEquals(edu.aub.helpagent.core.model.LocationStatus.GPS_FIX, good.state.location.status)
    }
}
