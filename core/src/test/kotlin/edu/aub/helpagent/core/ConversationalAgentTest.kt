package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.ConversationalAgent
import edu.aub.helpagent.core.agent.FakeLlmClient
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Free conversation: the model talks, the record and the policy stay in charge of facts and actions. */
class ConversationalAgentTest {
    private fun setup(vararg replies: String): Triple<Harness, ConversationalAgent, FakeLlmClient> {
        val h = Harness(llm = null)
        h.location.fix = null
        val llm = FakeLlmClient(replies.toList())
        return Triple(h, ConversationalAgent(llm, h.executor, h.ctx), llm)
    }

    @Test
    fun `reply is the model's words, the sentence is recorded, and the policy still places the call`() = runTest {
        val (h, agent, llm) = setup("Press firmly on the wound with a clean cloth and keep pressing. I am getting help to Jafet Library now.")
        h.start()
        val out = agent.handle(Event.UserSpeech("we are at Jafet library and he is bleeding from the arm"))
        assertTrue(out.spoken!!.startsWith("Press firmly"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertTrue(h.state.observations.any { it.text.contains("bleeding from the arm") && !it.confirmed })
        assertEquals(1, h.dialer.dialed.size, "calling is the policy's job and must still happen")
        val request = llm.prompts.single()
        assertTrue("Jafet Library" in request.user && "NOT confirmed" in request.user, "facts must come from the record")
        assertTrue("do not suggest any medicine" in request.system)
        assertEquals(h.state.incidentId, request.conversationId)
    }

    @Test
    fun `a sentence claiming help is coming is dropped when the record does not say so`() = runTest {
        val (h, agent, _) = setup("Keep pressing on the wound. Help is on the way and will arrive in 5 minutes. Stay with him.")
        h.start()
        val out = agent.handle(Event.UserSpeech("he is bleeding"))
        assertTrue("Keep pressing" in out.spoken!! && "Stay with him" in out.spoken!!)
        assertTrue("on the way" !in out.spoken!! && "5 minutes" !in out.spoken!!, out.spoken)
        assertTrue(h.speaker.spoken.none { "on the way" in it })
    }

    @Test
    fun `model text is made safe to speak`() {
        val raw = "**Okay.** Keep pressing.\n\n- Stay calm.\nBystander: thanks\nAssistant: more"
        assertEquals("Okay. Keep pressing. - Stay calm.", ConversationalAgent.clean(raw))
        assertEquals(4, Regex("[.!?]").findAll(ConversationalAgent.clean("One. Two. Three. Four. Five. Six.")).count())
    }

    @Test
    fun `model failure falls back to an answer from the record and nothing breaks`() = runTest {
        val h = Harness(llm = null); h.location.fix = null
        val broken = object : LlmClient {
            override val id = "broken"
            override suspend fun complete(request: LlmRequest): LlmResponse = error("out of memory")
        }
        h.start()
        val out = ConversationalAgent(broken, h.executor, h.ctx).handle(Event.UserSpeech("how long will it take"))
        assertTrue("not confirmed" in out.spoken!!, out.spoken)
        assertEquals(1, out.invalidOutputs)
    }

    @Test
    fun `photo is described by the model, stored as unverified, and passed to the model as an image`() = runTest {
        val (h, agent, llm) = setup("I can see a deep cut on the forearm. Press on it firmly with a clean cloth.")
        h.start()
        val out = agent.handle(Event.UserPhoto("/data/photos/1.jpg"))
        assertTrue("deep cut" in out.spoken!!)
        assertEquals("/data/photos/1.jpg", llm.prompts.single().imagePath)
        assertTrue(h.state.observations.any { it.text.startsWith("photo, as described by the assistant") && !it.confirmed })
    }

    @Test
    fun `ambiguous landmark waits for the user instead of chatting`() = runTest {
        val (h, agent, llm) = setup("unused")
        h.start()
        agent.handle(Event.UserSpeech("I am at the main gate"))
        assertEquals(LocationStatus.AMBIGUOUS, h.state.location.status)
        assertTrue(llm.prompts.isEmpty())
        assertEquals(0, h.dialer.dialed.size)
    }

    @Test
    fun `life-threatening sign gets the fixed line at once, without the model`() = runTest {
        val (h, agent, llm) = setup("unused")
        h.start()
        val out = agent.handle(Event.UserSpeech("he just closed his eyes and is not answering me"))
        assertTrue("Tap both shoulders" in out.spoken!!, out.spoken)
        assertTrue(llm.prompts.isEmpty(), "must not wait for or depend on the model")
        assertTrue(h.state.observations.any { "not answering" in it.text })
        assertTrue("chest compressions" in agent.handle(Event.UserSpeech("I think he stopped breathing")).spoken!!)
    }

    @Test
    fun `vague reassurance is dropped too`() = runTest {
        val (h, agent, _) = setup("It's just a matter of minutes, folks. Keep him still.")
        h.start()
        val out = agent.handle(Event.UserSpeech("how long until help arrives"))
        assertTrue("matter of minutes" !in out.spoken!! && "Keep him still" in out.spoken!! && "not confirmed" in out.spoken!!.lowercase() || "no phone" in out.spoken!!.lowercase() || "Tap Call help" in out.spoken!!, out.spoken)
        assertTrue("matter of minutes" !in out.spoken!!)
    }
}
