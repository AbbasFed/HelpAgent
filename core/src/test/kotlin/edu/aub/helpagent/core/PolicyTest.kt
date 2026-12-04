package edu.aub.helpagent.core

import edu.aub.helpagent.core.data.ContactType
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.RedCrossCallStatus
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.Location
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.testing.Harness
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

/** Section 5 policy rules. */
class PolicyTest {
    @Test
    fun `manual Red Cross flow keeps automatic calls off and records user reports`() = runTest {
        val h = Harness(llm = null, automatedCallsEnabled = false)
        h.start()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.UserSpeech("call an ambulance"))
        h.send(Event.SignalChanged(false))
        h.send(Event.SignalChanged(true))
        h.send(Event.RetryDue(null))
        assertTrue(h.dialer.dialed.isEmpty())

        h.send(Event.Button(ButtonKind.RED_CROSS_NO_ANSWER))
        assertEquals(null, h.state.redCrossCall)
        h.send(Event.Button(ButtonKind.RED_CROSS_DIALER))
        assertEquals(RedCrossCallStatus.DIALER_OPENED, h.state.redCrossCall)
        h.send(Event.Button(ButtonKind.RED_CROSS_NO_ANSWER))
        assertEquals(RedCrossCallStatus.NO_ANSWER, h.state.redCrossCall)
        h.send(Event.Button(ButtonKind.RED_CROSS_DIALER))
        h.send(Event.Button(ButtonKind.RED_CROSS_INSTRUCTIONS))
        assertEquals(RedCrossCallStatus.INSTRUCTIONS, h.state.redCrossCall)
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED)
        assertTrue(h.state.contactAttempts.isEmpty())
        assertEquals(null, h.state.retry)
    }


    private fun call(tool: String, vararg args: Pair<String, String>) =
        ToolCall(tool, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })

    @Test
    fun `no answer schedules a retry after 30s and max 3 attempts total`() = runTest {
        val h = Harness(llm = null)
        h.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start() // baseline calls immediately
        assertEquals(1, h.state.contactAttempts.size)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        val retry = h.state.retry
        assertNotNull(retry)
        assertEquals(h.clock.nowMs + 30_000, retry.dueAt)
        assertNotNull(h.scheduler.retry)

        h.clock.advance(30_000)
        h.send(Event.RetryDue(retry.contactId))
        assertEquals(2, h.state.contactAttempts.size)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.clock.advance(30_000)
        h.send(Event.RetryDue(h.state.retry!!.contactId))
        assertEquals(3, h.state.contactAttempts.size)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        // Max 3 attempts: no 4th retry.
        assertNull(h.state.retry)
        assertTrue(h.policy.retryEligibility(h.state) is PolicyEngine.RetryDecision.NotEligible)
        assertFalse(h.policy.canCall(h.state))
    }

    @Test
    fun `retry not eligible while call active, after confirmation, after cancel, or without signal`() = runTest {
        val h = Harness()
        h.executor.run(call(ToolNames.CALL_DEMO_CONTACT, "contact_id" to "c_dispatch_beirut"))
        assertTrue(h.policy.retryEligibility(h.state) is PolicyEngine.RetryDecision.NotEligible)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 5))
        assertTrue(h.policy.retryEligibility(h.state) is PolicyEngine.RetryDecision.NotEligible)

        val h2 = Harness()
        h2.send(Event.CancelRetries)
        assertTrue((h2.policy.retryEligibility(h2.state) as PolicyEngine.RetryDecision.NotEligible).reason.contains("cancelled"))

        val h3 = Harness()
        h3.send(Event.SignalChanged(false))
        assertTrue((h3.policy.retryEligibility(h3.state) as PolicyEngine.RetryDecision.NotEligible).reason.contains("signal"))
    }

    @Test
    fun `ACCEPTED confirms help and cancels retries`() = runTest {
        val h = Harness(llm = null)
        h.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertNotNull(h.state.retry)
        h.clock.advance(30_000)
        h.send(Event.RetryDue(h.state.retry!!.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 12))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertNull(h.state.retry)
        assertNull(h.scheduler.retry)
        assertTrue(h.speaker.spoken.any { it.contains("help is confirmed") && it.contains("12") })
    }

    @Test
    fun `no signal sets PENDING_NO_SIGNAL and retries when signal returns`() = runTest {
        val h = Harness(llm = null)
        h.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.send(Event.SignalChanged(false))
        assertEquals(HelpStatus.PENDING_NO_SIGNAL, h.state.helpStatus)
        assertNull(h.scheduler.retry)
        h.clock.advance(60_000)
        h.send(Event.RetryDue()) // a stale alarm must not dial
        assertEquals(1, h.state.contactAttempts.size)
        h.send(Event.SignalChanged(true))
        assertEquals(2, h.state.contactAttempts.size)
        assertEquals(HelpStatus.ATTEMPTING, h.state.helpStatus)
    }

    @Test
    fun `contact preference DISPATCH then AMBULANCE then HOSPITAL, nearest first`() {
        val h = Harness()
        // Near Achrafieh: Metn dispatch is closer than Beirut dispatch, still both DISPATCH first.
        h.store.update { it.copy(location = Location(LocationStatus.RESOLVED, 33.889, 35.519)) }
        val ordered = h.policy.eligibleContacts(h.state)
        assertEquals(listOf(ContactType.DISPATCH, ContactType.DISPATCH, ContactType.AMBULANCE_SERVICE, ContactType.AMBULANCE_SERVICE, ContactType.HOSPITAL, ContactType.HOSPITAL), ordered.map { it.type })
        assertEquals("c_hosp_rizk", ordered.filter { it.type == ContactType.HOSPITAL }.first().id)
        h.store.update { it.copy(location = Location(LocationStatus.RESOLVED, 33.8995, 35.4810)) } // AUB main gate
        assertEquals("c_dispatch_beirut", h.policy.eligibleContacts(h.state).first().id)
    }

    @Test
    fun `skip contacts that already failed twice`() = runTest {
        val h = Harness()
        repeat(2) {
            h.executor.run(call(ToolNames.CALL_DEMO_CONTACT, "contact_id" to "c_dispatch_beirut"))
            h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        }
        assertTrue(h.policy.eligibleContacts(h.state).none { it.id == "c_dispatch_beirut" })
        assertEquals("c_dispatch_metn", h.policy.nextContact(h.state)!!.id)
    }

    @Test
    fun `location collection never blocks the call button or cards`() = runTest {
        val h = Harness()
        h.location.fix = null
        h.start()
        assertEquals(LocationStatus.UNKNOWN, h.state.location.status)
        assertNotNull(h.state.activeCardId) // card shown at start regardless of location
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.state.contactAttempts.size)
        assertEquals(1, h.dialer.dialed.size)
        assertNotNull(h.state.pendingQuestion) // outcome question shown
    }

    @Test
    fun `call help button re-asks outcome if call already active`() = runTest {
        val h = Harness()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.state.contactAttempts.size)
    }

    @Test
    fun `allowed actions follow state`() = runTest {
        val h = Harness()
        var a = h.policy.allowedActions(h.state)
        assertTrue(ToolNames.CALL_DEMO_CONTACT in a)
        assertTrue(ToolNames.REQUEST_LOCATION in a)
        assertFalse(ToolNames.REQUEST_CALL_OUTCOME in a)
        assertFalse(ToolNames.CANCEL_RETRY in a)
        h.executor.run(call(ToolNames.CALL_DEMO_CONTACT, "contact_id" to "c_dispatch_beirut"))
        a = h.policy.allowedActions(h.state)
        assertFalse(ToolNames.CALL_DEMO_CONTACT in a)
        assertTrue(ToolNames.REQUEST_CALL_OUTCOME in a)
        assertFalse(ToolNames.SCHEDULE_RETRY in a)
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED))
        a = h.policy.allowedActions(h.state)
        assertFalse(ToolNames.CALL_DEMO_CONTACT in a)
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        a = h.policy.allowedActions(h.state)
        assertEquals(setOf(ToolNames.GET_INCIDENT_STATE, ToolNames.GET_ALLOWED_ACTIONS, ToolNames.RECORD_OBSERVATION, ToolNames.BUILD_HANDOVER, ToolNames.SPEAK_HANDOVER), a)
    }
}
