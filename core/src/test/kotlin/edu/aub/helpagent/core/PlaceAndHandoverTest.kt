package edu.aub.helpagent.core

import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.handover.HandoverReader
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.testing.FakeSpeaker
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.testing.TEST_SETTINGS
import edu.aub.helpagent.core.tools.PlaceResolver
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlaceAndHandoverTest {
    private val landmarks = ConfigLoader.fromResources(TEST_SETTINGS).landmarks.landmarks

    @Test
    fun `place resolver handles exact, alias, embedded and ambiguous queries`() {
        assertEquals(listOf("l_jafet_library"), PlaceResolver.resolve("Jafet Library", landmarks).map { it.id })
        assertEquals(listOf("l_pigeon_rocks"), PlaceResolver.resolve("we are at raouche", landmarks).map { it.id })
        assertEquals(listOf("l_bliss_street"), PlaceResolver.resolve("I'm on Bliss street near the shops", landmarks).map { it.id })
        assertEquals(2, PlaceResolver.resolve("main gate", landmarks).size)
        assertEquals(2, PlaceResolver.resolve("the corniche", landmarks).size)
        assertTrue(PlaceResolver.resolve("somewhere on the moon", landmarks).isEmpty())
        assertTrue(PlaceResolver.resolve("", landmarks).isEmpty())
    }

    @Test
    fun `ambiguous landmark asks a clarification and the answer resolves it deterministically`() = runTest {
        val h = Harness()
        h.executor.run(ToolCall(ToolNames.RESOLVE_PLACE, buildJsonObject { put("query", JsonPrimitive("main gate")) }))
        assertEquals(LocationStatus.AMBIGUOUS, h.state.location.status)
        assertEquals(2, h.state.location.candidates.size)
        assertTrue(h.state.pendingQuestion!!.text.startsWith("Which one"))
        h.send(Event.UserSpeech("the LAU one"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals("l_lau_main_gate", h.state.location.placeId)
        assertTrue(h.state.observations.last().confirmed)
    }

    @Test
    fun `handover uses reported vs verified wording and lists unknowns`() = runTest {
        val h = Harness()
        h.location.fix = null
        h.start()
        h.executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive("man collapsed, breathing")); put("source", JsonPrimitive("USER")); put("confirmed", JsonPrimitive(false))
            put("field", JsonPrimitive("breathing")); put("value", JsonPrimitive("yes"))
        }))
        h.clock.advance(60_000)
        h.executor.run(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive("breathing slowed")); put("source", JsonPrimitive("USER")); put("confirmed", JsonPrimitive(true))
            put("field", JsonPrimitive("breathing")); put("value", JsonPrimitive("slow"))
        }))
        val report = HandoverBuilder(h.config).build(h.state, h.clock.now())
        val text = report.fullText()
        assertTrue(text.contains("Location unknown"))
        assertTrue(text.contains("(reported by user)"))
        assertTrue(text.contains("(verified by user)"))
        assertTrue(text.contains("breathing changed: yes"))
        assertTrue(text.contains("No actions were confirmed as done"))
        assertTrue(text.contains("Unknown: exact location, whether help is coming"))
        assertFalse(text.contains("ETA 5")) // nothing invented

        h.send(Event.Button(ButtonKind.DONE))
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 9))
        val r2 = HandoverBuilder(h.config).build(h.state, h.clock.now()).fullText()
        assertTrue(r2.contains("Confirmed done: Check scene is safe"))
        assertTrue(r2.contains("Help confirmed by Beirut Dispatch Center (demo), reported ETA 9 minutes"))
    }

    @Test
    fun `handover reader supports pause repeat more detail and correction`() = runTest {
        val h = Harness()
        h.start()
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED))
        assertTrue(h.speaker.spoken.any { it.startsWith("Incident started at") })
        val sp = FakeSpeaker()
        val reader = HandoverReader(sp)
        reader.load(HandoverBuilder(h.config).build(h.state, h.clock.now()))
        reader.speakNext(); reader.speakNext()
        reader.pause()
        assertEquals(null, reader.speakNext())
        val repeated = reader.repeat()
        assertTrue(repeated!!.startsWith("Location "))
        val detailed = reader.withMoreDetail()
        assertNotNull(detailed)
        assertTrue(reader.moreDetail)
        // Correction via speech while handover is active
        val before = h.state.observations.size
        h.send(Event.UserSpeech("correction: the person is 60 years old"))
        assertEquals(before + 1, h.state.observations.size)
        assertEquals("correction", h.state.observations.last().field)
    }
}
