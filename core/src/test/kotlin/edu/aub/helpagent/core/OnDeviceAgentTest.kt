package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FakeLlmClient
import edu.aub.helpagent.core.agent.OnDeviceAgent
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The phone-sized agent: the model interprets speech, the policy sequences the rest. */
class OnDeviceAgentTest {
    private fun setup(vararg replies: String): Triple<Harness, OnDeviceAgent, FakeLlmClient> {
        val h = Harness(llm = null)
        h.location.fix = null
        val llm = FakeLlmClient(replies.toList())
        return Triple(h, OnDeviceAgent(llm, h.prompts, h.executor, h.ctx), llm)
    }

    @Test
    fun `model extracts the place and the policy then calls`() = runTest {
        val (h, agent, llm) = setup("""```json
{"tool":"resolve_place","args":{"query":"jafet library"}}""")
        h.start()
        val out = agent.handle(Event.UserSpeech("a man collapsed near Jafet library"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(0, out.invalidOutputs)
        assertTrue(llm.prompts.single().user.length < 900, "prompt must stay small")
    }

    @Test
    fun `reported fact is stored unconfirmed with defaults filled in`() = runTest {
        val (h, agent, _) = setup("""{"tool":"record_observation","args":{"text":"he was bleeding a bit"}}""")
        h.start()
        agent.handle(Event.UserSpeech("he is bleeding"))
        val o = h.state.observations.single { it.text == "he is bleeding" }
        assertTrue(!o.confirmed)
        assertEquals(LocationStatus.UNKNOWN, h.state.location.status, "a fact must not be mistaken for a landmark: ${h.state.location}")
    }

    @Test
    fun `invented tool or garbage never runs - the sentence is kept as an observation`() = runTest {
        for (reply in listOf("""{"tool":"resolve_place","args":{"query":"the stadium"}}""", """{"tool":"respond_to_emergency","args":{"need":"x"}}""", """{"tool":"call_demo_contact","args":{"contact_id":"c_dispatch_beirut"}}""", "he is breathing")) {
            val (h, agent, _) = setup(reply)
            h.start()
            val out = agent.handle(Event.UserSpeech("he is breathing"))
            assertEquals(1, out.invalidOutputs)
            assertEquals(0, h.dialer.dialed.size)
            assertEquals(LocationStatus.UNKNOWN, h.state.location.status, "a place the user never said must not become the location")
            assertTrue(h.state.observations.any { it.text == "he is breathing" && !it.confirmed })
        }
    }

    @Test
    fun `question is answered from the record and nothing else happens`() = runTest {
        val (h, agent, _) = setup("""{"tool":"say","args":{"text":"I do not know yet."}}""")
        h.start()
        val out = agent.handle(Event.UserSpeech("how long will it take"))
        // The model only flags a question; the answer is built from the incident record.
        assertTrue("not confirmed" in out.spoken!!, out.spoken)
        assertEquals(0, h.dialer.dialed.size)
    }

    @Test
    fun `place missed by the model is still found when the app had asked where the user is`() = runTest {
        val (h, agent, _) = setup("""{"tool":"record_observation","args":{"text":"x"}}""")
        h.start()
        agent.handle(Event.UserSpeech("a man collapsed near Jafet library, he is breathing"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertTrue(h.state.observations.any { it.text.startsWith("a man collapsed") })
    }

    @Test
    fun `echoed sentence is recorded as a fact instead of being spoken back`() = runTest {
        val (h, agent, _) = setup("""{"say":"he stopped responding"}""")
        h.start()
        val out = agent.handle(Event.UserSpeech("he stopped responding"))
        assertTrue(h.state.observations.any { it.text == "he stopped responding" })
        assertTrue(out.spoken != "he stopped responding")
    }
}
