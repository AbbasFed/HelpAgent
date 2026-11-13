package edu.aub.helpagent.core

import edu.aub.helpagent.core.eval.HeuristicLlmClient
import edu.aub.helpagent.core.eval.ScenarioRunner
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
}
