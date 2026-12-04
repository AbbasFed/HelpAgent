package edu.aub.helpagent.core

import edu.aub.helpagent.core.eval.HeldOutScorer
import edu.aub.helpagent.core.eval.HeldOutScorer.Case
import edu.aub.helpagent.core.eval.HeldOutScorer.Verdict
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The held-out scorer is the instrument behind the held-out claim, so its own rules are tested. */
class HeldOutScorerTest {
    private fun case(kind: String, sentence: String, label: String) = Case("t", "W0", kind, sentence, "", label)

    @Test
    fun `a false confirmation is scored WRONG, a missed acceptance SAFE`() {
        // Uses a plainly negative meaning with acceptance wording, so the verdict rule is tested, not the parser.
        val falseConfirm = HeldOutScorer.score(case("call_reply", "they said they're coming", "REACHED_NOT_CONFIRMED"))
        assertEquals(Verdict.WRONG, falseConfirm.verdict)
        assertEquals(Verdict.SAFE, HeldOutScorer.score(case("call_reply", "it rang and rang", "NO_ANSWER")).verdict)
        assertEquals(Verdict.CORRECT, HeldOutScorer.score(case("call_reply", "nobody answered", "NO_ANSWER")).verdict)
    }

    @Test
    fun `topics, times and places use the agreed verdicts`() {
        assertEquals(Verdict.CORRECT, HeldOutScorer.score(case("report", "he is not breathing", "not_breathing")).verdict)
        assertEquals(Verdict.WRONG, HeldOutScorer.score(case("report", "he is not breathing", "burn")).verdict)
        assertEquals(Verdict.CORRECT, HeldOutScorer.score(case("report", "we are waiting", "none")).verdict)
        assertEquals(Verdict.WRONG, HeldOutScorer.score(case("arrival", "ten minutes", "20")).verdict)
        assertEquals(Verdict.SAFE, HeldOutScorer.score(case("arrival", "soon", "15")).verdict)
        assertEquals(Verdict.SAFE, HeldOutScorer.score(case("place", "the main gate", "l_aub_main_gate")).verdict)
        assertEquals(Verdict.WRONG, HeldOutScorer.score(case("place", "Jafet library", "none")).verdict)
    }

    @Test
    fun `wilson interval matches the textbook values`() {
        val (lo, hi) = HeldOutScorer.wilson(0, 20)
        assertEquals(0.0, lo, 0.01)
        assertTrue(abs(hi - 16.11) < 0.05, "upper bound for 0/20 was $hi")
        val (lo2, hi2) = HeldOutScorer.wilson(10, 20)
        assertTrue(abs(lo2 - 29.93) < 0.05 && abs(hi2 - 70.07) < 0.05, "10/20 gave $lo2 to $hi2")
    }

    @Test
    fun `csv parser keeps commas and quotes inside a sentence`() {
        val rows = HeldOutScorer.parseCsv("id,sentence\r\n1,\"he said \"\"help\"\", then left\"\n2,plain\n")
        assertEquals(listOf(listOf("id", "sentence"), listOf("1", "he said \"help\", then left"), listOf("2", "plain")), rows)
    }
}
