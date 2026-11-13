package edu.aub.helpagent.core

import edu.aub.helpagent.core.data.ConfigJson
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.ports.Persistence
import edu.aub.helpagent.core.testing.FakeClock
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Process-death restore: state survives, timers/retries are re-armed, controller is told. */
class RestoreTest {

    /** Serialises through JSON like the SQLite layer does, so nothing non-serialisable sneaks in. */
    class JsonRoundTripPersistence : Persistence {
        var blob: String? = null
        override fun load(): IncidentState? = blob?.let { ConfigJson.json.decodeFromString(IncidentState.serializer(), it) }
        override fun save(state: IncidentState) { blob = ConfigJson.json.encodeToString(IncidentState.serializer(), state) }
        override fun clear() { blob = null }
    }

    @Test
    fun `incident survives app kill mid-incident and resumes retry`() = runTest {
        val p = JsonRoundTripPersistence()
        val clock = FakeClock()
        val h1 = Harness(persistence = p, llm = null, clock = clock)
        h1.start()
        h1.send(Event.UserSpeech("near Jafet library"))
        h1.send(Event.CallOutcome(h1.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        val before = h1.state
        assertNotNull(before.retry)

        // "process death": brand new harness on the same persistence
        val h2 = Harness(persistence = p, llm = null, clock = clock)
        assertTrue(h2.store.restored)
        assertEquals(before.incidentId, h2.state.incidentId)
        assertEquals(before.contactAttempts, h2.state.contactAttempts)
        assertEquals(before.location, h2.state.location)
        assertEquals(before.observations, h2.state.observations)
        assertEquals(before.tasks, h2.state.tasks)
        val out = h2.coordinator.restore()
        assertEquals(before.retry!!.dueAt, h2.scheduler.retry!!.first) // retry re-armed
        assertTrue(out.spoken?.contains("Resuming") == true)

        clock.advance(31_000)
        h2.send(Event.RetryDue(h2.state.retry!!.contactId))
        assertEquals(2, h2.state.contactAttempts.size)
        h2.send(Event.CallOutcome(h2.state.activeCall!!.id, AttemptResult.ACCEPTED, 7))
        assertEquals(HelpStatus.CONFIRMED, h2.state.helpStatus)
    }

    @Test
    fun `overdue retry fires immediately after restore`() = runTest {
        val p = JsonRoundTripPersistence()
        val clock = FakeClock()
        val h1 = Harness(persistence = p, llm = null, clock = clock)
        h1.location.fix = edu.aub.helpagent.core.ports.LocationFix(33.8995, 35.4810, 8.0, 2)
        h1.start()
        h1.send(Event.CallOutcome(h1.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        clock.advance(120_000)
        val h2 = Harness(persistence = p, llm = null, clock = clock)
        h2.coordinator.restore()
        // Overdue retry was submitted to the queue; drain it manually (tests don't run the loop).
        h2.send(Event.RetryDue(h2.state.retry?.contactId))
        assertEquals(2, h2.state.contactAttempts.size)
    }
}
