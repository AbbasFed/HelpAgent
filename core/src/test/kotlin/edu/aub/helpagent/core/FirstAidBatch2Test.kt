package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.coordinator.DispatcherInstructions
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Poisoning or overdose, drowning, nosebleed, eye injury, bite or sting, added from the Canadian Red Cross
 * Comprehensive Guide for First Aid & CPR. Infection stays without steps: the guide gives prevention only.
 */
class FirstAidBatch2Test {
    private val config = Harness(llm = null).config
    private val guidance = config.cards.guidance
    private val topics = guidance.associateBy { it.id }
    private val newIds = listOf("poisoning", "drowning", "nosebleed", "eye_injury", "bites_stings")
    private fun all(id: String) = topics.getValue(id).let { t -> (listOf(t.say) + t.steps.map { it.title + " " + it.text }).joinToString(" ").lowercase() }
    private fun match(text: String) = GuidanceMatcher.match(text, guidance).map { it.id }

    @Test
    fun `every new step cites its page, and every guide defers to the dispatcher`() {
        for (id in newIds) {
            val t = topics.getValue(id)
            assertTrue(t.steps.size in 3..5, "$id: ${t.steps.size} steps")
            for (s in t.steps) assertTrue("Canadian Red Cross" in (s.why ?: "") && Regex("""p\. \d+""").containsMatchIn(s.why ?: ""), "$id / ${s.title}: no page cited")
            assertTrue("follow the dispatcher" in all(id), "$id: does not defer to the dispatcher")
        }
    }

    @Test
    fun `poisoning - away from it without danger, keep the container, never make them vomit, CPR if not breathing, no naloxone advice`() {
        val a = all("poisoning")
        assertTrue("fresh air" in a && "don't go into a dangerous area" in a)
        assertTrue("container" in a)
        assertTrue("don't make them vomit" in a && "nothing to eat or drink" in a)
        assertTrue("open not breathing" in a)
        assertFalse("naloxone" in a || "narcan" in a, "naloxone needs training: left out")
    }

    @Test
    fun `drowning - never go in untrained, talk throw reach, CPR if not breathing, warm if the water was cold`() {
        val a = all("drowning")
        assertTrue("don't go into the water" in a && "trained" in a)
        assertTrue("throw" in a && "reach" in a)
        assertTrue("open not breathing" in a)
        assertTrue("cold" in a && "cover them" in a)
    }

    @Test
    fun `nosebleed - head forward never back, pinch 10 to 15 minutes, not after a head injury`() {
        val a = all("nosebleed")
        assertTrue("head slightly forward" in a)
        assertFalse("tilt" in a || "head back" in a, "the head must not go back")
        assertTrue("10 to 15 minutes" in a && "head" in a && "don't pinch" in a)
    }

    @Test
    fun `eye injury - no pressure, chemicals rinsed 15 minutes away from the other eye, an object is never pulled out`() {
        val a = all("eye_injury")
        assertTrue("don't touch, rub or press" in a)
        assertTrue("15 minutes" in a && "away from the other eye" in a)
        assertTrue("don't pull it out" in a && "both eyes" in a)
    }

    @Test
    fun `bite or sting - no catching the animal, scrape a stinger, wash, snakebite level with the heart, watch for anaphylaxis`() {
        val a = all("bites_stings")
        assertTrue("don't try to catch it" in a)
        assertTrue("scrape" in a && "card" in a)
        assertTrue("running water" in a)
        assertTrue("level with the heart" in a && "even if you're not sure" in a)
        assertTrue("severe allergic reaction" in a)
    }

    @Test
    fun `what people say opens the right guide`() {
        val cases = mapOf(
            "he took too many pills" to "poisoning",
            "my friend overdosed" to "poisoning",
            "she drank bleach" to "poisoning",
            "there is a gas leak and he feels sick" to "poisoning",
            "he almost drowned" to "drowning",
            "she fell in the pool and isn't breathing" to "drowning",
            "his nose is bleeding" to "nosebleed",
            "she has a nosebleed that won't stop" to "nosebleed",
            "something got in his eye" to "eye_injury",
            "bleach splashed in her eyes" to "eye_injury",
            "a dog bit him on the leg" to "bites_stings",
            "she was stung by a bee" to "bites_stings",
            "he got a snake bite" to "bites_stings",
        )
        for ((text, id) in cases) assertTrue(id in match(text), "'$text' -> ${match(text)}")
    }

    @Test
    fun `sentences that must not open these guides`() {
        // A nosebleed is not heavy bleeding; heavy bleeding from a leg is not a nosebleed.
        assertFalse("heavy_bleeding" in match("his nose is bleeding"))
        assertFalse("nosebleed" in match("he is bleeding a lot from his leg"))
        assertTrue("heavy_bleeding" in match("he is bleeding a lot from his leg"))
        // "Not breathing" after drowning still opens CPR first.
        assertTrue(match("she fell in the pool and isn't breathing").first() == "not_breathing")
        for (text in listOf("I'm a bit tired", "he touched poison ivy", "she has a fever", "he has a rash on his arm", "we are swimming", "he is not stung", "she didn't drown")) {
            val got = match(text).filter { it in newIds }
            assertTrue(got.isEmpty(), "'$text' -> $got")
        }
        // Infection keeps the honest "no steps" line: the guide only gives prevention for it.
        assertTrue(config.cards.noTopic!!.names("his wound looks infected"))
        assertTrue(match("his wound looks infected").none { it in newIds })
    }

    @Test
    fun `the dispatcher's words open the new guides`() {
        val cases = mapOf(
            "they told me not to make him vomit and to keep the bottle" to "poisoning",
            "they said don't make her throw up" to "poisoning",
            "they told me to pinch his nose" to "nosebleed",
            "they said to rinse her eye with water" to "eye_injury",
            "they told me to scrape out the stinger and wash the bite" to "bites_stings",
            "keep his leg still and level with his heart" to "bites_stings",
        )
        for ((text, id) in cases) assertTrue(id in DispatcherInstructions.topics(text, guidance), "'$text' -> ${DispatcherInstructions.topics(text, guidance)}")
    }

    @Test
    fun `a sign of these emergencies is never answered as off-topic`() = runTest {
        for (text in listOf("he was stung while playing football", "she nearly drowned while playing in the pool", "his nose is bleeding after the match")) {
            val h = edu.aub.helpagent.core.eval.Harness(
                config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, automaticCalls = true)),
                llm = null, controllerFactory = { hh -> GuidedAgent(null, hh.executor, hh.ctx) },
            ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }
            h.send(Event.Start(callNow = true))
            h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
            h.send(Event.UserSpeech(text))
            assertTrue(h.speaker.spoken.none { it == GuidedAgent.OFF_TOPIC }, text)
        }
    }
}
