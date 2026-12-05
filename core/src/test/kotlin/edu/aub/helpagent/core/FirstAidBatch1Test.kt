package edu.aub.helpagent.core

import edu.aub.helpagent.core.coordinator.DispatcherInstructions
import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.testing.Harness
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Allergic reaction, asthma, diabetic emergency and heat illness, added from the Canadian Red Cross
 * Comprehensive Guide for First Aid & CPR. Each check protects a safety point from that guide, and the
 * matching checks include sentences that must NOT open these guides.
 */
class FirstAidBatch1Test {
    private val config = Harness(llm = null).config
    private val guidance = config.cards.guidance
    private val topics = guidance.associateBy { it.id }
    private val newIds = listOf("allergic_reaction", "asthma", "diabetic", "heat_illness")
    private fun all(id: String) = topics.getValue(id).let { t -> (listOf(t.say) + t.steps.map { it.title + " " + it.text }).joinToString(" ").lowercase() }
    private fun match(text: String) = GuidanceMatcher.match(text, guidance).map { it.id }

    @Test
    fun `every new step cites its page in the Canadian Red Cross guide, and every guide defers to the dispatcher`() {
        for (id in newIds) {
            val t = topics.getValue(id)
            assertTrue(t.urgent, id)
            assertTrue(t.steps.size in 3..5, "$id: ${t.steps.size} steps")
            for (s in t.steps) {
                val why = s.why ?: ""
                assertTrue("Canadian Red Cross" in why && Regex("""p\. \d+""").containsMatchIn(why), "$id / ${s.title}: no page cited")
            }
            assertTrue("follow the dispatcher" in all(id), "$id: does not defer to the dispatcher")
        }
    }

    @Test
    fun `allergic reaction - the auto-injector goes in the outer thigh, only for swelling or trouble breathing, second dose after 5 minutes`() {
        val a = all("allergic_reaction")
        assertTrue("outer thigh" in a)
        assertTrue("swell" in a && "breathe" in a, "the injector is tied to the danger signs")
        assertTrue("5 minutes" in a && "other thigh" in a)
        assertTrue(topics.getValue("allergic_reaction").steps.any { it.timerS == 300 })
        assertFalse("rub" in a, "rubbing the site depends on the device; left out")
    }

    @Test
    fun `asthma - their own reliever inhaler, one press with a slow breath, tell me if not better`() {
        val a = all("asthma")
        assertTrue("their own reliever inhaler" in a)
        assertTrue("slow, full breath" in a && "10 seconds" in a)
        assertTrue("not better" in a && "tell me" in a)
        assertFalse("leaning forward" in a, "nothing beyond the source")
    }

    @Test
    fun `diabetic - sugar only when awake and able to swallow, nothing by mouth otherwise, never insulin`() {
        val steps = topics.getValue("diabetic").steps
        assertTrue(steps.first().text.startsWith("Only if they can answer you and swallow safely"))
        assertTrue("15 to 20 grams" in steps.first().text)
        assertTrue(steps.any { "give nothing to eat or drink" in it.text && "on their side" in it.text })
        assertTrue(steps.any { "Never give them insulin" in it.text })
        assertTrue(steps.any { it.timerS == 600 }, "watch for 10 minutes")
        assertTrue("never give insulin" in topics.getValue("diabetic").say.lowercase())
    }

    @Test
    fun `heat illness - shade, cool fast, keep cooling, sips only if awake`() {
        val a = all("heat_illness")
        assertTrue("shade" in a && "loosen" in a)
        assertTrue("fan" in a && "armpits" in a && "wrapped" in a)
        assertTrue("keep cooling" in a)
        assertTrue(topics.getValue("heat_illness").steps.last().text.startsWith("If they are awake and can swallow"))
    }

    @Test
    fun `what people say opens the right guide`() {
        val cases = mapOf(
            "he's allergic to peanuts and his lips are swelling" to "allergic_reaction",
            "she is having an allergic reaction" to "allergic_reaction",
            "he needs his epipen" to "allergic_reaction",
            "her throat is swelling after a bee sting" to "allergic_reaction",
            "he's having an asthma attack" to "asthma",
            "she is wheezing and can't find her inhaler" to "asthma",
            "my friend is diabetic and he is shaking" to "diabetic",
            "his blood sugar is low" to "diabetic",
            "she took her insulin and skipped lunch" to "diabetic",
            "he collapsed from heat stroke" to "heat_illness",
            "she was in the sun all day and is overheated" to "heat_illness",
            "I think it's heat exhaustion" to "heat_illness",
        )
        for ((text, id) in cases) assertTrue(id in match(text), "'$text' -> ${match(text)}")
    }

    @Test
    fun `sentences that must not open these guides`() {
        // "blood sugar" is not bleeding; everyday talk, a fever or a rash are not one of these emergencies.
        assertFalse("heavy_bleeding" in match("his blood sugar is low"))
        for (text in listOf("it's hot today", "she has a fever", "he has a rash on his arm", "I am playing tennis", "he is not allergic to anything", "she doesn't have asthma")) {
            val got = match(text).filter { it in newIds }
            assertTrue(got.isEmpty(), "'$text' -> $got")
        }
        // Still honest "no steps" for what is not covered.
        for (text in listOf("she has a fever", "he has a bad toothache", "his wound looks infected")) {
            assertTrue(config.cards.noTopic!!.names(text), text)
        }
    }

    @Test
    fun `the dispatcher's words open the new guides, and a negated action does not`() {
        val cases = mapOf(
            "they told me to use his EpiPen" to "allergic_reaction",
            "they said to give him his inhaler" to "asthma",
            "they told me to give her some juice" to "diabetic",
            "move him into the shade and cool him down" to "heat_illness",
        )
        for ((text, id) in cases) {
            assertTrue(DispatcherInstructions.looksLikeInstructions(text), text)
            assertTrue(id in DispatcherInstructions.topics(text, guidance), "'$text' -> ${DispatcherInstructions.topics(text, guidance)}")
        }
        assertFalse("diabetic" in DispatcherInstructions.topics("don't give her any sugar", guidance))
        assertEquals(listOf("Use his EpiPen"), DispatcherInstructions.steps("they told me to use his EpiPen"))
    }
}
