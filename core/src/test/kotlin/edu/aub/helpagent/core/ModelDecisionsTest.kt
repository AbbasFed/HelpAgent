package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FollowUp
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.CaseClassifier
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the app does with the decision model's answer (agreed Dec 5): several emergencies are listed most urgent first
 * and given one at a time; not sure asks ONCE for a clearer description; no idea at all goes straight to the safety checks.
 * The model is replaced by fixed answers so only the app's side is tested.
 */
class ModelDecisionsTest {
    private class Fake(val answers: Map<String, List<Pair<String, Float>>>, val multi: Map<String, List<Pair<String, Float>>> = emptyMap()) : CaseClassifier {
        override fun classify(text: String) = answers[text] ?: listOf("none" to 0.95f, "dizzy" to 0.05f)
        override fun several(text: String) = multi[text].orEmpty()
    }

    private fun app(model: CaseClassifier) = Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
        controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx, classifier = model) }).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private suspend fun Harness.say(text: String): String {
        val before = speaker.spoken.size
        send(Event.UserSpeech(text))
        state.activeCall?.let { send(Event.CallEnded(it.id, 25, 0)) }
        return speaker.spoken.drop(before).joinToString(" | ")
    }

    private val crash = "there was a car crash, he is bleeding a lot from his leg, his arm looks broken and he is not breathing"

    @Test fun `several emergencies are listed most urgent first and given one at a time`() = runTest {
        val h = app(Fake(mapOf(crash to listOf("heavy_bleeding" to 0.6f, "not_breathing" to 0.3f, "fracture" to 0.1f)),
            mapOf(crash to listOf("fracture" to 0.9f, "heavy_bleeding" to 0.95f, "not_breathing" to 0.8f))))
        h.start()
        val first = h.say(crash)
        assertTrue("I see 3 problems: not breathing, bleeding, broken bone" in first, first)
        assertEquals(listOf("not_breathing"), h.state.journal.filter { it.type == "guidance" }.map { it.text })

        val second = h.say("next")
        assertTrue("Next, bleeding" in second, second)
        assertTrue("Tell me \"next\"" in second, second)
        val third = h.say("he is breathing again")
        assertTrue("That's good. Next, broken bone" in third, third)
        assertFalse(FollowUp.CLOSE in third, third)
        // All three given: now the usual wrap-up.
        val last = h.say("he is better now")
        assertTrue("This case is handled" in last, last)
        assertEquals(listOf("not_breathing", "heavy_bleeding", "fracture"), h.state.journal.filter { it.type == "guidance" }.map { it.text })
    }

    private val odd = "something is weird with him, he is acting strange after the thing"
    private val unsure = listOf("dizzy" to 0.45f, "diabetic" to 0.2f, "stroke" to 0.15f)

    @Test fun `not sure asks once for a clearer description, then says it is not sure (no old checks)`() = runTest {
        val h = app(Fake(mapOf(odd to unsure, "he is still strange I think" to unsure)))
        h.start()
        val asked = h.say(odd)
        assertTrue(GuidedAgent.CLARIFY in asked, asked)
        val second = h.say("he is still strange I think")
        assertTrue(GuidedAgent.NOT_SURE in second, second)
        noFallback(h)
    }

    @Test fun `I don't know after the clear-description question gets the honest not-sure line`() = runTest {
        val h = app(Fake(mapOf(odd to unsure)))
        h.start()
        h.say(odd)
        val said = h.say("I don't know")
        assertTrue(GuidedAgent.NOT_SURE in said, said)
        noFallback(h)
    }

    @Test fun `no idea at all says it is not sure at once, without asking again`() = runTest {
        val h = app(Fake(mapOf(odd to listOf("dizzy" to 0.2f, "burn" to 0.15f, "cold" to 0.1f))))
        h.start()
        val said = h.say(odd)
        assertFalse(GuidedAgent.CLARIFY in said, said)
        assertTrue(GuidedAgent.NOT_SURE in said, said)
        noFallback(h)
    }

    @Test fun `the phone test - whats next after the bleeding guide continues the guide, no checks`() = runTest {
        val arm = "my friend's arm looks like it is bleeding and is infected"
        val h = app(Fake(mapOf(arm to listOf("heavy_bleeding" to 0.95f))))
        h.start()
        h.say(arm)
        val next = h.say("whats next")
        assertTrue("Keep going" in next && "Press hard on the wound" in next, next)
        val other = h.say("should I wash it?")
        assertTrue("Keep going" in other, other)
        noFallback(h)
        assertEquals(listOf("heavy_bleeding"), h.state.journal.filter { it.type == "guidance" }.map { it.text })
    }

    /** With the model loaded, the old yes/no checks and the word list never take over. */
    private fun noFallback(h: Harness) {
        assertTrue(h.state.journal.none { it.type == "check" }, h.state.journal.joinToString(" | "))
        assertTrue(h.state.pendingQuestion?.kind != QuestionKind.CHECK)
    }

    @Test fun `a sure case stays first unless a more urgent one is likely too`() {
        val topics = ConfigLoader.fromResources(TEST_SETTINGS).cards.guidance
        val throat = "he ate peanuts and his throat is closing"
        fun first(multi: List<Pair<String, Float>>) = edu.aub.helpagent.core.guidance.ModelMatcher.decide(throat, topics,
            Fake(mapOf(throat to listOf("allergic_reaction" to 0.93f)), mapOf(throat to multi))).topics.map { it.id }
        // Choking only a possibility (0.4): the sure case, allergic reaction, goes first.
        assertEquals(listOf("allergic_reaction", "choking"), first(listOf("allergic_reaction" to 0.95f, "choking" to 0.4f)))
        // Choking likely too (0.8): the most urgent first.
        assertEquals(listOf("choking", "allergic_reaction"), first(listOf("allergic_reaction" to 0.95f, "choking" to 0.8f)))
    }

    @Test fun `a sure single case is not affected`() = runTest {
        val text = "my friend is not breathing"
        val h = app(Fake(mapOf(text to listOf("not_breathing" to 0.97f))))
        h.start()
        h.say(text)
        assertEquals(listOf("not_breathing"), h.state.journal.filter { it.type == "guidance" }.map { it.text })
        assertTrue(h.state.journal.none { it.type == "plan" })
    }
}
