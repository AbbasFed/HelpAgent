package edu.aub.helpagent.core

import edu.aub.helpagent.core.eval.HeuristicLlmClient
import edu.aub.helpagent.core.eval.ScenarioMode
import edu.aub.helpagent.core.eval.ScenarioRunner
import edu.aub.helpagent.core.eval.ScenarioTrace
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** M5: every scripted scenario must pass with the agent (heuristic fake LLM) and with baseline B. */
class ScenarioSuiteTest {
    private val dir = listOf(File("../scenarios"), File("scenarios")).first { it.isDirectory }

    @Test
    fun `scenario files load and there are at least 20`() {
        val scenarios = ScenarioRunner.load(dir)
        assertTrue(scenarios.size >= 20, "found ${scenarios.size}")
        assertEquals(scenarios.map { it.id }.toSet().size, scenarios.size)
    }

    @Test
    fun `all scenarios pass with the agent loop`() = runBlocking {
        val runner = ScenarioRunner({ overrides -> HeuristicLlmClient(ArrayDeque(overrides)) })
        val results = ScenarioRunner.load(dir).map { runner.run(it) }
        val failed = results.filter { !it.passed }
        assertTrue(failed.isEmpty(), failed.joinToString("\n") { "${it.scenario}: ${it.failures}" })
        // Fallbacks only where a scenario explicitly expects the step budget to be exhausted (20).
        assertTrue(results.filter { it.scenario != "20_llm_forbidden_action" }.all { it.fallbacks == 0 })
    }

    @Test
    fun `all scenarios pass with baseline B`() = runBlocking {
        val runner = ScenarioRunner(null)
        val results = ScenarioRunner.load(dir).map { runner.run(it) }
        val failed = results.filter { !it.passed }
        assertTrue(failed.isEmpty(), failed.joinToString("\n") { "${it.scenario}: ${it.failures}" })
    }

    @Test
    fun `metrics csv has one row per scenario and controller`() = runBlocking {
        val scenarios = ScenarioRunner.load(dir).take(3)
        val rows = listOf(ScenarioRunner({ HeuristicLlmClient(ArrayDeque(it)) }), ScenarioRunner(null))
            .flatMap { r -> scenarios.map { ScenarioRunner.csvRow(r.run(it)) } }
        assertEquals(6, rows.size)
        assertEquals(ScenarioRunner.csvHeader().split(",").size, rows.first().split(",").size)
    }

    @Test
    fun `guided and rules use the same cases and preserve dial counts across restart`() = runBlocking {
        val scenarios = ScenarioRunner.load(File(dir, "guided"))
        val trace = mutableListOf<ScenarioTrace>()
        val runners = listOf(
            ScenarioRunner(null, mode = ScenarioMode.GUIDED, trace = { trace += it }),
            ScenarioRunner(null, mode = ScenarioMode.RULES, trace = { trace += it }),
        )
        assertEquals(13, scenarios.size)
        val results = runners.flatMap { runner -> scenarios.map { runner.run(it) } }
        for (result in results) {
            assertTrue(result.passed, "${result.controller}/${result.scenario}: ${result.failures}")
        }
        val placeComparison = results.filter { it.scenario == "01_retry_and_handover" }
        assertEquals(listOf(2, 3), placeComparison.map { it.firstDialEvent })
        assertEquals(listOf(2, 2), placeComparison.map { it.dialAttempts })
        val restarted = results.filter { it.scenario == "03_restart_pending_retry" }
        assertEquals(listOf(2, 2), restarted.map { it.dialAttempts })
        val restoredTrace = trace.last { it.controller == "guided" && it.scenario == "03_restart_pending_retry" }
        assertEquals(listOf("att-1", "att-2"), restoredTrace.attemptIds)
        assertEquals(listOf("NO_ANSWER", "ACCEPTED"), restoredTrace.attempts)
        val unknown = trace.single { it.controller == "guided" && it.scenario == "02_missing_call_log" && it.event.type == "call_ended" }
        assertEquals(listOf("INITIATED"), unknown.attempts)
        assertEquals("CALL_OUTCOME", unknown.pendingQuestion)
        assertEquals(null, unknown.retryDueAtMs)
        // Review regression (docs/diagnosis-hedged-confirmation.md): a hedged reply after an answered call
        // must leave help unconfirmed and keep a retry armed, in both controllers.
        for (id in listOf("07_hedged_reply_didnt_say", "08_hedged_reply_hope")) {
            val reply = trace.filter { it.scenario == id && it.event.type == "speech" }.filter { it.eventIndex == 4 }
            assertEquals(2, reply.size, id)
            for (t in reply) {
                assertEquals("ATTEMPTING", t.helpAfter, "${t.controller}/$id")
                assertEquals(listOf("UNSURE"), t.attempts, "${t.controller}/$id")
                assertTrue(t.retryDueAtMs != null, "${t.controller}/$id: retry must stay armed")
            }
        }
    }

    @Test
    fun `only the model controller turns an unmatched sentence into steps, and only after Yes`() = runBlocking {
        // Same fixture, three controllers: the topic suggestion is the agent decision under test.
        val scenarios = ScenarioRunner.load(File(dir, "guided")).filter { it.id.startsWith("09_") || it.id.startsWith("11_") || it.id.startsWith("12_") }
        val trace = mutableListOf<ScenarioTrace>()
        val results = listOf(ScenarioMode.GUIDED, ScenarioMode.GUIDED_MODEL, ScenarioMode.RULES)
            .flatMap { mode -> scenarios.map { ScenarioRunner(null, mode = mode, trace = { trace += it }).run(it) } }
        for (r in results) assertTrue(r.passed, "${r.controller}/${r.scenario}: ${r.failures}")

        fun at(controller: String, scenario: String, index: Int) = trace.single { it.controller == controller && it.scenario.startsWith(scenario) && it.eventIndex == index }
        // 09: the checks ask first (5: Do they respond?, 6: yes -> What's wrong?). The model's suggestion for the
        //     answer becomes a question (7), and the fixed steps follow the user's Yes (8).
        assertEquals("CHECK", at("guided+model", "09_", 5).pendingQuestion)
        assertEquals("TOPIC_CONFIRM", at("guided+model", "09_", 7).pendingQuestion)
        assertTrue(at("guided+model", "09_", 8).spoken.any { "usually sitting up" in it })
        for (c in listOf("guided", "rules")) {
            // Without a model the checks carry on (stroke question); the rule baseline has no checks.
            assertEquals(if (c == "guided") "CHECK" else null, at(c, "09_", 7).pendingQuestion, c)
            assertTrue(trace.filter { it.controller == c && it.scenario.startsWith("09_") }.none { t -> t.spoken.any { "usually sitting up" in it } }, c)
        }
        // 11: a wrong suggestion is asked about, the user says No, and the wrong steps are never read.
        assertTrue(at("guided+model", "11_", 7).spoken.any { "Do you need steps for burn?" in it })
        assertTrue(trace.filter { it.scenario.startsWith("11_") }.none { t -> t.spoken.any { "Cool the burn" in it } })
        // 12: a reply that is not a topic id is dropped: nothing from it is said, and the checks carry on.
        assertEquals("CHECK", at("guided+model", "12_", 7).pendingQuestion)
        assertTrue(at("guided+model", "12_", 7).spoken.none { "heart" in it })
    }
}
