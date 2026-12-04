package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rubric's full-credit recovery check, for this app: a late or repeated event after a
 * successful request must leave exactly one call, and the user must be able to confirm its status.
 * Same case as scenarios/guided/13_success_then_repeats.json.
 */
class RecoveryAfterSuccessTest {
    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    @Test
    fun `after help is confirmed, stale timers, signal changes and repeated Call help leave exactly one call`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("my friend fell and is not moving"))
        val call = h.state.activeCall!!
        h.send(Event.CallEnded(call.id, 52, 40))
        h.send(Event.UserSpeech("they accepted, the ambulance will be here in 10 minutes"))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        val spokenAtSuccess = h.speaker.spoken.size

        // Input: the late and repeated events.
        h.clock.advance(60_000)
        h.send(Event.RetryDue(call.contactId))
        h.send(Event.CallEnded(call.id, 52, 40)) // the call watcher reports the same call twice
        h.send(Event.CallOutcome(call.id, AttemptResult.NO_ANSWER)) // a stale outcome for the same call
        h.signal.available = false; h.send(Event.SignalChanged(false))
        h.signal.available = true; h.send(Event.SignalChanged(true)); h.send(Event.SignalChanged(true))
        h.send(Event.Button(ButtonKind.CALL_HELP)); h.send(Event.Button(ButtonKind.CALL_HELP))

        // Expected final state: one call, accepted, help still confirmed with the reported time, no retry queued.
        assertEquals(1, h.dialer.dialed.size, "${h.dialer.dialed}")
        assertEquals(listOf(AttemptResult.ACCEPTED), h.state.contactAttempts.map { it.result })
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
        assertEquals(10, h.state.etaMin)
        assertNull(h.state.retry)

        // Must not happen: a promise to call that will never be kept.
        val after = h.speaker.spoken.drop(spokenAtSuccess)
        assertTrue(after.none { "I'll call" in it }, "promised a call after help was confirmed: $after")

        // The user can confirm the status, by button and by asking.
        assertTrue(after.any { "Help is already on the way" in it }, "$after")
        val answer = StatusAnswers.progress(h.state, h.config, h.clock.now())
        assertTrue("on the way" in answer, answer)
    }
}
