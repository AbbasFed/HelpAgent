package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.JsonlStepLogger
import edu.aub.helpagent.core.agent.LlamaServerLlmClient
import edu.aub.helpagent.core.agent.LlmClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Desktop entry point for the evaluation suite.
 *
 *   gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"
 *   gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm llama --url http://127.0.0.1:8080"
 *
 * Use --fresh <csv> to score a held-out sentence set (see FreshCases).
 * Use --suite guided for the Android guided controller and a rules comparator on simulated ports.
 * Writes metrics.csv, results.json, events.jsonl and agent-steps.jsonl.
 */
object ScenarioMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val opts = args.toList().windowed(2, 2, partialWindows = true).associate { it[0] to it.getOrElse(1) { "" } }
        // Held-out sentences written without seeing the code: --fresh <csv> [--out <md>]
        opts["--fresh"]?.let { FreshCases.main(File(it), File(opts["--out"] ?: "../eval-out/fresh-cases.md")); return }
        val suite = opts["--suite"] ?: "legacy"
        require(suite in setOf("legacy", "guided")) { "Use --suite legacy or --suite guided." }
        val guided = suite == "guided"
        val scenariosDir = File(opts["--scenarios"] ?: if (guided) "../scenarios/guided" else "../scenarios")
        val outDir = File(opts["--out"] ?: if (guided) "../eval-out/guided" else "../eval-out").apply { mkdirs() }
        val llmKind = opts["--llm"] ?: "fake"
        require(!guided || opts["--llm"] == null) { "The guided suite compares controllers on simulated ports with no model." }
        val url = opts["--url"] ?: "http://127.0.0.1:8080"
        val only = opts["--only"]

        val scenarios = ScenarioRunner.load(scenariosDir).filter { only == null || it.id == only }
        require(scenarios.isNotEmpty()) { "No matching scenarios in ${scenariosDir.absolutePath}." }
        val stepLog = JsonlStepLogger(File(outDir, "agent-steps.jsonl").also { it.delete() })

        val agentFactory: (List<String>) -> LlmClient = when (llmKind) {
            "llama" -> { overrides -> OverridableLlm(LlamaServerLlmClient(url), ArrayDeque(overrides)) }
            else -> { overrides -> HeuristicLlmClient(ArrayDeque(overrides)) }
        }
        val results = File(outDir, "events.jsonl").bufferedWriter().use { writer ->
            val traceJson = Json { encodeDefaults = true }
            val trace: (ScenarioTrace) -> Unit = {
                writer.appendLine(traceJson.encodeToString(ScenarioTrace.serializer(), it))
            }
            val runners = if (guided) {
                listOf(
                    ScenarioRunner(null, stepLog, mode = ScenarioMode.GUIDED, trace = trace),
                    ScenarioRunner(null, mode = ScenarioMode.RULES, trace = trace),
                )
            } else {
                listOf(ScenarioRunner(agentFactory, stepLog, trace = trace), ScenarioRunner(null, trace = trace))
            }
            runBlocking {
                runners.flatMap { runner ->
                    scenarios.map { sc ->
                        val r = runner.run(sc)
                        val status = if (r.passed) "PASS" else "FAIL"
                        println("$status ${r.controller} ${sc.id} dials=${r.dialAttempts} firstDial=${r.firstDialEvent} " +
                            "invalid=${r.invalidToolCalls} steps=${r.agentSteps} interactions=${r.interactions} llm=${r.llmLatencyMs}ms")
                        if (r.failures.isNotEmpty()) println("      " + r.failures.joinToString("; "))
                        r
                    }
                }
            }
        }
        File(outDir, "metrics.csv").writeText(ScenarioRunner.csvHeader() + "\n" + results.joinToString("\n") { ScenarioRunner.csvRow(it) } + "\n")
        File(outDir, "results.json").writeText(kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(kotlinx.serialization.builtins.ListSerializer(ScenarioResult.serializer()), results))
        val summary = results.groupBy { it.controller }.map { (c, rs) ->
            "$c: ${rs.count { it.passed }}/${rs.size} passed, invalid=${rs.sumOf { it.invalidToolCalls }}, wronglyDone=${rs.sumOf { it.wronglyCompletedTasks }}, " +
                "avgStepsToConfirmed=${rs.filter { it.stepsToHelpConfirmed >= 0 }.map { it.stepsToHelpConfirmed }.average().let { "%.1f".format(it) }}, " +
                "avgInteractions=${"%.1f".format(rs.map { it.interactions }.average())}, dials=${rs.sumOf { it.dialAttempts }}, llmMs=${rs.sumOf { it.llmLatencyMs }}"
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
