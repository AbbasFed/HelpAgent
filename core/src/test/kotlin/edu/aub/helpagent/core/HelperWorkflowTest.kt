package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Helpers (bystanders who joined by text or on the Wi-Fi page) in a running incident, with the
 * controller the app uses. Each test states the starting state, the input, the expected result
 * and the side effect that must not happen.
 */
class HelperWorkflowTest {
    private val rami = "sms:+96171000001"
    private val lina = "sms:+96171000002"

    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private suspend fun Harness.tool(name: String, vararg args: Pair<String, String>): ToolResult =
        executor.run(ToolCall(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    private fun Harness.taskOf(cardId: String) = state.tasks.first { it.cardId == cardId }
    private fun Harness.task(id: String) = state.tasks.first { it.id == id }

    /**
     * Starting state used by most tests: an incident in progress, a helper session, Rami and Lina
     * joined; Rami holds task A ("Guide the responders in from the street"), Lina holds task B ("Ask a
     * bystander to find signal"); task C ("Check scene is safe") belongs to the user.
     */
    private suspend fun withHelpers(): Fixture {
        val h = app()
        h.start(); h.send(Event.UserSpeech("my friend fell and hit his head"))
        h.tool(ToolNames.CREATE_HELPER_SESSION, "n" to "2")
        h.send(Event.HelperJoined(rami, "Rami")); h.send(Event.HelperJoined(lina, "Lina"))
        h.tool(ToolNames.SHOW_CARD, "card_id" to "waiting_for_help")
        h.tool(ToolNames.SHOW_CARD, "card_id" to "no_signal")
        h.tool(ToolNames.SHOW_CARD, "card_id" to "scene_safety")
        val a = h.taskOf("waiting_for_help").id; val b = h.taskOf("no_signal").id; val c = h.taskOf("scene_safety").id
        assertTrue(h.tool(ToolNames.ASSIGN_TASK, "helper_id" to rami, "task_id" to a).ok)
        assertTrue(h.tool(ToolNames.ASSIGN_TASK, "helper_id" to lina, "task_id" to b).ok)
        assertEquals("user", h.task(c).assignee)
        return Fixture(h, a, b, c)
    }

    data class Fixture(val h: Harness, val a: String, val b: String, val c: String)

    @Test
    fun `a helper cannot complete a task that belongs to another helper, to the user, or to nobody`() = runTest {
        val (h, a, _, c) = withHelpers()
        // Input: Lina says "done" for Rami's task and for the user's task; a number that never joined says "done" too.
        h.send(Event.HelperUpdate(lina, a, TaskStatus.DONE))
        h.send(Event.HelperUpdate(lina, c, TaskStatus.DONE))
        h.send(Event.HelperUpdate("sms:+96171999999", a, TaskStatus.DONE))
        // Must not happen: any of those tasks marked done.
        assertEquals(TaskStatus.PENDING, h.task(a).status)
        assertNotEquals(TaskStatus.DONE, h.task(c).status)
        assertEquals(rami, h.task(a).assignee, "the task must stay with Rami")
    }

    @Test
    fun `a helper's own answer is recorded, and the handover names them, never their phone number`() = runTest {
        val (h, a, _, _) = withHelpers()
        h.send(Event.HelperUpdate(rami, a, TaskStatus.DONE))
        assertEquals(TaskStatus.DONE, h.task(a).status)
        assertEquals("helper:$rami", h.task(a).source)
        val text = HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText()
        assertTrue("Guide the responders in from the street" in text && "Rami" in text, text)
        assertFalse("71000001" in text, "a helper's phone number must not be read out to responders: $text")
    }

    @Test
    fun `a late or repeated reply cannot undo a finished task`() = runTest {
        val (h, a, _, _) = withHelpers()
        h.send(Event.HelperUpdate(rami, a, TaskStatus.DONE))
        // Input: Rami's earlier "1 = I accept" arrives late, then a "3 = I can't".
        h.send(Event.HelperUpdate(rami, a, TaskStatus.IN_PROGRESS))
        h.send(Event.HelperUpdate(rami, a, TaskStatus.BLOCKED))
        assertEquals(TaskStatus.DONE, h.task(a).status, "a confirmed task went back to not done")
        assertTrue("Confirmed done: Guide the responders in from the street" in HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText())
    }

    @Test
    fun `when a helper leaves, their unfinished task is freed and they cannot touch it any more`() = runTest {
        val (h, _, b, _) = withHelpers()
        h.send(Event.HelperLeft(lina))
        assertEquals(HelperStatus.LEFT, h.state.helpers.first { it.id == lina }.status)
        assertNotEquals(lina, h.task(b).assignee, "the task must not stay with someone who left")
        // Input: a message from Lina after she left.
        h.send(Event.HelperUpdate(lina, b, TaskStatus.DONE))
        // Must not happen: the task completed by her, or Lina shown as active again.
        assertNotEquals(TaskStatus.DONE, h.task(b).status)
        assertEquals(HelperStatus.LEFT, h.state.helpers.first { it.id == lina }.status, "a helper who left was shown as active again")
    }

    @Test
    fun `a reassigned task can only be completed by the new helper`() = runTest {
        val (h, a, _, _) = withHelpers()
        assertTrue(h.tool(ToolNames.ASSIGN_TASK, "helper_id" to lina, "task_id" to a).ok)
        h.send(Event.HelperUpdate(rami, a, TaskStatus.DONE))
        assertEquals(TaskStatus.PENDING, h.task(a).status, "the previous helper completed a task that was moved away from them")
        h.send(Event.HelperUpdate(lina, a, TaskStatus.DONE))
        assertEquals(TaskStatus.DONE, h.task(a).status)
    }

    @Test
    fun `a task cannot go to a helper who left, and a done task cannot be handed out again`() = runTest {
        val (h, a, b, _) = withHelpers()
        h.send(Event.HelperLeft(lina))
        assertFalse(h.tool(ToolNames.ASSIGN_TASK, "helper_id" to lina, "task_id" to b).ok)
        h.send(Event.HelperUpdate(rami, a, TaskStatus.DONE))
        val assignmentsBefore = h.helperHub.assignments.size
        assertFalse(h.tool(ToolNames.ASSIGN_TASK, "helper_id" to rami, "task_id" to a).ok)
        assertEquals(assignmentsBefore, h.helperHub.assignments.size, "nothing must be sent to a helper when the assignment is refused")
    }

    @Test
    fun `helpers never change the call, the help status, the place or the arrival time`() = runTest {
        val (h, a, b, _) = withHelpers()
        val before = h.state
        val dialled = h.dialer.dialed.size
        h.send(Event.HelperJoined("sms:+96171000003", "Omar"))
        h.send(Event.HelperUpdate(rami, a, TaskStatus.DONE))
        h.send(Event.HelperUpdate(lina, b, TaskStatus.BLOCKED))
        h.send(Event.HelperLeft(lina))
        assertEquals(dialled, h.dialer.dialed.size)
        assertEquals(before.helpStatus, h.state.helpStatus)
        assertEquals(before.location, h.state.location)
        assertEquals(before.contactAttempts, h.state.contactAttempts)
        assertEquals(before.etaMin, h.state.etaMin)
    }

    @Test
    fun `a helper who cannot do the task is reported as not done`() = runTest {
        val (h, _, b, _) = withHelpers()
        h.send(Event.HelperUpdate(lina, b, TaskStatus.BLOCKED))
        val text = HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText()
        assertFalse(Regex("Confirmed done:[^.]*Find phone signal or a landline").containsMatchIn(text), text)
        assertTrue("Find phone signal or a landline (blocked)" in text, text)
    }

    @Test
    fun `handing over closes the helper session`() = runTest {
        val (h, _, _, _) = withHelpers()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 6))
        assertTrue(h.helperHub.running)
        h.send(Event.Button(edu.aub.helpagent.core.events.ButtonKind.HANDED_OVER))
        assertFalse(h.helperHub.running, "the phone kept listening to helpers after the incident was closed")
        assertNull(h.state.retry)
    }
}
