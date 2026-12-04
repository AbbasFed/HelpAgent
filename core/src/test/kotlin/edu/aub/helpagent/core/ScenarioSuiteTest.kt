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
        assertEquals(7, scenarios.size)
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
    }
}
