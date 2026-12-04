package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.random.Random

/**
 * Operating-cost sweep. Drives the real coordinator, GuidedAgent and policy (on fake ports and a
 * simulated clock) through many seeded incidents per condition, and reports what one confirmed
 * help costs: time, dials (failed ones included) and user answers.
 *
 *   gradlew :core:run --args="--sweep --out ../evidence/cost-sweep"
 *
 * Assumptions, stated in the output: an unanswered call rings for [RING_S] seconds; an answered call
 * lasts [ANSWERED_CALL_S] seconds; the user replies [REPLY_S] seconds after the question. Whether a
 * call is answered, and whether help is promised once it is, are random with the condition's
 * probabilities. Simulated time, not phone time.
 */
object CostSweep {
    const val RING_S = 30
    const val ANSWERED_CALL_S = 45
    const val REPLY_S = 5
    const val RUNS = 1000
    /** With no call limit (the shipped policy) an incident is followed for this long; help not confirmed by then counts as not confirmed. */
    const val WINDOW_S = 600

    data class Condition(val name: String, val pAnswer: Double, val pPromise: Double = 0.8, val retryAfterS: Int = 30, val maxAttempts: Int? = 3, val noSignalS: Int = 0)
    data class Run(val confirmed: Boolean, val seconds: Int?, val dials: Int, val answers: Int)
    data class Row(val c: Condition, val runs: List<Run>)

    val conditions: List<Condition> = buildList {
        // 0. The shipped policy: retry after 30 s, no call limit, followed for 10 minutes.
        for (p in listOf(0.9, 0.7, 0.5, 0.3)) add(Condition("no limit, answer rate ${(p * 100).toInt()}%", p, maxAttempts = null))
        // 1. How often contacts answer, with a limit of 3 attempts (the policy until December 4, 2026).
        for (p in listOf(0.9, 0.7, 0.5, 0.3)) add(Condition("answer rate ${(p * 100).toInt()}%", p))
        // 2. Retry interval, at a 50% answer rate.
        for (s in listOf(15, 60, 120)) add(Condition("retry after $s s", 0.5, retryAfterS = s))
        // 3. Attempt limit, at a 50% and a 30% answer rate.
        for (p in listOf(0.5, 0.3)) for (m in listOf(2, 5)) add(Condition("${(p * 100).toInt()}% answer, max $m attempts", p, maxAttempts = m))
        // 4. No cellular service for the first 2 minutes, at a 70% answer rate.
        add(Condition("70% answer, no signal for 120 s", 0.7, noSignalS = 120))
    }

    @JvmStatic
    fun main(args: Array<String>) {
        fun opt(name: String): String? = args.indexOf(name).takeIf { it >= 0 && it + 1 < args.size }?.let { args[it + 1] }
        val outDir = File(opt("--out") ?: "../evidence/cost-sweep").apply { mkdirs() }
        val rows = conditions.map { c -> Row(c, (0 until RUNS).map { seed -> runOne(c, Random(seed * 7919L + c.hashCode())) }) }
        File(outDir, "runs.csv").writeText(buildString {
            appendLine("condition,p_answer,p_promise,retry_after_s,max_attempts,no_signal_s,run,confirmed,seconds_to_confirmed,dials,user_answers")
            for (r in rows) r.runs.forEachIndexed { i, x ->
                appendLine("\"${r.c.name}\",${r.c.pAnswer},${r.c.pPromise},${r.c.retryAfterS},${r.c.maxAttempts},${r.c.noSignalS},$i,${x.confirmed},${x.seconds ?: ""},${x.dials},${x.answers}")
            }
        })
        val md = render(rows)
        File(outDir, "results.md").writeText(md)
        println(md)
    }

