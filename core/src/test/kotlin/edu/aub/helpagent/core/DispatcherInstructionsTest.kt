package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.coordinator.DispatcherInstructions
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.Harness
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** After an answered call the app asks what the person on the line said, repeats it as steps, and opens the guide. */
class DispatcherInstructionsTest {
    private val guidance = ConfigLoader.fromResources(TEST_SETTINGS).cards.guidance

    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test
    fun `instructions become short steps addressed to the user, in order`() {
        assertEquals(
            listOf("Do CPR", "Keep his head tilted back", "Call them back if he wakes up"),
            DispatcherInstructions.steps("They told me to do CPR and keep his head tilted back, then call them back if he wakes up"),
        )
        assertEquals(listOf("Press hard on the wound"), DispatcherInstructions.steps("the dispatcher said I should press hard on the wound"))
        assertEquals(listOf("Stay with him", "Keep him warm", "Don't give him water"),
            DispatcherInstructions.steps("I have to stay with him and keep him warm. Don't give him water"))
    }

    @Test
    fun `the guide shown is the one the instructions are about, never a negated one`() {
        assertEquals("not_breathing", DispatcherInstructions.topics("they told me to do CPR", guidance).first())
        assertEquals("not_breathing", DispatcherInstructions.topics("push hard on the middle of his chest", guidance).first())
        assertEquals("choking", DispatcherInstructions.topics("give him five back blows", guidance).first())
        assertEquals("heavy_bleeding", DispatcherInstructions.topics("press on the wound with a cloth", guidance).first())
        val notCpr = DispatcherInstructions.topics("don't do CPR, just put him in the recovery position", guidance)
        assertFalse("not_breathing" in notCpr, "$notCpr")
        assertEquals("unresponsive", notCpr.first())
        assertTrue(DispatcherInstructions.topics("keep him company", guidance).isEmpty())
    }

    @Test
    fun `a new report is not mistaken for an instruction`() {
        assertTrue(DispatcherInstructions.looksLikeInstructions("they told me to keep him still"))
        assertTrue(DispatcherInstructions.looksLikeInstructions("do CPR"))
        assertTrue(DispatcherInstructions.looksLikeInstructions("I have to press on the wound"))
        assertFalse(DispatcherInstructions.looksLikeInstructions("he stopped breathing"))
        assertFalse(DispatcherInstructions.looksLikeInstructions("he started vomiting"))
        assertFalse(DispatcherInstructions.looksLikeInstructions("he says his chest feels tight"))
    }

    @Test
    fun `after an answered call it asks, repeats the steps, opens the CPR guide and puts them in the handover`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend collapsed"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        assertEquals(QuestionKind.DISPATCH_INSTRUCTIONS, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.last().startsWith("Did they give you any instructions?"), h.speaker.spoken.last())

        h.send(Event.UserSpeech("yes"))
        assertEquals("What did they tell you to do?", h.speaker.spoken.last())

        h.send(Event.UserSpeech("they told me to do CPR and keep his head tilted back"))
        val said = h.speaker.spoken.first { it.startsWith("Here is what") }
        assertTrue(said.startsWith("Here is what they told you to do. One: Do CPR. Two: Keep his head tilted back."), said)
        assertTrue("opening the not breathing steps with pictures" in said, said)
        assertEquals("not_breathing", h.state.guideRequest?.topicId)
        assertNull(h.state.pendingQuestion)

        val handover = HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText(moreDetail = true)
        assertTrue("On the call they were told to: do CPR; keep his head tilted back." in handover, handover)
    }

    @Test
    fun `no instructions, an unanswered call, and a new sign instead of an answer`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fell"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertTrue(h.state.pendingQuestion?.kind != QuestionKind.DISPATCH_INSTRUCTIONS, "asked about instructions after nobody answered")

        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.REACHED_NOT_CONFIRMED))
        assertEquals(QuestionKind.DISPATCH_INSTRUCTIONS, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("no"))
        assertNull(h.state.pendingQuestion)
        assertTrue(h.state.dispatcherInstructions.isEmpty())

        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.REACHED_NOT_CONFIRMED))
        h.send(Event.UserSpeech("he started vomiting"))
        assertTrue(h.state.dispatcherInstructions.isEmpty(), "${h.state.dispatcherInstructions}")
        assertTrue(h.speaker.spoken.any { "side" in it.lowercase() }, "vomiting steps not given: ${h.speaker.spoken.takeLast(3)}")
        assertNull(h.state.guideRequest)
    }
}
