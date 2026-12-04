package edu.aub.helpagent.core

import edu.aub.helpagent.core.eval.FreshCases
import kotlin.test.Test
import kotlin.test.assertEquals

/** The held-out runner reads the file format and scores each kind the way the README says. */
class FreshCasesTest {
    @Test
    fun `the fresh case runner parses quoted sentences and scores correct, missed and wrong`() {
        val csv = """
            kind,sentence,expected,author
            # a comment
            topic,"he is bleeding from his arm, a lot",heavy_bleeding,t
            topic,"he is fine now",none,t
            topic,"xyzzy plugh",heavy_bleeding,t
            outcome,"they said they will send an ambulance",ACCEPTED,t
            eta,"in 12 minutes",12,t
            question,"is anyone coming?",yes,t
        """.trimIndent()
        val cases = FreshCases.parseCsv(csv)
        assertEquals(6, cases.size)
        assertEquals("he is bleeding from his arm, a lot", cases[0].sentence)
        val results = FreshCases.run(cases).map { it.result }
        assertEquals(listOf("CORRECT", "CORRECT", "MISSED"), results.take(3))
        assertEquals("CORRECT", results[4])
    }
}
