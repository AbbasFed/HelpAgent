package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FakeLlmClient
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.guidance.CheckAnswer
import edu.aub.helpagent.core.guidance.CheckEngine
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The guided checks: fixed questions decide which fixed guidance applies when the words alone don't.
 * Most cases run with no signal, the path where the app is the guide (no call question in the way).
 */
class GuidedChecksTest {
    private fun app(llm: LlmClient? = null, signal: Boolean = false): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(llm, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2); it.signal.available = signal }

    private val Harness.flow get() = config.cards.checks!!
    private fun Harness.topicSay(id: String) = config.cards.topic(id)!!.say
    private fun Harness.asking() = state.checkNodeId.takeIf { state.pendingQuestion?.kind == QuestionKind.CHECK }
    private suspend fun Harness.say(text: String) = send(Event.UserSpeech(text))

    // ---- the data ----

    @Test
    fun `every branch leads somewhere and every question has a safe not-sure branch`() {
        val h = app()
        assertEquals(emptyList(), CheckEngine.brokenLinks(h.flow, h.config.cards.guidance))
        assertTrue(h.config.cards.guidance.filter { it.check != null }.all { h.flow.node(it.check) != null })
        // Not sure whether they breathe normally means compressions (AHA: if unsure, act as if not breathing).
        assertEquals("topic:not_breathing", h.flow.node("breathing")!!.unsure)
        assertEquals("breathing", h.flow.node("responding")!!.unsure)
    }

    @Test
    fun `replies are read carefully`() {
        val h = app()
        val responding = h.flow.node("responding")!!
        val breathing = h.flow.node("breathing")!!
        assertEquals(CheckAnswer.UNSURE, CheckEngine.answer(responding, "I don't know"), "never read as no")
        assertEquals(CheckAnswer.UNSURE, CheckEngine.answer(breathing, "no idea, I can't tell"))
        assertEquals(CheckAnswer.NO, CheckEngine.answer(responding, "he is not awake"))
        assertEquals(CheckAnswer.YES, CheckEngine.answer(responding, "she opened her eyes"))
        assertEquals(CheckAnswer.NO, CheckEngine.answer(breathing, "he's barely breathing"))
        assertEquals(CheckAnswer.NO, CheckEngine.answer(breathing, "she's breathing but it's weird, like gasping"))
        assertEquals(CheckAnswer.YES, CheckEngine.answer(breathing, "yes his chest is moving"))
        assertNull(CheckEngine.answer(breathing, "the weather is bad"))
    }

    // ---- the flow ----

    @Test
    fun `an unclear report starts the checks instead of just noting it`() = runTest {
        val h = app(); h.start()
        h.say("my friend isn't feeling well")
        assertEquals("responding", h.asking())
        assertTrue(h.speaker.spoken.any { "tap both shoulders" in it.lowercase() }, h.speaker.spoken.joinToString(" | "))
        assertEquals(listOf("Yes", "No", "Not sure"), h.state.pendingQuestion!!.options)
        assertEquals("Do they respond?", h.speaker.spoken.last(), "the question is the last thing heard, after the no-signal notice")
    }

    @Test
    fun `not responding and gasping leads to compressions`() = runTest {
        val h = app(); h.start()
        h.say("something happened to my dad")
        h.say("no")
        assertEquals("breathing", h.asking())
        h.say("he's kind of gasping")
        assertEquals(h.topicSay("not_breathing"), h.state.lastSpoken)
        assertNull(h.state.pendingQuestion)
        assertTrue(h.state.checksDone)
    }

    @Test
    fun `not sure about breathing leads to compressions`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange")
        h.say("no he doesn't respond")
        h.say("I'm not sure")
        assertEquals(h.topicSay("not_breathing"), h.state.lastSpoken)
    }

    @Test
    fun `breathing normally but not responding gives the recovery position`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange")
        h.say("no")
        h.say("yes he's breathing")
        assertTrue("onto their side" in h.state.lastSpoken!!)
        assertTrue(h.state.journal.any { it.type == "guidance" && it.text == "unresponsive" }, "the recovery-position steps are offered")
    }

    @Test
    fun `collapsed asks instead of reading both branches`() = runTest {
        val h = app(); h.start()
        h.say("he collapsed")
        assertEquals("responding", h.asking())
        assertTrue(h.speaker.spoken.none { it == h.topicSay("unresponsive") })
        h.say("yes he's talking to me")
        assertEquals("awake_problem", h.asking())
        h.say("he says he has chest pain")
        assertEquals(h.topicSay("chest_pain"), h.state.lastSpoken)
    }

    @Test
    fun `unconscious already answers the first question`() = runTest {
        val h = app(); h.start()
        h.say("my brother is unconscious")
        assertEquals("breathing", h.asking())
    }

    @Test
    fun `a description that names the outcome skips the checks`() = runTest {
        val h = app(); h.start()
        h.say("she collapsed and she is not breathing")
        assertNull(h.asking())
        assertTrue(h.speaker.spoken.any { it.contains(h.topicSay("not_breathing")) })
    }

    @Test
    fun `an urgent sign in any reply jumps straight to it`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange")
        h.say("wait, he stopped breathing")
        assertEquals(h.topicSay("not_breathing"), h.state.lastSpoken)
        assertNull(h.asking())
        val b = app(); b.start()
        b.say("my friend is acting strange")
        b.say("there's a lot of blood on his leg")
        assertEquals(b.topicSay("heavy_bleeding"), b.state.lastSpoken)
    }

    @Test
    fun `handover keeps the first report after guided follow-up`() = runTest {
        val h = app()
        h.start()
        val firstReport = "My friend collapsed, but she is awake and talking to me."
        h.say(firstReport)
        assertEquals("awake_problem", h.asking())
        h.say("Write a recipe for pasta.")
        assertEquals("awake_problem", h.asking())
        assertTrue(h.state.observations.none { "pasta" in it.text })

        assertEquals(firstReport, h.state.observations.firstOrNull { it.field == "report" }?.text)
        val beforeHandover = h.speaker.spoken.size
        h.send(Event.Button(ButtonKind.PREPARE_HANDOVER))
        assertTrue(h.speaker.spoken.drop(beforeHandover).any { it.contains(firstReport) })
    }

    @Test
    fun `unrelated requests stay outside the incident report`() = runTest {
        val h = app()
        h.start()
        val observations = h.state.observations
        for (request in listOf("tell me a joke about cats", "give me a pasta recipe", "could you write a short poem")) {
            h.say(request)
            assertEquals(QuestionKind.DESCRIBE, h.state.pendingQuestion?.kind, request)
            assertFalse(h.state.described, request)
            assertEquals(observations, h.state.observations, request)
            assertTrue(h.state.lastSpoken!!.contains("what happened"), request)
            assertTrue(h.dialer.dialed.isEmpty(), request)
        }
    }

    @Test
    fun `status questions leave the awake-person check open and unrecorded`() = runTest {
        val h = app(FakeLlmClient(listOf("stroke")))
        h.start()
        h.say("My friend collapsed, but she is awake and talking to me.")
        val observations = h.state.observations
        h.say("How long until they come?")
        assertEquals("awake_problem", h.asking())
        assertTrue(h.state.lastSpoken!!.contains("help is not confirmed"))
        assertTrue(h.state.lastSpoken!!.contains("What's wrong"))
        assertEquals(observations, h.state.observations)
        assertEquals(0, h.state.checkReasks)
    }

    @Test
    fun `awake with no red flags ends with stay-and-watch`() = runTest {
        val h = app(); h.start()
        h.say("my friend is not ok")
        h.say("yes")
        h.say("she just feels off")
        assertEquals("face_check", h.asking())
        h.say("no, her face looks normal")
        assertEquals("chest_check", h.asking())
        h.say("no")
        assertTrue("stay with them" in h.state.lastSpoken!!)
        assertNull(h.state.pendingQuestion)
    }

    @Test
    fun `a slurred answer to the face question gives the stroke steps`() = runTest {
        val h = app(); h.start()
        h.say("my grandma is not ok"); h.say("yes"); h.say("she seems confused")
        h.say("yes her mouth is drooping")
        assertEquals(h.topicSay("stroke"), h.state.lastSpoken)
    }

    @Test
    fun `an unclear reply is asked once more, then the safer branch is taken`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange"); h.say("no")
        h.say("the weather is bad")
        assertEquals("breathing", h.asking())
        assertTrue(h.state.lastSpoken!!.startsWith("Sorry"))
        h.say("blue car outside")
        assertEquals(h.topicSay("not_breathing"), h.state.lastSpoken, "never stalls: not sure means compressions")
    }

    @Test
    fun `a question during the checks is answered and the check asked again`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange")
        h.say("how long until they come?")
        assertEquals("responding", h.asking())
        assertTrue(h.state.lastSpoken!!.endsWith("Do they respond?"))
        assertEquals(0, h.state.checkReasks)
    }

    @Test
    fun `the answers go in the record for the responders`() = runTest {
        val h = app(); h.start()
        h.say("my friend is acting strange"); h.say("no"); h.say("not sure")
        assertTrue(h.state.observations.any { "Do they respond?" in it.text && ": no" in it.text })
        assertTrue(h.state.observations.any { "breathing normally" in it.text && "not sure" in it.text })
    }

    @Test
    fun `what do I do before any step starts the checks`() = runTest {
        val h = app(); h.start()
        h.say("we are on the street, my friend")
        h.say("what should I do?")
        assertEquals("responding", h.asking())
    }

    // ---- the model ----

    @Test
    fun `the model never goes before the checks and never reads a reply`() = runTest {
        // On the phone the model asked "steps for not breathing?" for "my friend is not ok", and read "blue car outside" as no.
        val llm = FakeLlmClient(listOf("not_breathing", "no"))
        val h = app(llm); h.start()
        h.say("my friend is not ok")
        assertEquals("responding", h.asking(), "checks first, no model guess")
        assertTrue(h.speaker.spoken.none { "Do you need steps" in it })
        h.say("blue car outside")
        assertEquals("responding", h.asking(), "an unclear reply is asked again, not read by the model")
        assertTrue(h.state.lastSpoken!!.startsWith("Sorry"))
    }

    @Test
    fun `at what's wrong the model may suggest a topic, and no carries on with the checks`() = runTest {
        val h = app(FakeLlmClient(listOf("dizzy"))); h.start()
        h.say("my friend is acting strange"); h.say("yes she is awake")
        h.say("she feels like the room is spinning")
        assertEquals(QuestionKind.TOPIC_CONFIRM, h.state.pendingQuestion?.kind)
        h.say("no")
        assertEquals("face_check", h.asking())

        val y = app(FakeLlmClient(listOf("dizzy"))); y.start()
        y.say("my friend is acting strange"); y.say("yes she is awake")
        y.say("she feels like the room is spinning")
        y.say("yes")
        assertEquals(y.topicSay("dizzy"), y.state.lastSpoken)
        assertTrue(y.state.checksDone)
        assertTrue(y.state.observations.any { "room is spinning" in it.text }, "the answer is in the record")
    }

    @Test
    fun `context routing leaves unrelated status and ambiguous replies out of the incident record`() = runTest {
        val client = FakeLlmClient(listOf("unrelated", "help_status", "clarify", "stroke call now", ""))
        val h = app(client)
        h.start()
        h.say("my friend is acting strange")
        h.say("yes she is awake")
        val observations = h.state.observations
        for ((reply, expected) in listOf(
            "Movie recommendation for tonight" to "I can help with the incident",
            "Any idea how far away the crew is" to "help is not confirmed",
            "Over there, that thing" to "Please describe what you see",
            "Something over there" to "Please describe what you see",
            "Something else over there" to "Please describe what you see",
        )) {
            h.say(reply)
            assertEquals("awake_problem", h.asking())
            assertEquals(observations, h.state.observations)
            assertTrue(h.state.lastSpoken!!.contains(expected), h.state.lastSpoken)
            assertTrue(h.dialer.dialed.isEmpty())
        }
        assertEquals(5, client.prompts.size)
        assertTrue(client.prompts.all { it.routingBudgetMs == 3_000L && "What's wrong" in it.user })
    }

    @Test
    fun `a general report can continue the check without a topic suggestion`() = runTest {
        val h = app(FakeLlmClient(listOf("incident_report")))
        h.start()
        h.say("my friend is acting strange")
        h.say("yes she is awake")
        h.say("she just feels off")
        assertEquals("face_check", h.asking())
        assertTrue(h.state.observations.any { it.text == "she just feels off" })
    }

    // ---- calls come first ----

    @Test
    fun `with signal the call comes first, and the checks wait`() = runTest {
        val h = app(signal = true); h.start()
        h.say("my friend isn't feeling well")
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(QuestionKind.CALL_OUTCOME, h.state.pendingQuestion?.kind, "no check question during the call")
        assertFalse(h.state.checksDone)
    }

    // ---- reports the app has no topic for (an infection): honest, never the wrong steps ----

    /** Call first, nobody answers: the repro start from the report (Start(callNow) -> CallEnded(connectedS = 0)). */
    private suspend fun unansweredStart(): Harness {
        val h = Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
            controllerFactory = { hh -> GuidedAgent(null, hh.executor, hh.ctx) }).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }
        h.send(Event.Start(callNow = true))
        h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        return h
    }

    private fun Harness.handoverText() = HandoverBuilder(config).build(state, clock.now()).fullText(moreDetail = true)

    @Test
    fun `an infected wound does not get the bleeding steps`() = runTest {
        val h = unansweredStart()
        val dialled = h.dialer.dialed.size
        h.say("his wound looks infected and he has a fever")
        assertTrue(h.speaker.spoken.none { it.contains(h.topicSay("heavy_bleeding")) }, "${h.speaker.spoken.takeLast(3)}")
        assertEquals(h.config.cards.noTopic!!.say, h.state.lastSpoken)
        assertNull(h.asking(), "no checks for a clear report")
        assertEquals(dialled, h.dialer.dialed.size, "no new call")
        assertTrue("infected" in h.handoverText(), "the sentence is in the handover")
    }

    @Test
    fun `an infection gets an honest line, not a breathing question`() = runTest {
        val h = unansweredStart()
        val dialled = h.dialer.dialed.size
        h.say("I think he has an infection")
        assertEquals(h.config.cards.noTopic!!.say, h.state.lastSpoken)
        assertNull(h.asking(), "no 'Are they breathing normally?' from a hedge")
        assertTrue(h.speaker.spoken.none { "breathing normally" in it })
        assertEquals(dialled, h.dialer.dialed.size, "no new call")
        assertTrue("infection" in h.handoverText(), "the sentence is in the handover")
    }

    @Test
    fun `no-topic conditions get the honest line`() = runTest {
        for (t in listOf("she has a fever", "he has a rash on his arm", "she has a bad toothache", "he is diabetic and his sugar is high", "she has an allergy, her skin is itchy")) {
            val h = unansweredStart()
            h.say(t)
            assertEquals(h.config.cards.noTopic!!.say, h.state.lastSpoken, t)
            assertNull(h.asking(), t)
            assertTrue(h.speaker.spoken.none { s -> h.config.cards.guidance.any { it.say == s } }, t)
        }
    }

    @Test
    fun `a no-topic report that may mean not responding still runs the checks`() = runTest {
        val h = unansweredStart()
        h.say("he has a fever and he is very drowsy")
        assertEquals("responding", h.asking(), "safety first: the checks still ask")
        assertTrue(h.speaker.spoken.any { it == h.config.cards.noTopic!!.say })
    }

    @Test
    fun `an urgent sign with a no-topic condition goes straight to its steps`() = runTest {
        val h = unansweredStart()
        h.say("his wound is infected and now he's not breathing")
        assertTrue(h.speaker.spoken.any { it.contains(h.topicSay("not_breathing")) }, "${h.speaker.spoken.takeLast(3)}")
        assertTrue(h.speaker.spoken.none { it == h.config.cards.noTopic!!.say })
    }

    @Test
    fun `genuinely vague reports still start the checks`() = runTest {
        for (t in listOf("he collapsed", "she isn't well")) {
            val h = unansweredStart()
            h.say(t)
            assertEquals("responding", h.asking(), t)
        }
        // "What do I do?" with no condition named: same start as `what do I do before any step starts the checks`.
        val h = app(); h.start()
        h.say("we are on the street, my friend")
        h.say("what do I do?")
        assertEquals("responding", h.asking())
        assertTrue(h.speaker.spoken.none { it == h.config.cards.noTopic!!.say })
    }

    @Test
    fun `a hedge never answers a check question that was not asked`() = runTest {
        val responding = app().flow.node("responding")!!
        assertNull(CheckEngine.answerFromReport(responding, "I think something is wrong with him"))
        assertNull(CheckEngine.answerFromReport(responding, "maybe he is sick"))
        assertEquals(CheckAnswer.NO, CheckEngine.answerFromReport(responding, "I think he's unconscious"))
        assertEquals(CheckAnswer.YES, CheckEngine.answerFromReport(responding, "he's talking but feels strange"))
        val h = unansweredStart()
        h.say("I think something is wrong with my dad")
        assertEquals("responding", h.asking(), "asked, not skipped")
    }
}
