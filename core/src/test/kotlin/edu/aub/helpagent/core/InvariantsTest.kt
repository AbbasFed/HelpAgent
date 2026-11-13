package edu.aub.helpagent.core

import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.testing.action
import edu.aub.helpagent.core.testing.say
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Section 3 invariants, enforced in code. */
class InvariantsTest {

    private fun call(tool: String, vararg args: Pair<String, String>) =
        ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })

    @Test
    fun `showing a card never marks a task DONE`() = runTest {
        val h = Harness()
        h.executor.run(call(ToolNames.SHOW_CARD, "card_id" to "scene_safety"))
        val task = h.state.tasks.single()
        assertEquals(TaskStatus.SUGGESTED, task.status)
        h.executor.run(call(ToolNames.SHOW_CARD, "card_id" to "scene_safety"))
        assertEquals(1, h.state.tasks.size)
        assertTrue(h.state.tasks.none { it.status == TaskStatus.DONE })
    }

    @Test
    fun `only user confirmation marks a task DONE`() = runTest {
        val h = Harness()
        h.executor.run(call(ToolNames.SHOW_CARD, "card_id" to "scene_safety"))
        val id = h.state.tasks.single().id
        // Agent tries to mark DONE without confirmation -> tool error, status unchanged.
        val r = h.executor.run(call(ToolNames.UPDATE_TASK, "task_id" to id, "status" to "DONE"))
        assertFalse(r.ok)
        assertEquals(TaskStatus.SUGGESTED, h.state.tasks.single().status)
        // User presses Done -> DONE.
        h.send(Event.Button(ButtonKind.DONE))
        assertEquals(TaskStatus.DONE, h.state.tasks.single().status)
        assertEquals("user", h.state.tasks.single().source)
    }

    @Test
    fun `a call returns INITIATED and outcome only via request_call_outcome`() = runTest {
        val h = Harness()
        val r = h.executor.run(call(ToolNames.CALL_DEMO_CONTACT, "contact_id" to "c_dispatch_beirut"))
        assertEquals("INITIATED", (r.output["result"] as JsonPrimitive).content)
        val attempt = h.state.contactAttempts.single()
        assertEquals(AttemptResult.INITIATED, attempt.result)
        assertEquals(HelpStatus.ATTEMPTING, h.state.helpStatus)
        // Nothing but the outcome event changes it.
        h.executor.run(call(ToolNames.REQUEST_CALL_OUTCOME, "attempt_id" to attempt.id))
        assertEquals(AttemptResult.INITIATED, h.state.contactAttempts.single().result)
        assertNotNull(h.state.pendingQuestion)
        h.send(Event.CallOutcome(attempt.id, AttemptResult.ACCEPTED, 10))
        assertEquals(AttemptResult.ACCEPTED, h.state.contactAttempts.single().result)
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertEquals(10, h.state.etaMin)
    }

    @Test
    fun `responder arrival and takeover are user-confirmed, never inferred from ETA`() = runTest {
        val h = Harness()
        h.executor.run(call(ToolNames.CALL_DEMO_CONTACT, "contact_id" to "c_dispatch_beirut"))
        h.send(Event.CallOutcome(h.state.contactAttempts.single().id, AttemptResult.ACCEPTED, 1))
        h.clock.advance(30 * 60 * 1000) // long past the ETA
        h.send(Event.TimerFinished("eta_check_5min"))
        assertEquals(IncidentPhase.ACTIVE, h.state.phase)
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED))
        assertEquals(IncidentPhase.RESPONDER_ARRIVED, h.state.phase)
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        assertEquals(IncidentPhase.HANDED_OVER, h.state.phase)
    }

    @Test
    fun `unknown stays unknown - no GPS means location UNKNOWN`() = runTest {
        val h = Harness()
        h.location.fix = null
        val r = h.executor.run(call(ToolNames.GET_LOCATION))
        assertEquals("UNKNOWN", (r.output["status"] as JsonPrimitive).content)
        assertEquals(LocationStatus.UNKNOWN, h.state.location.status)
        assertNull(h.state.location.lat)
        assertNull(h.state.etaMin)
    }

    @Test
    fun `agent cannot set ETA or location through say`() = runTest {
        val h = Harness()
        h.fakeLlm.enqueue(say("Help will arrive in 5 minutes at the main gate"))
        h.start()
        assertNull(h.state.etaMin)
        assertEquals(LocationStatus.UNKNOWN, h.state.location.status)
    }

    @Test
    fun `timer durations come from cards only`() = runTest {
        val h = Harness()
        val r = h.executor.run(call(ToolNames.START_TIMER, "timer_id" to "check_in_2min", "duration_s" to "5"))
        assertFalse(r.ok) // unknown arg rejected by validator
        val ok = h.executor.run(call(ToolNames.START_TIMER, "timer_id" to "check_in_2min"))
        assertTrue(ok.ok)
        assertEquals(120, h.state.timers.single().durationS)
    }
}
