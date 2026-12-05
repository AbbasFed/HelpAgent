package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.ports.Persistence
import edu.aub.helpagent.core.store.IncidentCodec
import edu.aub.helpagent.core.testing.FakeClock
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app being closed (or killed by the phone) in the middle of an incident and opened again.
 * Storage goes through the same JSON encoding the app writes to SQLite.
 */
class PersistenceRestoreTest {

    /** Saves the way the app does; [check] verifies that every save reads back exactly. */
    class CodecPersistence(private val check: Boolean = false) : Persistence {
        var blob: String? = null
        val mismatches = mutableListOf<String>()
        var saves = 0
        override fun load(): IncidentState? = IncidentCodec.decode(blob)
        override fun save(state: IncidentState) {
            blob = IncidentCodec.encode(state); saves++
            if (check && IncidentCodec.decode(blob) != state) mismatches += state.journal.lastOrNull()?.text ?: "?"
        }
        override fun clear() { blob = null }
    }

    private val clock = FakeClock()

    private fun app(p: Persistence, gps: Boolean = true): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), persistence = p, llm = null, clock = clock,
            controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = if (gps) LocationFix(33.8995, 35.4810, 8.0, 2) else null }

    private suspend fun Harness.tool(name: String, vararg args: Pair<String, String>) =
        executor.run(ToolCall(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    @Test
    fun `every change during a whole incident is saved and reads back exactly`() = runTest {
        val p = CodecPersistence(check = true)
        val h = app(p, gps = false)
        h.start()
        h.send(Event.UserSpeech("my friend collapsed and is bleeding from his arm"))
        h.send(Event.UserSpeech("we are at Jafet library"))
        h.send(Event.CallEnded(h.state.activeCall!!.id, 25, 0))
        clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.CallEnded(h.state.activeCall!!.id, 60, 40))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 9))
        h.tool(ToolNames.START_TIMER, "timer_id" to "check_in_2min")
        h.send(Event.GuideOpened("heavy_bleeding"))
        h.send(Event.Button(ButtonKind.SOMETHING_CHANGED)); h.send(Event.UserSpeech("he is pale and sweating"))
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED))
        h.send(Event.UserSpeech("correction: he is 45 years old"))
        h.send(Event.Button(ButtonKind.HANDED_OVER))
        assertTrue(p.saves > 20)
        assertTrue(p.mismatches.isEmpty(), "these saves did not read back identically: ${p.mismatches}")
    }

    @Test
    fun `after a restart, automatic calls the user stopped stay stopped`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        h1.send(Event.CallOutcome(h1.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        assertNotNull(h1.state.retry)
        h1.send(Event.Button(ButtonKind.CANCEL))

        val h2 = app(p); h2.coordinator.restore()
        assertNull(h2.scheduler.retry, "a retry was armed again after the user stopped it")
        assertTrue(h2.state.retryCancelledByUser)
        // A stale alarm from before the restart still goes off.
        clock.advance(60_000); h2.send(Event.RetryDue(null))
        assertEquals(0, h2.dialer.dialed.size, "called after the user stopped automatic calls")
    }

    @Test
    fun `after a restart, confirmed help stays confirmed and nobody is called`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        h1.send(Event.CallOutcome(h1.state.activeCall!!.id, AttemptResult.ACCEPTED, 12))

        val h2 = app(p); h2.coordinator.restore()
        assertEquals(HelpStatus.CONFIRMED, h2.state.helpStatus)
        assertEquals(12, h2.state.etaMin)
        assertEquals(0, h2.dialer.dialed.size)
        assertNull(h2.scheduler.retry)
    }

    @Test
    fun `after a restart, a handed-over incident stays closed and silent`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        h1.send(Event.CallOutcome(h1.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h1.send(Event.Button(ButtonKind.HANDED_OVER))

        val h2 = app(p); h2.coordinator.restore()
        assertEquals(IncidentPhase.HANDED_OVER, h2.state.phase)
        assertTrue(h2.speaker.spoken.isEmpty(), "a closed incident spoke after restart: ${h2.speaker.spoken}")
        assertEquals(0, h2.dialer.dialed.size)
        assertNull(h2.scheduler.retry)
        assertTrue(h2.scheduler.timers.isEmpty())
    }

    @Test
    fun `a restart during a call keeps the question open and applies the answer to that same call`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        val call = h1.state.activeCall!!
        assertEquals(QuestionKind.CALL_OUTCOME, h1.state.pendingQuestion?.kind)

        val h2 = app(p); h2.coordinator.restore()
        assertEquals(0, h2.dialer.dialed.size, "the restart placed a second call while the first one was open")
        assertEquals(QuestionKind.CALL_OUTCOME, h2.state.pendingQuestion?.kind)
        h2.send(Event.CallOutcome(call.id, AttemptResult.ACCEPTED, 7))
        assertEquals(HelpStatus.CONFIRMED, h2.state.helpStatus)
        assertEquals(1, h2.state.contactAttempts.size)
    }

    @Test
    fun `an incident saved by a version that still had bystander helpers loads after the update`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        val saved = Json.parseToJsonElement(p.blob!!).jsonObject
        // The fields and the observation source that older versions wrote for helpers recruited by text message.
        p.blob = JsonObject(saved + mapOf(
            "helpers" to Json.parseToJsonElement("""[{"id":"sms:+96171000001","name":"Rami","joinedAt":0,"lastHeartbeat":0,"status":"ACTIVE"}]"""),
            "helperSession" to Json.parseToJsonElement("""{"ssid":"sms","passphrase":"","url":"sms:+96176000000","startedAt":0,"wanted":1}"""),
            "helperOffers" to Json.parseToJsonElement("""["task-1"]"""),
            "observations" to JsonArray(saved.getValue("observations").jsonArray +
                Json.parseToJsonElement("""{"id":"obs-old","text":"he is breathing","source":"HELPER","confirmed":false,"timestamp":0}""")),
        )).toString()

        val h2 = app(p); h2.coordinator.restore()
        assertEquals(h1.state.incidentId, h2.state.incidentId, "the saved incident was dropped")
        assertEquals(h1.state.contactAttempts, h2.state.contactAttempts)
        assertTrue(h2.state.observations.any { it.id == "obs-old" })
    }

    @Test
    fun `running timers are re-armed at their original end time, finished ones are not`() = runTest {
        val p = CodecPersistence()
        val h1 = app(p); h1.start(); h1.send(Event.UserSpeech("he fell"))
        h1.tool(ToolNames.START_TIMER, "timer_id" to "check_in_2min")
        h1.tool(ToolNames.START_TIMER, "timer_id" to "eta_check_5min")
        h1.send(Event.TimerFinished("check_in_2min"))
        val endsAt = h1.state.timers.first { it.timerId == "eta_check_5min" }.endsAt
        clock.advance(10_000)

        val h2 = app(p); h2.coordinator.restore()
        assertEquals(mapOf("eta_check_5min" to endsAt), h2.scheduler.timers.toMap())
    }

    @Test
    fun `unreadable saved data starts a fresh incident instead of crashing`() {
        val good = IncidentCodec.encode(IncidentState("inc-1", 5L))
        for (bad in listOf("", "{", "not json", good.take(good.length / 2), "{\"incidentId\": 3}")) {
            assertNull(IncidentCodec.decode(bad), "accepted '$bad'")
            val p = CodecPersistence().also { it.blob = bad }
            val h = app(p)
            assertFalse(h.store.restored)
            assertEquals(IncidentPhase.ACTIVE, h.state.phase)
            assertTrue(h.state.contactAttempts.isEmpty())
        }
    }

    @Test
    fun `an incident saved by an older version of the app still loads`() {
        val full = IncidentCodec.encode(IncidentState("inc-1", 5L, described = true))
        // Fields added in later versions are missing from older saves.
        val old = JsonObject(edu.aub.helpagent.core.data.ConfigJson.json.parseToJsonElement(full).jsonObject - setOf("described", "suggestedTopicId", "awaitingChangeDescription"))
        val loaded = IncidentCodec.decode(old.toString())
        assertNotNull(loaded)
        assertEquals("inc-1", loaded.incidentId)
        assertNull(loaded.suggestedTopicId)
    }
}
