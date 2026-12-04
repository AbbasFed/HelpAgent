package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things that go wrong in real use: odd input, impatient tapping, events out of order or too late. */
class EdgeCaseTest {
    private fun app(settings: edu.aub.helpagent.core.data.Settings = TEST_SETTINGS.copy(explainFirst = true), gps: Boolean = true): Harness =
        Harness(config = ConfigLoader.fromResources(settings), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = if (gps) LocationFix(33.8995, 35.4810, 8.0, 2) else null }

    private suspend fun Harness.started(): Harness { start(); send(Event.UserSpeech("he fell")); return this }

    @Test
    fun `empty, blank and very long input never crash and never call by themselves`() = runTest {
        val h = app(); h.start()
        for (text in listOf("", "   ", "?", "....", "\n\n", "a".repeat(5000), "😀😀😀", "\"quoted\" {json} <tag>")) h.send(Event.UserSpeech(text))
        assertTrue(h.state.journal.none { it.type == "error" }, h.state.journal.filter { it.type == "error" }.toString())
        assertTrue(h.state.observations.all { it.text.isNotBlank() }, "blank input must not be stored as an observation")
    }

    @Test
    fun `blank first message does not count as an explanation`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("   "))
        assertTrue(!h.state.described)
        assertEquals(0, h.dialer.dialed.size)
    }

    @Test
    fun `pressing Call help again and again places one call`() = runTest {
        val h = app(); h.start()
        repeat(5) { h.send(Event.Button(ButtonKind.CALL_HELP)) }
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(1, h.state.contactAttempts.size)
    }

    @Test
    fun `never more than the allowed number of calls, whatever is pressed`() = runTest {
        // Only when policy.json sets a limit (there is none by default).
        val h = Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)).let { c -> c.copy(policy = c.policy.copy(retry = c.policy.retry.copy(maxAttemptsTotal = 3))) },
            llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) }).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }.started()
        repeat(8) {
            h.state.activeCall?.let { a -> h.send(Event.CallOutcome(a.id, AttemptResult.NO_ANSWER)) }
            h.clock.advance(31_000)
            h.send(Event.RetryDue(h.state.retry?.contactId))
            h.send(Event.Button(ButtonKind.CALL_HELP))
        }
        assertTrue(h.dialer.dialed.size <= 3, "dialled ${h.dialer.dialed.size} times")
        assertTrue(h.dialer.dialed.all { it in TEST_SETTINGS.allowedNumbers })
    }

    @Test
    fun `late and duplicate call events are ignored`() = runTest {
        val h = app().started()
        val id = h.state.activeCall!!.id
        h.send(Event.CallOutcome(id, AttemptResult.ACCEPTED, 10))
        // The phone reports the same call again, a stale "no answer" arrives, and an unknown call ends.
        h.send(Event.CallEnded(id, totalS = 20, connectedS = 0))
        h.send(Event.CallOutcome(id, AttemptResult.NO_ANSWER))
        h.send(Event.CallEnded("att-does-not-exist", 5, 0))
        h.send(Event.CallOutcome("att-does-not-exist", AttemptResult.ACCEPTED, 3))
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus, "a confirmed incident must stay confirmed")
        assertEquals(10, h.state.etaMin)
        assertNull(h.state.retry)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `a retry that fires after help is confirmed, cancelled or handed over does not dial`() = runTest {
        val confirmed = app().started()
        confirmed.send(Event.CallOutcome(confirmed.state.activeCall!!.id, AttemptResult.ACCEPTED, 5))
        confirmed.send(Event.RetryDue(null))
        assertEquals(1, confirmed.dialer.dialed.size)

        val cancelled = app().started()
        cancelled.send(Event.CallOutcome(cancelled.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        cancelled.send(Event.Button(ButtonKind.CANCEL))
        cancelled.clock.advance(60_000); cancelled.send(Event.RetryDue(null))
        assertEquals(1, cancelled.dialer.dialed.size)

        val closed = app().started()
        closed.send(Event.CallOutcome(closed.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        closed.send(Event.Button(ButtonKind.RESPONDER_ARRIVED)); closed.send(Event.Button(ButtonKind.HANDED_OVER))
        closed.clock.advance(60_000); closed.send(Event.RetryDue(null)); closed.send(Event.Button(ButtonKind.CALL_HELP)); closed.send(Event.SignalChanged(true))
        assertEquals(1, closed.dialer.dialed.size, "nothing may be dialled once the incident is handed over")
        // Found on the phone: signal returning on a closed incident announced "the signal is back" and logged a retry.
        val spokenBefore = closed.speaker.spoken.size; val journalBefore = closed.state.journal.count { it.type == "retry" }
        closed.send(Event.SignalChanged(false)); closed.send(Event.SignalChanged(true))
        assertEquals(spokenBefore, closed.speaker.spoken.size, "a closed incident must stay silent")
        assertEquals(journalBefore, closed.state.journal.count { it.type == "retry" })
    }

    @Test
    fun `after handover, talking and tapping change nothing important`() = runTest {
        val h = app().started()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 5))
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED)); h.send(Event.Button(ButtonKind.HANDED_OVER))
        val dialled = h.dialer.dialed.size
        h.send(Event.UserSpeech("he is not breathing")); h.send(Event.TopicChosen("burn")); h.send(Event.Button(ButtonKind.DONE)); h.send(Event.TimerFinished("eta_check_5min"))
        assertEquals(IncidentPhase.HANDED_OVER, h.state.phase)
        assertEquals(dialled, h.dialer.dialed.size)
        assertEquals(HelpStatus.CONFIRMED, h.state.helpStatus)
    }

    @Test
    fun `losing signal during a call and getting it back does not dial twice`() = runTest {
        val h = app().started()
        h.send(Event.SignalChanged(false)); h.send(Event.SignalChanged(true)); h.send(Event.SignalChanged(false)); h.send(Event.SignalChanged(true))
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(1, h.state.contactAttempts.count { it.isActive })
    }

    @Test
    fun `no test numbers configured means no call, a clear message and no crash`() = runTest {
        val h = app(settings = TEST_SETTINGS.copy(testNumbers = emptyMap(), explainFirst = true)); h.start()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(0, h.dialer.dialed.size)
        assertTrue(h.state.journal.none { it.type == "error" })
        assertTrue(h.speaker.spoken.any { "contact" in it.lowercase() || "call" in it.lowercase() }, h.speaker.spoken.toString())
    }

    @Test
    fun `an emergency number in the settings is refused even when the user presses Call help`() = runTest {
        for (bad in listOf("112", "140", "911", "+961112", "175")) {
            val h = app(settings = TEST_SETTINGS.copy(testNumbers = mapOf("test1" to bad, "test2" to bad, "test3" to bad), explainFirst = true)); h.start()
            h.send(Event.Button(ButtonKind.CALL_HELP)); h.send(Event.UserSpeech("he fell"))
            assertEquals(0, h.dialer.dialed.size, "dialled $bad")
        }
    }

    @Test
    fun `unknown timer, unknown helper and helper events without a session are harmless`() = runTest {
        val h = app().started()
        h.send(Event.TimerFinished("no_such_timer")); h.send(Event.HelperUpdate("ghost", "task-99", TaskStatus.DONE)); h.send(Event.HelperLeft("ghost")); h.send(Event.HelperJoined("h1", ""))
        assertTrue(h.state.journal.none { it.type == "error" }, h.state.journal.filter { it.type == "error" }.toString())
        assertTrue(h.state.tasks.none { it.id == "task-99" })
    }

    @Test
    fun `a helper cannot complete a task that is not theirs`() = runTest {
        val h = app().started()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 5))
        val mine = h.state.tasks.firstOrNull { it.assignee == "user" } ?: return@runTest
        h.send(Event.HelperJoined("stranger", "X"))
        h.send(Event.HelperUpdate("stranger", mine.id, TaskStatus.DONE))
        val after = h.state.tasks.first { it.id == mine.id }
        assertTrue(after.status != TaskStatus.DONE || after.assignee == "stranger", "a task assigned to the user was completed by another helper: $after")
    }

    @Test
    fun `starting a new incident clears the old one completely`() = runTest {
        val h = app().started()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 5))
        val oldId = h.state.incidentId
        h.store.reset(); h.start()
        assertTrue(h.state.incidentId != oldId)
        assertEquals(HelpStatus.NOT_STARTED, h.state.helpStatus)
        assertTrue(h.state.contactAttempts.isEmpty() && !h.state.described)
        assertTrue(h.state.observations.none { it.source == edu.aub.helpagent.core.model.ObservationSource.USER }, "what the user said in the old incident must be gone")
        assertNull(h.state.etaMin)
    }

    @Test
    fun `arrival time out of range or attached to a non-acceptance is dropped`() = runTest {
        val h = app().started()
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER, 10))
        assertNull(h.state.etaMin, "a call nobody answered cannot have an arrival time")
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, -5))
        assertTrue(h.state.etaMin == null || h.state.etaMin!! > 0, "negative arrival time stored: ${h.state.etaMin}")
    }
}