    fun runOne(c: Condition, rnd: Random): Run = runBlocking {
        val base = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true))
        val config = base.copy(policy = base.policy.copy(retry = base.policy.retry.copy(afterS = c.retryAfterS, maxAttemptsTotal = c.maxAttempts)))
        val clock = FakeClock()
        val h = Harness(config = config, llm = null, clock = clock, controllerFactory = { GuidedAgent(null, it.executor, it.ctx) })
        h.location.fix = LocationFix(33.8995, 35.4810, 10.0, 2)
        val t0 = clock.now()
        var answers = 0
        h.signal.available = c.noSignalS == 0
        h.start()
        h.send(Event.UserSpeech("my friend fell and is not moving")); answers++
        if (c.noSignalS > 0) {
            clock.advance(c.noSignalS * 1000L)
            h.signal.available = true
            h.send(Event.SignalChanged(true))
        }
        var guard = 0
        while (guard++ < 500 && h.state.helpStatus != HelpStatus.CONFIRMED) {
            val call = h.state.activeCall
            if (call != null) {
                if (rnd.nextDouble() < c.pAnswer) {
                    clock.advance(ANSWERED_CALL_S * 1000L)
                    h.send(Event.CallEnded(call.id, ANSWERED_CALL_S, ANSWERED_CALL_S - 5))
                    clock.advance(REPLY_S * 1000L); answers++
                    val promised = rnd.nextDouble() < c.pPromise
                    h.send(Event.UserSpeech(if (promised) "they said an ambulance is on its way" else "they said they can't send anyone"))
                } else {
                    clock.advance(RING_S * 1000L)
                    h.send(Event.CallEnded(call.id, RING_S, 0))
                }
                continue
            }
            val retry = h.state.retry ?: break
            // No limit: the incident is followed for WINDOW_S; a call due after that is not placed.
            if (c.maxAttempts == null && retry.dueAt - t0 >= WINDOW_S * 1000L) break
            clock.nowMs = maxOf(clock.nowMs, retry.dueAt)
            h.send(Event.RetryDue(retry.contactId))
        }
        val ok = h.state.helpStatus == HelpStatus.CONFIRMED
        Run(ok, if (ok) ((clock.now() - t0) / 1000).toInt() else null, h.dialer.dialed.size, answers)
    }

    private fun pct(sorted: List<Int>, q: Double): Int = sorted[((sorted.size - 1) * q).toInt()]

    fun render(rows: List<Row>): String = buildString {
        appendLine("# Operating cost of one confirmed help")
        appendLine()
        appendLine("Generated by `CostSweep` from the real coordinator, `GuidedAgent` and policy on simulated ports. $RUNS seeded incidents per condition.")
        appendLine("Assumptions: an unanswered call rings $RING_S s, an answered call lasts $ANSWERED_CALL_S s, the user replies $REPLY_S s after the question, and an answered call ends with help promised 80% of the time. Times are simulated, not measured on a phone.")
        appendLine()
        appendLine("| Condition | Retry after | Max attempts | Confirmed | 95% CI | Closed form | Median time to confirmed | 90th percentile | Dials per incident | **Dials per confirmed help** | User answers per confirmed help |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
        for (r in rows) {
            val ok = r.runs.filter { it.confirmed }
            val times = ok.mapNotNull { it.seconds }.sorted()
            val (lo, hi) = HeldOutScorer.wilson(ok.size, r.runs.size)
            val dials = r.runs.sumOf { it.dials }
            val answers = r.runs.sumOf { it.answers }
            fun per(x: Int) = if (ok.isEmpty()) "n/a" else "%.2f".format(x.toDouble() / ok.size)
            val closed = r.c.maxAttempts?.let { m -> "%.1f%%".format(100 * (1 - Math.pow(1 - r.c.pAnswer * r.c.pPromise, m.toDouble()))) } ?: "n/a"
            val limit = r.c.maxAttempts?.toString() ?: "none (${WINDOW_S / 60} min window)"
            appendLine("| ${r.c.name} | ${r.c.retryAfterS} s | $limit | ${ok.size}/${r.runs.size} (${"%.1f".format(100.0 * ok.size / r.runs.size)}%) | ${"%.1f".format(lo)} to ${"%.1f".format(hi)}% | $closed | " +
                (if (times.isEmpty()) "n/a | n/a" else "${pct(times, 0.5)} s | ${pct(times, 0.9)} s") +
                " | ${"%.2f".format(dials.toDouble() / r.runs.size)} | ${per(dials)} | ${per(answers)} |")
        }
        appendLine()
        appendLine("With no call limit (the shipped policy) each incident is followed for ${WINDOW_S / 60} minutes of simulated time; a call due after that is not placed, and help not confirmed by then counts as not confirmed. The closed form does not apply there, because the number of attempts depends on how long each call takes.")
        appendLine()
        appendLine("Closed form: 1 minus (1 minus answer rate times 0.8) to the power of max attempts, the share expected if every attempt were independent. A simulated share far outside its interval from this value would mean the policy stops early or calls too often.")
        appendLine()
        appendLine("Dials per confirmed help divides every dial, including unanswered and unconfirmed ones and those in incidents that never reached help, by the number of incidents that did.")
    }
}
