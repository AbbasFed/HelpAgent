package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FakeLlmClient
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The app as the user meets it: explain first, fixed guidance only, the model may only suggest. */
class GuidedAgentTest {
    /** [checks] = false: no guided checks, to test the model's topic suggestion on its own. */
    private fun app(llm: LlmClient? = null, gps: Boolean = true, vision: Boolean = false, checks: Boolean = true): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)).let { c -> if (checks) c else c.copy(cards = c.cards.copy(checks = null)) }, llm = null, controllerFactory = { h -> GuidedAgent(llm, h.executor, h.ctx, vision = vision) })
            .also { it.location.fix = if (gps) LocationFix(33.8995, 35.4810, 8.0, 2) else null }

    private val Harness.said get() = speaker.spoken.joinToString(" | ")

    // ---- explain first ----

    @Test
    fun `starting an incident calls nobody and asks what happened`() = runTest {
        val h = app(); h.start()
        assertEquals(0, h.dialer.dialed.size, "must not call before the user has explained")
        assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind)
        assertTrue("Tell me what happened" in h.said)
        assertEquals(LocationStatus.GPS_FIX, h.state.location.status, "the position is looked up quietly meanwhile")
    }

    @Test
    fun `after the user explains, the report is kept and the call is placed`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("my friend fell down and is bleeding from his arm"))
        assertTrue(h.state.described)
        assertTrue(h.state.observations.any { it.field == "report" && "bleeding from his arm" in it.text })
        assertEquals(1, h.state.observations.count { "bleeding from his arm" in it.text }, "stored once, not twice")
        assertEquals(1, h.dialer.dialed.size)
        // Call first: the steps are held while the phone rings and said when the call ends.
        assertFalse("Press hard on the wound" in h.said, h.said)
        h.send(Event.CallEnded(h.state.activeCall!!.id, 25, 0))
        assertTrue("Press hard on the wound" in h.said, h.said)
    }

    @Test
    fun `Call help calls at once without any explanation`() = runTest {
        val h = app(); h.start()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertEquals(1, h.dialer.dialed.size)
        assertFalse(h.state.described, "placing a call does not supply an incident description")
        assertTrue(h.state.pendingQuestion?.kind != QuestionKind.DESCRIBE)
    }

    @Test
    fun `without GPS it explains, then asks where, then calls`() = runTest {
        val h = app(gps = false); h.start()
        h.send(Event.UserSpeech("she fainted"))
        assertEquals(0, h.dialer.dialed.size)
        assertEquals(QuestionKind.LOCATION, h.state.pendingQuestion?.kind)
        h.send(Event.UserSpeech("we are at Jafet library"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `description that also names the place does both in one go`() = runTest {
        val h = app(gps = false); h.start()
        h.send(Event.UserSpeech("a man collapsed near Jafet library"))
        assertEquals(LocationStatus.RESOLVED, h.state.location.status)
        assertEquals(1, h.dialer.dialed.size)
        h.send(Event.CallEnded(h.state.activeCall!!.id, 25, 0))
        assertTrue("Jafet Library" in h.said && "Tap both shoulders" in h.said, h.said)
    }

    @Test
    fun `restart keeps the explain-first state`() = runTest {
        val h = app(); h.start()
        assertTrue(!h.state.described)
        h.send(Event.Restored)
        assertEquals(0, h.dialer.dialed.size, "a restart must not start calling by itself")
    }

    // ---- fixed guidance ----

    @Test
    fun `guidance is the fixed text, word for word`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("we need help"))
        h.send(Event.UserSpeech("should I give him water"))
        assertEquals(h.config.cards.topic("food_drink")!!.say, h.state.lastSpoken)
    }

    @Test
    fun `urgent sign is said first and unrelated words do not trigger guidance`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("we need help"))
        h.send(Event.UserSpeech("he fell and now he is not breathing"))
        assertTrue(h.state.lastSpoken!!.startsWith("If they are not breathing"), h.state.lastSpoken)
        val before = h.speaker.spoken.size
        h.send(Event.UserSpeech("he is breathing again and awake"))
        assertTrue(h.speaker.spoken.drop(before).none { "chest compressions" in it || "Tap both shoulders" in it })
    }

    @Test
    fun `negated and ended signs give no guidance`() {
        val topics = Harness(llm = null).config.cards.guidance
        for (s in listOf("he is not bleeding", "no blood at all", "the bleeding stopped", "she didn't faint", "he never passed out", "there was no seizure", "he is not choking")) {
            assertEquals(emptyList(), GuidanceMatcher.match(s, topics).map { it.id }, s)
        }
        for (s in listOf("breathing", "waterfall", "necklace", "repeat", "defeat", "seating")) {
            assertEquals(emptyList(), GuidanceMatcher.match("there is $s here", topics).map { it.id }, s)
        }
        assertEquals(emptyList(), GuidanceMatcher.match("", topics))
        assertEquals(emptyList(), GuidanceMatcher.match("   ?!  ", topics))
    }

    @Test
    fun `topic picked from the list is said exactly, unknown topic does nothing`() = runTest {
        val h = app(); h.start()
        h.send(Event.TopicChosen("burn"))
        assertEquals(h.config.cards.topic("burn")!!.say, h.state.lastSpoken)
        val n = h.speaker.spoken.size
        h.send(Event.TopicChosen("no_such_topic"))
        assertEquals(n, h.speaker.spoken.size)
        assertEquals(0, h.dialer.dialed.size, "reading guidance must not start a call")
    }

    @Test
    fun `question is answered from the record and help is never claimed before it is confirmed`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.send(Event.UserSpeech("how long will it take"))
        assertTrue("not confirmed" in h.state.lastSpoken!!, h.state.lastSpoken)
        assertTrue(h.speaker.spoken.none { "on the way" in it.lowercase() && h.state.helpStatus != HelpStatus.CONFIRMED })
    }

    // ---- the model may only suggest ----

    @Test
    fun `model suggestion is asked, not acted on, and yes gives the fixed text`() = runTest {
        val llm = FakeLlmClient(listOf("none", "burn"))
        val h = app(llm, checks = false); h.start(); h.send(Event.UserSpeech("we need help"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        h.send(Event.UserSpeech("she touched the stove"))
        assertEquals(QuestionKind.TOPIC_CONFIRM, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.none { it == h.config.cards.topic("burn")!!.say }, "nothing is said on the model's word alone")
        h.send(Event.UserSpeech("Yes, please."))
        assertEquals(h.config.cards.topic("burn")!!.say, h.state.lastSpoken)
        assertNull(h.state.pendingQuestion)
    }

    @Test
    fun `the first description gets a model suggestion even though it starts the call`() = runTest {
        // Found on the phone: the call opened "how did the call go?" first, so the model was never asked.
        // With the guided checks on, a vague report goes to the checks first (GuidedChecksTest), so this runs without them.
        val h = app(FakeLlmClient(listOf("not_breathing")), checks = false)
        h.start(); h.send(Event.UserSpeech("his face looks grey and he will not wake up properly"))
        assertEquals(1, h.dialer.dialed.size, "the call is not delayed or skipped")
        assertEquals(QuestionKind.TOPIC_CONFIRM, h.state.pendingQuestion?.kind)
        assertTrue(h.speaker.spoken.any { "Do you need steps for not breathing?" in it }, "${h.speaker.spoken}")
    }

    @Test
    fun `polite requests and uncertain replies do not approve a suggested topic`() = runTest {
        for (reply in listOf("please", "please tell me where I am", "okay, where am I?", "yes?", "yes?!")) {
            val h = app(FakeLlmClient(listOf("none", "burn")), checks = false)
            h.start()
            h.send(Event.UserSpeech("we need help"))
            h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
            h.send(Event.UserSpeech("she touched the stove"))
            assertEquals(QuestionKind.TOPIC_CONFIRM, h.state.pendingQuestion?.kind)
            val before = h.speaker.spoken.size

            h.send(Event.UserSpeech(reply))

            assertTrue(h.config.cards.topic("burn")!!.say !in h.speaker.spoken.drop(before), reply)
            assertEquals(1, h.dialer.dialed.size)
        }
    }

    @Test
    fun `no to a suggestion, a made-up topic, and a model failure all say no guidance`() = runTest {
        for (reply in listOf("burn", "amputation", "Sure! I think the best topic is: surgery.", "")) {
            val h = app(FakeLlmClient(listOf(reply)), checks = false); h.start(); h.send(Event.UserSpeech("we need help"))
            h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
            h.send(Event.UserSpeech("something odd is going on with her hand"))
            if (h.state.pendingQuestion?.kind == QuestionKind.TOPIC_CONFIRM) h.send(Event.UserSpeech("no"))
            assertTrue(h.speaker.spoken.none { s -> h.config.cards.guidance.any { it.say == s } }, "reply '$reply' led to guidance")
        }
        val broken = object : LlmClient { override val id = "broken"; override suspend fun complete(request: LlmRequest): LlmResponse = error("out of memory") }
        val h = app(broken); h.start(); h.send(Event.UserSpeech("we need help"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 10))
        h.send(Event.UserSpeech("something odd is going on with her hand"))
        // With no usable model the guided checks ask instead; a question, never guidance on a guess.
        assertEquals(QuestionKind.CHECK, h.state.pendingQuestion?.kind)
        assertTrue(h.state.observations.any { "her hand" in it.text })
    }

    @Test
    fun `photo is only described, labelled as unverified, and gives no instructions`() = runTest {
        val h = app(FakeLlmClient(listOf("A person lying on the pavement. There is a red stain near the arm.")), vision = true); h.start()
        h.send(Event.UserPhoto("/data/photos/1.jpg"))
        val spoken = h.state.lastSpoken!!
        assertTrue("please check it yourself" in spoken && "red stain" in spoken)
        assertTrue(h.state.observations.any { "not verified" in it.text && !it.confirmed })
        assertTrue(h.speaker.spoken.none { s -> h.config.cards.guidance.any { it.say == s } })
        val noVision = app(FakeLlmClient(listOf("x"))); noVision.start()
        noVision.send(Event.UserPhoto("/data/photos/1.jpg"))
        assertTrue("can't look at photos" in noVision.state.lastSpoken!!)
    }

    // ---- call results by voice ----

    @Test
    fun `not confirmed is never read as accepted, and yes only counts after an answered call`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.UserSpeech("they answered but it is not confirmed"))
        assertEquals(AttemptResult.REACHED_NOT_CONFIRMED, h.state.contactAttempts[0].result)
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED)

        val g = app(); g.start(); g.send(Event.UserSpeech("he fell"))
        g.send(Event.UserSpeech("yes"))
        assertEquals(AttemptResult.INITIATED, g.state.contactAttempts[0].result, "a bare yes before the phone knows the call was answered is not an acceptance")
        g.send(Event.CallEnded(g.state.activeCall!!.id, totalS = 60, connectedS = 40))
        g.send(Event.UserSpeech("yes"))
        assertEquals(HelpStatus.CONFIRMED, g.state.helpStatus)
    }

    @Test
    fun `arrival time is only attached to an acceptance`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.UserSpeech("they are not coming, maybe in twenty minutes someone else"))
        assertNull(h.state.etaMin)
        assertTrue(h.state.helpStatus != HelpStatus.CONFIRMED)
    }

    // ---- illustrated steps ----

    @Test
    fun `every topic has drawable, speakable steps and the timings are sane`() {
        val topics = Harness(llm = null).config.cards.guidance
        assertTrue(topics.size >= 14)
        for (t in topics) {
            assertTrue(t.steps.isNotEmpty(), "${t.id} has no steps")
            for (s in t.steps) {
                assertTrue(s.title.isNotBlank() && s.title.length <= 28, "${t.id}: title '${s.title}' must fit one line")
                assertTrue(s.text.length in 20..220, "${t.id}: step text length ${s.text.length}")
                assertTrue(s.visual in edu.aub.helpagent.core.guidance.GuideVisuals.KNOWN, "${t.id}: unknown illustration '${s.visual}'")
                s.bpm?.let { assertTrue(it in 100..120, "${t.id}: compressions must be 100 to 120 a minute, was $it") }
                s.timerS?.let { assertTrue(it in 5..1800, "${t.id}: timer $it") }
                s.count?.let { assertTrue(it in 1..10) }
            }
        }
        val cpr = topics.first { it.id == "not_breathing" }
        assertTrue(cpr.steps.any { it.bpm != null }, "CPR needs a beat to follow")
        assertTrue(topics.first { it.id == "burn" }.steps.first().timerS == 600, "the burn timer counts 10 minutes, inside the 5 to 20 the guideline suggests")
        assertEquals(setOf(5), topics.first { it.id == "choking" }.steps.mapNotNull { it.count }.toSet())
    }

    @Test
    fun `opening the steps is recorded for the handover as shown, never as done, and says nothing`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he is not breathing"))
        val spoken = h.speaker.spoken.size
        h.send(Event.GuideOpened("not_breathing")); h.send(Event.GuideOpened("not_breathing")); h.send(Event.GuideOpened("no_such_topic"))
        assertEquals(spoken, h.speaker.spoken.size, "the step screen does the talking, not the agent")
        assertTrue(h.state.tasks.none { it.status == edu.aub.helpagent.core.model.TaskStatus.DONE })
        val report = h.handover.rebuild(h.ctx)
        val actions = report.sections.first { it.id == "actions" }.lines.joinToString(" ")
        assertTrue("Not breathing" in actions && "not confirmed as done" in actions, actions)
        assertEquals(1, Regex("Not breathing").findAll(actions).count(), "listed once")
    }

    @Test
    fun `an answer from guidance carries a link to its steps`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("she burned her hand"))
        assertEquals("burn", h.state.journal.last { it.type == "guidance" }.text)
    }
}
