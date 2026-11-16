package edu.aub.helpagent.core

import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.testing.action
import edu.aub.helpagent.core.testing.say
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** M3: the full loop with a scripted LLM. */
class AgentFlowTest {

    @Test
    fun `no GPS - ask - ambiguous landmark - clarify - contacts - call - outcome - retry - accepted - cancel retries`() = runTest {
        val h = Harness()
        h.location.fix = null
        val llm = h.fakeLlm

        // Start: agent reads location, finds none, asks user.
        llm.enqueue(action("get_location"), action("request_location", "prompt" to "Where are you? Name a landmark."))
        val o1 = h.start()
        assertEquals(2, o1.steps)
        assertEquals("LOCATION", h.state.pendingQuestion!!.kind.name)

        // User answers with an ambiguous landmark -> tool asks which one (terminal via pendingQuestion).
        llm.enqueue(action("resolve_place", "query" to "main gate"), say("Which main gate?"))
        h.send(Event.UserSpeech("I'm at the main gate"))
        assertEquals(LocationStatus.AMBIGUOUS, h.state.location.status)

        // Clarification is resolved deterministically, then agent finds contacts and calls.
        llm.enqueue(
            action("find_assistance_contacts", "need" to "ambulance"),
            action("call_demo_contact", "contact_id" to "c_dispatch_beirut"),
            action("request_call_outcome", "attempt_id" to "att-1"),
        )
        h.send(Event.UserSpeech("the AUB one"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals("l_aub_main_gate", h.state.location.placeId)
        assertEquals(1, h.dialer.dialed.size)
        assertEquals("CALL_OUTCOME", h.state.pendingQuestion!!.kind.name)

        // No answer -> policy schedules retry; agent just acknowledges.
        llm.enqueue(say("No answer. I will retry in 30 seconds."))
        h.send(Event.UserSpeech("nobody answered"))
        assertEquals(AttemptResult.NO_ANSWER, h.state.contactAttempts[0].result)
        assertNotNull(h.state.retry)
        assertEquals(HelpStatus.ATTEMPTING, h.state.helpStatus)

        // Retry fires (deterministic): dials next contact and asks the outcome.
        h.clock.advance(30_000)
        h.send(Event.RetryDue(h.state.retry!!.contactId))
        assertEquals(2, h.state.contactAttempts.size)
        assertNull(h.state.retry)

        // Accepted with ETA -> confirmed, retries cancelled; agent shows the waiting card.
        llm.enqueue(action("show_card", "card_id" to "waiting_for_help"), say("Help is coming in ten minutes."))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertEquals(10, h.state.etaMin)
        assertNull(h.scheduler.retry)
        assertEquals("waiting_for_help", h.state.activeCardId)
        assertTrue(h.state.tasks.none { it.status == TaskStatus.DONE })
        // The LLM may not call again after confirmation.
        assertTrue("call_demo_contact" !in h.policy.allowedActions(h.state))
    }

    @Test
    fun `agent is told not to re-ask confirmed facts and prompt lists only allowed tools`() = runTest {
        val h = Harness()
        h.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.9, 35.48, 12.0, 3)
        h.fakeLlm.enqueue(action("get_location"), say("Got your position."))
        h.start()
        val p = h.fakeLlm.prompts.last().user
        assertTrue(p.contains("GPS_FIX"))
        assertTrue(p.contains("{\"tool\":\"call_demo_contact\""))
        assertTrue(!p.contains("{\"tool\":\"request_call_outcome\""))
        assertTrue(h.prompts.systemPrompt.contains("Never give medical instructions"))
        assertTrue(h.prompts.systemPrompt.contains("Do not re-ask facts marked [confirmed]"))
    }

    @Test
    fun `something changed records the change then agent interprets it`() = runTest {
        val h = Harness()
        h.start()
        h.send(Event.Button(ButtonKind.SOMETHING_CHANGED))
        assertTrue(h.state.awaitingChangeDescription)
        h.fakeLlm.enqueue(action("record_observation", "text" to "person stopped responding", "field" to "responsive", "value" to "no", "source" to "USER", "confirmed" to true), action("show_card", "card_id" to "responsiveness"), say("Check if they respond."))
        h.send(Event.UserSpeech("he stopped responding"))
        assertTrue(h.state.observations.any { it.field == "change" })
        assertTrue(h.state.observations.any { it.field == "responsive" })
        assertEquals("responsiveness", h.state.activeCardId)
    }

    @Test
    fun `user cancels retries`() = runTest {
        val h = Harness(llm = null)
        h.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertNotNull(h.state.retry)
        h.send(Event.Button(ButtonKind.CANCEL))
        assertNull(h.state.retry)
        assertTrue(h.state.retryCancelledByUser)
        h.clock.advance(60_000)
        h.send(Event.RetryDue("c_dispatch_metn"))
        assertEquals(1, h.state.contactAttempts.size)
        // Manual call still works.
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(2, h.state.contactAttempts.size)
    }
}
