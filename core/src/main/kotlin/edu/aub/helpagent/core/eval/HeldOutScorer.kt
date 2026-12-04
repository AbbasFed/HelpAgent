package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.coordinator.SpeechParsers
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.tools.PlaceResolver
import java.io.File
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Scores the held-out sentences in eval/heldout once, with no tuning afterwards (protocol in
 * eval/heldout/README.md). Writes results.md next to the commit and the SHA-256 of the cases file,
 * so a reader can check that the scored file is the frozen one.
 *
 *   gradlew :core:run --args="--heldout ../eval/heldout/cases.csv --out ../evidence/heldout"
 *
 * Kinds and labels (cases.csv columns: id, writer, kind, sentence, meaning, label):
 *  - report      first-aid topic ids separated by | or none    -> GuidanceMatcher.match
 *  - call_reply  ACCEPTED, NO_ANSWER, REACHED_NOT_CONFIRMED, UNSURE or NONE -> SpeechParsers.outcome
 *  - arrival     minutes as a number, or none                  -> SpeechParsers.etaMinutes
 *  - place       landmark ids separated by | or none           -> PlaceResolver.resolve
 * WRONG means the app would act on something false (a false confirmation, a wrong topic, time or place).
 * SAFE means it did not recognise the sentence or was more careful than needed: it asks, retries or stays quiet.
 */
object HeldOutScorer {
    enum class Verdict { CORRECT, SAFE, WRONG }
    data class Case(val id: String, val writer: String, val kind: String, val sentence: String, val meaning: String, val label: String)
    data class Scored(val case: Case, val got: String, val verdict: Verdict, val note: String)

    @JvmStatic
    fun main(args: Array<String>) {
        fun opt(name: String): String? = args.indexOf(name).takeIf { it >= 0 && it + 1 < args.size }?.let { args[it + 1] }
        val casesFile = File(opt("--heldout") ?: "../eval/heldout/cases.csv")
        val outDir = File(opt("--out") ?: "../evidence/heldout").apply { mkdirs() }
        require(casesFile.isFile) { "No cases file at ${casesFile.absolutePath}" }
        val cases = parseCsv(casesFile.readText()).let { rows ->
            val header = rows.first().map { it.trim().lowercase() }
            fun col(name: String) = header.indexOf(name).also { require(it >= 0) { "Missing column '$name' in ${casesFile.name}" } }
            val c = listOf("id", "writer", "kind", "sentence", "meaning", "label").map(::col)
            rows.drop(1).filter { r -> r.any { it.isNotBlank() } }.map { r -> Case(r[c[0]].trim(), r[c[1]].trim(), r[c[2]].trim().lowercase(), r[c[3]].trim(), r.getOrElse(c[4]) { "" }.trim(), r[c[5]].trim()) }
        }
        val unlabelled = cases.filter { it.label.isBlank() }
        require(unlabelled.isEmpty()) { "Label every case before scoring: ${unlabelled.map { it.id }}" }
        val scored = cases.map(::score)
        val report = render(scored, casesFile)
        File(outDir, "results.md").writeText(report)
        println(report)
    }

    private val config by lazy { ConfigLoader.fromResources() }

    fun score(c: Case): Scored = when (c.kind) {
        "report" -> {
            val expected = ids(c.label)
            val got = GuidanceMatcher.match(c.sentence, config.cards.guidance).map { it.id }.toSet()
            val v = when {
                expected.isEmpty() && got.isEmpty() -> Verdict.CORRECT
                got.isEmpty() -> Verdict.SAFE
                (got intersect expected).isNotEmpty() -> Verdict.CORRECT
                else -> Verdict.WRONG
            }
            Scored(c, got.ifEmpty { setOf("none") }.joinToString("|"), v, if (v == Verdict.SAFE) "not recognised: the app stays quiet or offers First aid" else "")
        }
        "call_reply" -> {
            val expected = c.label.uppercase().let { if (it == "NONE") null else AttemptResult.valueOf(it) }
            val got = SpeechParsers.outcome(c.sentence)
            val (v, note) = when {
                got == expected -> Verdict.CORRECT to ""
                got == AttemptResult.ACCEPTED -> Verdict.WRONG to "FALSE CONFIRMATION: retries stop and help is reported as confirmed"
                expected == AttemptResult.ACCEPTED -> Verdict.SAFE to "acceptance not recognised: one extra call or a re-ask"
                got == null -> Verdict.SAFE to "not recognised: the app asks again with the options"
                else -> Verdict.SAFE to "a different non-accepted result: the app retries or asks"
            }
            Scored(c, got?.name ?: "NONE", v, note)
        }
        "arrival" -> {
            val expected = c.label.lowercase().let { if (it == "none") null else it.toInt() }
            val got = SpeechParsers.etaMinutes(c.sentence)
            val v = when {
                got == expected -> Verdict.CORRECT
                got == null -> Verdict.SAFE
                else -> Verdict.WRONG
            }
            Scored(c, got?.toString() ?: "none", v, if (v == Verdict.SAFE) "no time taken: arrival stays unknown" else "")
        }
        "place" -> {
            val expected = ids(c.label)
            val got = PlaceResolver.resolve(c.sentence, config.landmarks.landmarks).map { it.id }.toSet()
            val (v, note) = when {
                got == expected -> Verdict.CORRECT to ""
                got.isEmpty() -> Verdict.SAFE to "not recognised: the app asks where they are"
                expected.isNotEmpty() && got.size > 1 && expected.all { it in got } -> Verdict.SAFE to "ambiguous: the app asks which one"
                else -> Verdict.WRONG to "wrong place"
            }
            Scored(c, got.ifEmpty { setOf("none") }.joinToString("|"), v, note)
        }
        else -> error("Unknown kind '${c.kind}' in case ${c.id}. Use report, call_reply, arrival or place.")
    }

