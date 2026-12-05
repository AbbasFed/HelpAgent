package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FollowUp
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Updates after a guide was given (found on the phone, Dec 5: "they look better now what should I do" got "Tap Call help" four times). */
class FollowUpTest {
    @Test fun `kinds of update`() {
        assertEquals(FollowUp.Kind.BETTER, FollowUp.kind("they look better now what should I do"))
        assertEquals(FollowUp.Kind.BETTER, FollowUp.kind("he is feeling better what should i do now"))
        assertEquals(FollowUp.Kind.WORSE, FollowUp.kind("he is not better, getting worse"))
        assertEquals(FollowUp.Kind.ALONE, FollowUp.kind("there is no help now I am fully reliant on you what should I do now"))
        assertEquals(FollowUp.Kind.ALONE, FollowUp.kind("there is no help"))
        assertEquals(FollowUp.Kind.NEXT, FollowUp.kind("what next"))
        assertEquals(FollowUp.Kind.ARRIVED, FollowUp.kind("the ambulance is here"))
        assertNull(FollowUp.kind("we are near the main gate"))
    }

    private fun app() = Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
        controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) }).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test fun `the football conversation from the phone test`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("We're playing football, and one of my friends just fell to the ground after colliding with another player. He's not responding when we call his name. I don't know if he's breathing properly. What should I do?"))
        h.state.activeCall?.let { h.send(Event.CallEnded(it.id, 25, 0)) }
        // As on the phone: it turns out they are not breathing (there via the checks; here said directly).
        repeat(3) { if (h.state.pendingQuestion?.kind == edu.aub.helpagent.core.model.QuestionKind.CHECK) h.send(Event.UserSpeech("no")) }
        if (h.state.journal.none { it.type == "guidance" && "not_breathing" in it.text }) h.send(Event.UserSpeech("he is not breathing"))
        assertTrue(h.state.journal.any { it.type == "guidance" && "not_breathing" in it.text }, h.speaker.spoken.joinToString(" | "))
        val before = h.speaker.spoken.size
        h.send(Event.UserSpeech("they look better now what should I do"))
        val better = h.speaker.spoken.drop(before).joinToString(" | ")
        assertTrue("head and neck" in better, better)
        assertTrue("checked by a doctor" in better, better)
        assertTrue("This case is handled" in better, better)
        assertFalse("Tap Call help and I'll call" in better, better)

        val b2 = h.speaker.spoken.size
        h.send(Event.UserSpeech("there is no help"))
        val alone = h.speaker.spoken.drop(b2).joinToString(" | ")
        assertTrue("I'm staying with you" in alone, alone)
        assertFalse("written down" in alone, alone)

        // Retelling the whole story names the old case again: answered as an update, not restarted.
        val b4 = h.speaker.spoken.size
        h.send(Event.UserSpeech("he was not breathing and I did CPR and now he is breathing again"))
        val retold = h.speaker.spoken.drop(b4).joinToString(" | ")
        assertTrue("That's good" in retold, retold)
        assertFalse("start chest compressions now" in retold, retold)

        val b3 = h.speaker.spoken.size
        h.send(Event.UserSpeech("what next"))
        val next = h.speaker.spoken.drop(b3).joinToString(" | ")
        assertTrue("Keep going" in next, next)
    }
}

class LongInputTest {
    private val case = edu.aub.helpagent.core.guidance.CaseClassifier { t ->
        // Stands in for the model: only sees an emergency if "not breathing" is in what it reads, and reads 40 words at most.
        val seen = t.split(" ").take(40).joinToString(" ")
        if ("not breathing" in seen) listOf("not_breathing" to 0.97f, "none" to 0.03f) else listOf("none" to 0.95f, "not_breathing" to 0.05f)
    }

    @Test fun `the emergency at the end of a long story is found`() {
        val story = (1..80).joinToString(" ") { "blah" } + " and then my father fell down and is not breathing"
        assertEquals("not_breathing", edu.aub.helpagent.core.guidance.ModelMatcher.read(story, case).first().first)
    }

    @Test fun `a long story with no emergency stays not a case`() {
        val story = (1..80).joinToString(" ") { "blah" } + " and now we are all sitting and laughing"
        assertEquals("none", edu.aub.helpagent.core.guidance.ModelMatcher.read(story, case).first().first)
    }
}
