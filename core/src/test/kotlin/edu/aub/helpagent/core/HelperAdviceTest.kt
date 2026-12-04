package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.helpers.HelperAdvice
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The agent, not the user, notices when a bystander could help: it says so, and gives the job to
 * whoever joins. The user's own steps are never handed out by this rule.
 */
class HelperAdviceTest {
    private val rami = "sms:+96171000001"
    private val guide = "Guide the responders in from the street"

    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private suspend fun Harness.helpConfirmed() {
        start(); send(Event.UserSpeech("my friend fell and hit his head"))
        send(Event.CallOutcome(state.activeCall!!.id, AttemptResult.ACCEPTED, 8))
    }

    private suspend fun Harness.showCode() =
        executor.run(ToolCall(ToolNames.CREATE_HELPER_SESSION, buildJsonObject { put("n", JsonPrimitive(1)) }))

    @Test
    fun `when help is confirmed and nobody is helping, the agent says once that a bystander could guide the responders`() = runTest {
        val h = app()
        h.helpConfirmed()
        // Offered once the instructions question is answered, not over it.
        h.send(Event.UserSpeech("no"))
        val offers = h.speaker.spoken.filter { "Are there people near you?" in it }
        assertEquals(1, offers.size, "${h.speaker.spoken}")
        assertTrue("guide the responders in from the street" in offers.single(), offers.single())
        assertNotNull(HelperAdvice.waitingTask(h.state, h.config), "the screen must show the 'Show the code' button")

        // Later events do not repeat it.
        h.send(Event.UserSpeech("he is still breathing"))
        h.send(Event.Button(ButtonKind.SOMETHING_CHANGED)); h.send(Event.UserSpeech("he opened his eyes"))
        assertEquals(1, h.speaker.spoken.count { "Are there people near you?" in it })
    }

    @Test
    fun `the advice after help is confirmed is said once, not twice`() = runTest {
        val h = app()
        h.helpConfirmed()
        val card = h.config.cards.card("waiting_for_help")!!.spoken
        assertEquals(1, h.speaker.spoken.count { it == card }, "${h.speaker.spoken}")
    }

    @Test
    fun `whoever joins after that gets the job straight away, without the user choosing`() = runTest {
        val h = app()
        h.helpConfirmed()
        h.showCode()
        h.send(Event.HelperJoined(rami, "Rami"))
        val job = h.state.tasks.first { it.title == guide }
        assertEquals(rami, job.assignee)
        assertEquals(listOf(Triple<String, String?, String?>(rami, job.id, guide)), h.helperHub.assignments)
        assertTrue(h.speaker.spoken.any { "I've given Rami a job: guide the responders" in it }, "${h.speaker.spoken}")
        assertNull(HelperAdvice.waitingTask(h.state, h.config), "the button must go away once someone has the job")
    }

    @Test
    fun `a helper who joined earlier and is free gets the job the moment it appears`() = runTest {
        val h = app()
        h.start(); h.send(Event.UserSpeech("my friend fell and hit his head"))
        h.showCode(); h.send(Event.HelperJoined(rami, "Rami"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 8))
        assertEquals(rami, h.state.tasks.first { it.title == guide }.assignee)
        assertTrue(h.speaker.spoken.none { "Are there people near you?" in it }, "asked for people while a helper was free")
    }

    @Test
    fun `the user's own steps are not handed to the helper in place of the helper job`() = runTest {
        val h = app()
        h.helpConfirmed()
        h.executor.run(ToolCall(ToolNames.SHOW_CARD, buildJsonObject { put("card_id", JsonPrimitive("scene_safety")) }))
        h.showCode(); h.send(Event.HelperJoined(rami, "Rami"))
        assertEquals(listOf(guide), h.state.tasks.filter { it.assignee == rami }.map { it.title })
        assertEquals("user", h.state.tasks.first { it.cardId == "scene_safety" }.assignee)
    }

    @Test
    fun `nothing is offered or handed out before help is needed for it, or after the handover`() = runTest {
        val h = app()
        h.start(); h.send(Event.UserSpeech("my friend fell and hit his head"))
        assertTrue(h.speaker.spoken.none { "Are there people near you?" in it }, "offered a job that does not exist yet")

        val h2 = app(); h2.helpConfirmed()
        h2.send(Event.Button(ButtonKind.RESPONDER_ARRIVED)); h2.send(Event.Button(ButtonKind.HANDED_OVER))
        h2.showCode(); h2.send(Event.HelperJoined(rami, "Rami"))
        assertTrue(h2.helperHub.assignments.isEmpty(), "a job was texted after the handover")
        assertNull(HelperAdvice.waitingTask(h2.state, h2.config))
    }
}
