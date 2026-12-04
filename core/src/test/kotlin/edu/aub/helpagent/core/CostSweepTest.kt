package edu.aub.helpagent.core

import edu.aub.helpagent.core.eval.CostSweep
import edu.aub.helpagent.core.eval.CostSweep.Condition
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Edge cases with known answers, so a change to the policy or the sweep that breaks either shows up here. */
class CostSweepTest {
    private fun runs(c: Condition, n: Int = 30) = (0 until n).map { CostSweep.runOne(c, Random(it)) }

    @Test
    fun `when every call is answered and help is promised, one dial confirms help in 50 s`() {
        for (r in runs(Condition("all", pAnswer = 1.0, pPromise = 1.0))) {
            assertTrue(r.confirmed); assertEquals(1, r.dials); assertEquals(CostSweep.ANSWERED_CALL_S + CostSweep.REPLY_S, r.seconds)
        }
    }

    @Test
    fun `when nobody answers, the app stops at the attempt limit and never claims help`() {
        for (m in listOf(2, 3, 5)) for (r in runs(Condition("none", pAnswer = 0.0, maxAttempts = m), 10)) {
            assertTrue(!r.confirmed); assertEquals(m, r.dials, "max $m")
        }
    }

    @Test
    fun `with no call limit, nobody answering means a dial every minute for the whole window, and help is never claimed`() {
        for (r in runs(Condition("none, no limit", pAnswer = 0.0, maxAttempts = null), 5)) {
            assertTrue(!r.confirmed)
            // A 30 s ring plus a 30 s wait: calls at 0, 60, ..., 540 s inside the 600 s window.
            assertEquals(CostSweep.WINDOW_S / 60, r.dials)
        }
    }

    @Test
    fun `the retry interval is the gap between a missed call and the next dial`() {
        // First call unanswered (30 s ring), wait the interval, second call answered and promised.
        val c = Condition("one miss", pAnswer = 1.0, pPromise = 1.0, retryAfterS = 60)
        val missFirst = object : Random() {
            var n = 0
            override fun nextBits(bitCount: Int) = 0
            override fun nextDouble(): Double = if (n++ == 0) 0.99 else 0.0
        }
        val r = CostSweep.runOne(c.copy(pAnswer = 0.5), missFirst)
        assertTrue(r.confirmed); assertEquals(2, r.dials)
        assertEquals(CostSweep.RING_S + 60 + CostSweep.ANSWERED_CALL_S + CostSweep.REPLY_S, r.seconds)
    }
}
