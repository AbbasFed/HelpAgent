package edu.aub.helpagent.core

import edu.aub.helpagent.core.guidance.CaseClassifier
import edu.aub.helpagent.core.guidance.GuidanceTopic
import edu.aub.helpagent.core.guidance.ModelMatcher
import edu.aub.helpagent.core.guidance.WordPieceTokenizer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals

class WordPieceTokenizerTest {
    private val vocab = File("../app/src/main/assets/decision/vocab.txt")

    /** Expected ids come from the Hugging Face tokenizer of BAAI/bge-small-en-v1.5, the one the model was trained with. */
    @Test fun sameIdsAsTheTrainingTokenizer() {
        assumeTrue(vocab.isFile)
        val tok = WordPieceTokenizer(vocab.readLines())
        assertEquals(listOf(101, 2026, 3611, 1005, 1055, 3108, 13403, 999, 999, 2002, 2064, 1005, 1056, 7200, 102),
            tok.encode("My dad's chest hurts!! he can't breathe").toList())
        assertEquals(listOf(101, 2016, 2003, 2383, 2019, 2004, 12644, 2886, 1064, 2356, 1024, 2064, 2027, 2831, 1010, 5390, 2030, 19340, 1029, 3437, 1024, 2053, 102),
            tok.encode("she is having an asmatic attack | asked: Can they talk, cry or cough? answer: no").toList())
        assertEquals(listOf(101, 7668, 15743, 1517, 7929, 1029, 102), tok.encode("Café naïve—ok?").toList())
    }

    private fun topic(id: String, urgent: Boolean = false) = GuidanceTopic(id = id, title = id, urgent = urgent, keywords = listOf(id), say = "say $id")
    private val topics = listOf(topic("not_breathing", true), topic("unresponsive", true), topic("nosebleed"), topic("heavy_bleeding", true))
    private fun fixed(vararg r: Pair<String, Float>) = CaseClassifier { r.toList() }

    @Test fun sureGivesOneGuide() {
        val d = ModelMatcher.decide("x", topics, fixed("not_breathing" to 0.93f, "unresponsive" to 0.05f))
        assertEquals(listOf("not_breathing"), d.topics.map { it.id })
    }

    @Test fun unsureBetweenTwoGivesBothUrgentFirst() {
        val d = ModelMatcher.decide("x", topics, fixed("nosebleed" to 0.55f, "heavy_bleeding" to 0.35f, "none" to 0.1f))
        assertEquals(listOf("heavy_bleeding", "nosebleed"), d.topics.map { it.id })
    }

    @Test fun notACaseGivesNothing() {
        assertEquals(emptyList(), ModelMatcher.decide("we are playing football", topics, fixed("none" to 0.97f)).topics)
    }

    @Test fun lostFallsBackToTheWordMatcher() {
        val d = ModelMatcher.decide("nosebleed", topics, fixed("unresponsive" to 0.4f, "not_breathing" to 0.2f, "none" to 0.2f))
        assertEquals("unsure: word matcher", d.kind)
        assertEquals(listOf("nosebleed"), d.topics.map { it.id })
        // Below VERY_LOW the model has no idea: the agent goes straight to the safety checks (ModelDecisionsTest).
        assertEquals("unsure: very low", ModelMatcher.decide("nosebleed", topics, fixed("unresponsive" to 0.3f, "not_breathing" to 0.2f, "none" to 0.2f)).kind)
    }
}
