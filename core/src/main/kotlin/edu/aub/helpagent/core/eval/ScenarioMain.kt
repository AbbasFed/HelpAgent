package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.JsonlStepLogger
import edu.aub.helpagent.core.agent.LlamaServerLlmClient
import edu.aub.helpagent.core.agent.LlmClient
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Desktop entry point for the evaluation suite.
 *
 *   gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"
 *   gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm llama --url http://127.0.0.1:8080"
 *
 * Runs every scenario with the agent (fake/heuristic or llama.cpp server) AND with baseline B,
 * writes metrics.csv, results.json and agent-steps.jsonl.
 */
object ScenarioMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val opts = args.toList().windowed(2, 2, partialWindows = true).associate { it[0] to it.getOrElse(1) { "" } }
        val scenariosDir = File(opts["--scenarios"] ?: "../scenarios")
        val outDir = File(opts["--out"] ?: "../eval-out").apply { mkdirs() }
        val llmKind = opts["--llm"] ?: "fake"
        val url = opts["--url"] ?: "http://127.0.0.1:8080"
        val only = opts["--only"]

        val scenarios = ScenarioRunner.load(scenariosDir).filter { only == null || it.id == only }
        val stepLog = JsonlStepLogger(File(outDir, "agent-steps.jsonl").also { it.delete() })

        val agentFactory: (List<String>) -> LlmClient = when (llmKind) {
            "llama" -> { overrides -> OverridableLlm(LlamaServerLlmClient(url), ArrayDeque(overrides)) }
            else -> { overrides -> HeuristicLlmClient(ArrayDeque(overrides)) }
        }
        val runners = listOf(ScenarioRunner(agentFactory, stepLog), ScenarioRunner(null, null))

        val results = runBlocking {
            runners.flatMap { runner ->
                scenarios.map { sc ->
                    val r = runner.run(sc)
                    println("${if (r.passed) "PASS" else "FAIL"}  ${runner.controllerLabel.padEnd(8)} ${sc.id.padEnd(32)} invalid=${r.invalidToolCalls} steps=${r.agentSteps} toConfirmed=${r.stepsToHelpConfirmed} interactions=${r.interactions} llm=${r.llmLatencyMs}ms" + (if (r.failures.isNotEmpty()) "\n      " + r.failures.joinToString("\n      ") else ""))
                    r
                }
            }
        }
        File(outDir, "metrics.csv").writeText(ScenarioRunner.csvHeader() + "\n" + results.joinToString("\n") { ScenarioRunner.csvRow(it) } + "\n")
        File(outDir, "results.json").writeText(kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(kotlinx.serialization.builtins.ListSerializer(ScenarioResult.serializer()), results))
        val summary = results.groupBy { it.controller }.map { (c, rs) ->
            "$c: ${rs.count { it.passed }}/${rs.size} passed, invalid=${rs.sumOf { it.invalidToolCalls }}, wronglyDone=${rs.sumOf { it.wronglyCompletedTasks }}, " +
                "avgStepsToConfirmed=${rs.filter { it.stepsToHelpConfirmed >= 0 }.map { it.stepsToHelpConfirmed }.average().let { "%.1f".format(it) }}, " +
                "avgInteractions=${"%.1f".format(rs.map { it.interactions }.average())}, llmMs=${rs.sumOf { it.llmLatencyMs }}"
        }
        println(summary.joinToString("\n"))
        File(outDir, "summary.txt").writeText(summary.joinToString("\n") + "\n")
        if (results.any { !it.passed }) System.exit(1)
    }
}

/** Lets scenario overrides apply to a real model client too. */
class OverridableLlm(private val inner: LlmClient, private val overrides: ArrayDeque<String>) : LlmClient {
    override val id = inner.id
    override suspend fun complete(request: edu.aub.helpagent.core.agent.LlmRequest) =
        overrides.removeFirstOrNull()?.let { edu.aub.helpagent.core.agent.LlmResponse(it, 0, request.user.length) } ?: inner.complete(request)
}
