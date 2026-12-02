package edu.aub.helpagent.core

import edu.aub.helpagent.core.testing.Harness
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The first-aid guides must not drift from the 2024 AHA / American Red Cross Guidelines for First
 * Aid (Circulation 2024;150(24), doi:10.1161/CIR.0000000000001281). Each check names the
 * recommendation it protects.
 */
class GuidelineContentTest {
    private val topics = Harness(llm = null).config.cards.guidance.associateBy { it.id }
    private fun all(id: String) = topics.getValue(id).let { t -> (listOf(t.say) + t.steps.map { it.title + " " + it.text }).joinToString(" ").lowercase() }

    @Test
    fun `bleeding - pressure first, then a tourniquet above the wound for a limb`() {
        val steps = topics.getValue("heavy_bleeding").steps
        assertEquals("pressure", steps.first().visual, "direct pressure is the first step (COR 1)")
        val tq = steps.indexOfFirst { it.visual == "tourniquet" }
        assertTrue(tq > 0, "a tourniquet step after pressure (COR 1)")
        assertTrue("above the wound" in steps[tq].text && "5 cm" in steps[tq].text, steps[tq].text)
        assertFalse("pressure point" in all("heavy_bleeding"), "pressure points are of uncertain use (2b) and are not taught")
    }

    @Test
    fun `burns - cool with running water 5 to 20 minutes, ice only wrapped, no ban on what the guideline allows`() {
        val b = all("burn")
        assertTrue("running water" in b && "5 to 20 minutes" in b, b)
        assertTrue("ice wrapped in a cloth" in b, "wrapped ice is allowed for small intact burns without water (2b)")
        assertFalse("don't use ice" in b || "creams or butter" in b, "the old ban contradicted the guideline")
        assertTrue("rings" in b, "remove jewellery and tight items (COR 1)")
        assertTrue("palm" in b && "smoke" in b, "when to get care / emergency help (COR 1)")
    }

    @Test
    fun `seizure - never restrain, nothing in the mouth, side position, the 5 minute rule`() {
        val s = all("seizure")
        assertTrue("don't" in s && "hold them down" in s, "restraint is harmful (3: Harm)")
        assertTrue("nothing in their mouth" in s || "anything in their mouth" in s, "nothing in the mouth (3: Harm)")
        assertTrue("side" in s && "5 minutes" in s, s)
        assertEquals(300, topics.getValue("seizure").steps.firstNotNullOf { it.timerS })
    }

    @Test
    fun `chest pain - the app names no medicine dose and leaves aspirin to the dispatcher`() {
        val c = all("chest_pain")
        assertFalse(Regex("\\d+\\s*mg").containsMatchIn(c), "no dose in an unreviewed app: $c")
        assertTrue("dispatcher" in c && "aspirin" in c, c)
    }

    @Test
    fun `stroke - all four FAST checks, the time, and it is recognised from what people say`() {
        val s = all("stroke")
        for (k in listOf("face", "arms", "speech", "time")) assertTrue(k in s, "FAST: '$k' missing")
        val match = { text: String -> edu.aub.helpagent.core.guidance.GuidanceMatcher.match(text, topics.values.toList()).map { it.id } }
        assertTrue("stroke" in match("I think he is having a stroke"))
        assertTrue("stroke" in match("her face is drooping and her speech is slurred"))
        assertFalse("stroke" in match("he can't move his arm after the fall"), "a hurt arm is not a stroke")
    }

    @Test
    fun `spinal injury - keep still, no collar, and head injury danger signs are listed`() {
        val h = all("head_neck")
        assertTrue("still" in h && "collar" in h, h)
        for (sign in listOf("pass out", "vomit", "confused", "seizure", "headache")) assertTrue(sign in h, "danger sign '$sign' missing")
    }

    @Test
    fun `fainting, cold, fractures - the new steps are there`() {
        assertTrue("squeeze" in all("dizzy") && "1 to 2 minutes" in all("dizzy"))
        val c = all("cold")
        assertTrue("wet" in c && "head" in c && "ground" in c && "don't rub" in c, c)
        assertTrue("blue, purple or pale" in all("fracture"))
    }

    @Test
    fun `every guideline-based step explains why, and CPR and choking are left as they were`() {
        for (id in listOf("heavy_bleeding", "burn", "seizure", "chest_pain", "stroke", "head_neck", "fracture", "dizzy", "cold")) {
            // Usual first-aid practice that the guideline's recommendation tables do not address: shown without a reason.
            val notInTables = setOf("Add more cloth", "Leave objects in", "Watch them", "Stay with them")
            val missing = topics.getValue(id).steps.filter { it.why == null && it.title !in notInTables }.map { it.title }
            assertTrue(missing.isEmpty(), "$id: steps without a reason: $missing")
        }
        assertTrue(topics.getValue("not_breathing").steps.none { it.why != null })
        assertTrue(topics.getValue("choking").steps.none { it.why != null })
        assertNotNull(topics.getValue("not_breathing").steps.firstOrNull { it.bpm in 100..120 })
    }
}
