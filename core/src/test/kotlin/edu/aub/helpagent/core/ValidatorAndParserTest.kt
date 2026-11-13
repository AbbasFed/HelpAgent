package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.AgentOutput
import edu.aub.helpagent.core.agent.AgentOutputParser
import edu.aub.helpagent.core.agent.ParseResult
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.testing.action
import edu.aub.helpagent.core.testing.say
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.tools.Validation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ValidatorAndParserTest {

    @Test
    fun `validator rejects unknown, disallowed and malformed calls`() {
        val h = Harness()
        val allowed = h.policy.allowedActions(h.state)
        assertTrue(h.validator.validate(ToolCall("launch_rocket"), allowed) is Validation.Rejected)
        assertTrue(h.validator.validate(ToolCall(ToolNames.REQUEST_CALL_OUTCOME, buildJsonObject { put("attempt_id", JsonPrimitive("x")) }), allowed) is Validation.Rejected)
        assertTrue(h.validator.validate(ToolCall(ToolNames.SHOW_CARD), allowed) is Validation.Rejected) // missing card_id
        assertTrue(h.validator.validate(ToolCall(ToolNames.SHOW_CARD, buildJsonObject { put("card_id", buildJsonArray { }) }), allowed) is Validation.Rejected)
        assertTrue(h.validator.validate(ToolCall(ToolNames.RECORD_OBSERVATION, buildJsonObject {
            put("text", JsonPrimitive("x")); put("source", JsonPrimitive("ALIEN")); put("confirmed", JsonPrimitive(false))
        }), allowed) is Validation.Rejected)
        assertTrue(h.validator.validate(ToolCall(ToolNames.SCHEDULE_RETRY, buildJsonObject { put("after_s", JsonPrimitive("soon")) }), allowed + ToolNames.SCHEDULE_RETRY) is Validation.Rejected)
        assertEquals(Validation.Ok, h.validator.validate(ToolCall(ToolNames.SHOW_CARD, buildJsonObject { put("card_id", JsonPrimitive("scene_safety")) }), allowed))
    }

    @Test
    fun `rejections are returned to the agent as observations and logged`() = runTest {
        val h = Harness()
        h.fakeLlm.enqueue(action("request_call_outcome", "attempt_id" to "nope"), say("ok"))
        val out = h.start()
        assertEquals(1, out.rejectedCalls)
        assertTrue(h.fakeLlm.prompts[1].user.contains("not allowed"))
        assertEquals("rejected: tool 'request_call_outcome' is not allowed in the current state; allowed: " , h.stepLogger.records[0].validation.substringBefore(ToolNames.GET_INCIDENT_STATE))
    }

    @Test
    fun `parser accepts action and say, rejects everything else`() {
        val a = AgentOutputParser.parse("""Sure! ```json {"thought":"x","action":{"tool":"show_card","args":{"card_id":"scene_safety"}}} ```""")
        assertTrue(a is ParseResult.Ok && a.output is AgentOutput.Action)
        assertEquals("show_card", ((a as ParseResult.Ok).output as AgentOutput.Action).call.tool)
        val s = AgentOutputParser.parse("""{"thought":"x","say":"Where are you?"}""")
        assertTrue(s is ParseResult.Ok && s.output is AgentOutput.Say)
        assertTrue(AgentOutputParser.parse("I will call help now") is ParseResult.Invalid)
        assertTrue(AgentOutputParser.parse("""{"thought":"x"}""") is ParseResult.Invalid)
        assertTrue(AgentOutputParser.parse("""{"say":"a","action":{"tool":"x"}}""") is ParseResult.Invalid)
        assertTrue(AgentOutputParser.parse("""{"action":"show_card"}""") is ParseResult.Invalid)
        assertTrue(AgentOutputParser.parse("""{"action":{"tool":"show_card","args":[1]}}""") is ParseResult.Invalid)
        val long = AgentOutputParser.parse("""{"say":"${(1..40).joinToString(" ") { "w$it" }}"}""") as ParseResult.Ok
        assertTrue((long.output as AgentOutput.Say).text.split(" ").size <= AgentOutputParser.MAX_SAY_WORDS + 1)
    }

    @Test
    fun `one repair attempt then invalid counts`() = runTest {
        val h = Harness()
        h.fakeLlm.enqueue("garbage", say("Hello"))
        val out = h.start()
        assertEquals(2, h.fakeLlm.prompts.size)
        assertTrue(h.fakeLlm.prompts[1].user.contains("not valid"))
        assertEquals("Hello", out.spoken)
        assertEquals(0, out.invalidOutputs)
        assertEquals("repaired", h.stepLogger.records.single().parse)
    }

    @Test
    fun `max 6 steps then deterministic fallback`() = runTest {
        val h = Harness()
        repeat(10) { h.fakeLlm.enqueue(action("get_incident_state")) }
        val out = h.start()
        assertTrue(out.fellBack)
        assertEquals(6, out.steps)
        assertEquals(edu.aub.helpagent.core.agent.AgentLoop.FALLBACK_PROMPT, h.speaker.last)
    }

    @Test
    fun `two invalid outputs fall back`() = runTest {
        val h = Harness()
        h.fakeLlm.enqueue("x", "y", "z", "w")
        val out = h.start()
        assertTrue(out.fellBack)
        assertEquals(2, out.invalidOutputs)
    }

    @Test
    fun `llm exception never crashes the loop`() = runTest {
        val boom = object : edu.aub.helpagent.core.agent.LlmClient {
            override val id = "boom"
            override suspend fun complete(request: edu.aub.helpagent.core.agent.LlmRequest) = throw IllegalStateException("model died")
        }
        val h = Harness(llm = boom)
        val out = h.start()
        assertTrue(out.fellBack)
        assertFalse(h.state.journal.none { it.text.contains("model died") })
    }
}