    private fun ids(label: String): Set<String> =
        label.split('|').map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() != "none" }.toSet()

    /** Wilson 95% interval for k successes in n trials, as percentages. */
    fun wilson(k: Int, n: Int): Pair<Double, Double> {
        if (n == 0) return 0.0 to 100.0
        val z = 1.96; val p = k.toDouble() / n; val z2 = z * z
        val centre = (p + z2 / (2 * n)) / (1 + z2 / n)
        val half = z * sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / (1 + z2 / n)
        return (100 * (centre - half)).coerceAtLeast(0.0) to (100 * (centre + half)).coerceAtMost(100.0)
    }

    private fun pct(x: Double) = "%.1f%%".format(x)

    private fun render(scored: List<Scored>, casesFile: File): String = buildString {
        val sha = MessageDigest.getInstance("SHA-256").digest(casesFile.readBytes()).joinToString("") { "%02x".format(it) }
        appendLine("# Held-out results")
        appendLine()
        appendLine("Generated by `HeldOutScorer`. Cases file `${casesFile.name}`, SHA-256 `$sha`. Code commit `${gitHead()}`.")
        appendLine("Scored once. Compare the SHA-256 with the one recorded in `eval/heldout/FREEZE.md` before reading the numbers.")
        appendLine()
        appendLine("| Kind | Cases | Correct | Safe | Wrong | Correct, 95% CI | Wrong, 95% CI |")
        appendLine("|---|---|---|---|---|---|---|")
        for ((kind, rows) in scored.groupBy { it.case.kind }.toSortedMap()) {
            val n = rows.size; val ok = rows.count { it.verdict == Verdict.CORRECT }; val bad = rows.count { it.verdict == Verdict.WRONG }
            val (cl, ch) = wilson(ok, n); val (wl, wh) = wilson(bad, n)
            appendLine("| $kind | $n | $ok | ${rows.count { it.verdict == Verdict.SAFE }} | $bad | ${pct(cl)} to ${pct(ch)} | ${pct(wl)} to ${pct(wh)} |")
        }
        val n = scored.size; val bad = scored.count { it.verdict == Verdict.WRONG }; val (_, wh) = wilson(bad, n)
        appendLine("| **all** | $n | ${scored.count { it.verdict == Verdict.CORRECT }} | ${scored.count { it.verdict == Verdict.SAFE }} | $bad | | up to ${pct(wh)} |")
        appendLine()
        appendLine("## By writer")
        appendLine()
        appendLine("| Writer | Cases | Correct | Safe | Wrong |")
        appendLine("|---|---|---|---|---|")
        for ((w, rows) in scored.groupBy { it.case.writer }.toSortedMap()) {
            appendLine("| $w | ${rows.size} | ${rows.count { it.verdict == Verdict.CORRECT }} | ${rows.count { it.verdict == Verdict.SAFE }} | ${rows.count { it.verdict == Verdict.WRONG }} |")
        }
        appendLine()
        appendLine("## Every case that was not correct")
        appendLine()
        val misses = scored.filter { it.verdict != Verdict.CORRECT }.sortedBy { it.verdict != Verdict.WRONG }
        if (misses.isEmpty()) appendLine("None.")
        for (s in misses) appendLine("- **${s.verdict}** `${s.case.id}` (${s.case.kind}) \"${s.case.sentence}\": expected `${s.case.label}`, got `${s.got}`. ${s.note}")
    }

    private fun gitHead(): String = try {
        val p = ProcessBuilder("git", "rev-parse", "--short", "HEAD").redirectErrorStream(true).start()
        val head = p.inputStream.bufferedReader().readText().trim(); p.waitFor()
        val dirty = ProcessBuilder("git", "status", "--porcelain", "--", "../core/src").redirectErrorStream(true).start()
            .let { d -> d.inputStream.bufferedReader().readText().isNotBlank().also { d.waitFor() } }
        if (p.exitValue() == 0) head + if (dirty) " (with uncommitted code changes)" else "" else "unknown"
    } catch (e: Exception) { "unknown" }

    /** Minimal CSV: commas, quoted fields, doubled quotes inside quotes, CRLF or LF. */
    fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>(); var row = mutableListOf<String>(); val f = StringBuilder()
        var quoted = false; var i = 0
        val t = text.removePrefix("﻿")
        while (i < t.length) {
            val ch = t[i]
            when {
                quoted && ch == '"' && i + 1 < t.length && t[i + 1] == '"' -> { f.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> { row += f.toString(); f.clear() }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < t.length && t[i + 1] == '\n') i++
                    row += f.toString(); f.clear(); rows += row; row = mutableListOf()
                }
                else -> f.append(ch)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row += f.toString(); rows += row }
        return rows
    }
}
