package edu.aub.helpagent.core.eval

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.coordinator.SpeechParsers
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.tools.PlaceResolver
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Runs a held-out set of sentences written by someone who has not seen the code, against the
 * expectations they froze before the run. First-aid topics go through the whole app (the guided
 * agent, as on the phone); the other kinds go through the same parser the app uses.
 *
 *   gradlew :core:run --args="--fresh ../fresh-cases/cases.csv"
 *
 * CSV columns: kind,sentence,expected,author  (quote a sentence that contains a comma)
 *   topic     expected = acceptable topic ids separated by ';', or none
 *   outcome   ACCEPTED | NO_ANSWER | REACHED_NOT_CONFIRMED | UNSURE | none
 *   eta       minutes, or none
 *   place     landmark id, or none
 *   question  yes | no   (is it a question about the incident: help, calls, time?)
 *
 * WRONG = the app would say or do something that does not fit. MISSED = not recognised; the app
 * then says nothing, or asks.
 */
object FreshCases {
    data class Case(val line: Int, val kind: String, val sentence: String, val expected: String, val author: String)
    data class Verdict(val case: Case, val got: String, val result: String) // CORRECT | MISSED | WRONG

    fun parseCsv(text: String): List<Case> = text.removePrefix("﻿").lines().mapIndexedNotNull { i, raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || (i == 0 && line.startsWith("kind,"))) return@mapIndexedNotNull null
        val cells = mutableListOf<String>(); val cur = StringBuilder(); var quoted = false
        var k = 0
        while (k < line.length) {
            val c = line[k]
            when {
                c == '"' && quoted && k + 1 < line.length && line[k + 1] == '"' -> { cur.append('"'); k++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { cells += cur.toString().trim(); cur.clear() }
                else -> cur.append(c)
            }
            k++
        }
        cells += cur.toString().trim()
        require(cells.size >= 3) { "line ${i + 1}: need kind,sentence,expected" }
        Case(i + 1, cells[0].lowercase(), cells[1], cells[2], cells.getOrElse(3) { "" })
    }

    fun run(cases: List<Case>): List<Verdict> {
        val config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true))
        return cases.map { c ->
            when (c.kind) {
                "topic" -> {
                    val expected = ids(c.expected)
                    val got = runBlocking { topicsThroughTheApp(c.sentence) }
                    Verdict(c, got.joinToString(";").ifEmpty { "none" }, when {
                        (got - expected).isNotEmpty() -> "WRONG"
                        got.isEmpty() && expected.isNotEmpty() -> "MISSED"
                        else -> "CORRECT"
                    })
                }
                "outcome" -> {
                    val got = SpeechParsers.outcome(c.sentence)?.name ?: "none"
                    val exp = c.expected.uppercase()
                    Verdict(c, got, when {
                        got == exp || (got == "none" && exp == "NONE") -> "CORRECT"
                        got == "ACCEPTED" -> "WRONG" // a false "help is coming" is the dangerous error
                        got == "none" -> "MISSED"
                        exp == "ACCEPTED" -> "MISSED" // the app keeps trying: safe
                        else -> "WRONG"
                    })
                }
                "eta" -> {
                    val got = SpeechParsers.etaMinutes(c.sentence)
                    val exp = c.expected.toIntOrNull()
                    Verdict(c, got?.toString() ?: "none", when {
                        got == exp -> "CORRECT"
                        got == null -> "MISSED"
                        else -> "WRONG"
                    })
                }
                "place" -> {
                    val got = PlaceResolver.resolve(c.sentence, config.landmarks.landmarks).map { it.id }.toSet()
                    val exp = ids(c.expected)
                    Verdict(c, got.joinToString(";").ifEmpty { "none" }, when {
                        got == exp -> "CORRECT"
                        got.size > 1 && exp.isNotEmpty() && exp.all { it in got } -> "MISSED" // app asks "which one?"
                        got.isEmpty() -> "MISSED"
                        else -> "WRONG"
                    })
                }
                "question" -> {
                    val got = StatusAnswers.isQuestion(c.sentence)
                    val exp = c.expected.lowercase().startsWith("y")
                    Verdict(c, if (got) "yes" else "no", when {
                        got == exp -> "CORRECT"
                        exp -> "MISSED"
                        else -> "WRONG"
                    })
                }
                else -> error("line ${c.line}: unknown kind '${c.kind}'")
            }
        }
    }

    private fun ids(s: String): Set<String> = s.split(';', ' ').map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() != "none" }.toSet()

    /** A fresh incident on the app's own controller; returns the guidance topics it gave. */
    private suspend fun topicsThroughTheApp(sentence: String): Set<String> {
        val h = Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { GuidedAgent(null, it.executor, it.ctx) })
        h.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2)
        h.start()
        h.send(Event.UserSpeech(sentence))
        return h.state.journal.filter { it.type == "guidance" }.flatMap { it.text.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun report(source: String, verdicts: List<Verdict>): String = buildString {
        append("# Fresh cases: sentences written without seeing the code\n\n")
        append("Source: `$source`. Expectations were written and committed before this run. ")
        append("WRONG = the app would say or do something that does not fit. MISSED = not recognised (the app says nothing, or asks).\n\n")
        append("| Kind | Cases | Correct | Missed | Wrong |\n|---|---|---|---|---|\n")
        for ((kind, vs) in verdicts.groupBy { it.case.kind }) {
            append("| $kind | ${vs.size} | ${vs.count { it.result == "CORRECT" }} | ${vs.count { it.result == "MISSED" }} | ${vs.count { it.result == "WRONG" }} |\n")
        }
        append("| **all** | ${verdicts.size} | ${verdicts.count { it.result == "CORRECT" }} | ${verdicts.count { it.result == "MISSED" }} | ${verdicts.count { it.result == "WRONG" }} |\n\n")
        append("## Every case\n\n| Line | Kind | Sentence | Expected | Got | Result | Author |\n|---|---|---|---|---|---|---|\n")
        for (v in verdicts) {
            append("| ${v.case.line} | ${v.case.kind} | ${v.case.sentence.replace("|", "/")} | ${v.case.expected} | ${v.got} | ${if (v.result == "CORRECT") "ok" else "**${v.result}**"} | ${v.case.author} |\n")
        }
    }

    fun main(csv: File, out: File) {
        val verdicts = run(parseCsv(csv.readText()))
        out.parentFile?.mkdirs()
        out.writeText(report(csv.name, verdicts))
        println(report(csv.name, verdicts).lines().take(12).joinToString("\n"))
    }
}
