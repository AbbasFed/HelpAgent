package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.guidance.GuidanceMatcher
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
 * Found by using the app on the phone the way a stressed person would. Each test is one of those
 * sentences and what went wrong with it.
 */
class RealUserCasesTest {
    private fun app(): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null, controllerFactory = { h -> GuidedAgent(null, h.executor, h.ctx) })
            .also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    private fun Harness.summary() = HandoverBuilder(config).build(state, clock.now()).fullText(moreDetail = true)
    private fun topics(text: String) = GuidanceMatcher.match(text, Harness(llm = null).config.cards.guidance).map { it.id }

    @Test
    fun `questions to the app are answered but never read to the responders as observations`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fainted at work"))
        for (q in listOf("how long until the ambulance comes", "can I give him water", "what should I do now", "is it ok to move him?")) h.send(Event.UserSpeech(q))
        val text = h.summary()
        for (q in listOf("how long until", "give him water", "what should I do", "move him?")) assertFalse(q in text, "the question '$q' ended up in the summary: $text")
        assertTrue(h.speaker.spoken.any { "anything to eat or drink" in it }, "the water question is still answered")
    }

    @Test
    fun `call first - the first description dials at once, and its steps are said when the call ends`() = runTest {
        // Decided on the phone: nothing is read before the first call, and "I'm calling X now" is only shown
        // (spoken, it was cut by the call after "I'm" and it had stopped the steps).
        val h = app(); h.start()
        h.send(Event.UserSpeech("my friend is lying on the floor and his lips are turning blue"))
        assertEquals(1, h.dialer.dialed.size)
        val steps = h.config.cards.topic("not_breathing")!!.say
        assertTrue(h.speaker.spoken.none { steps in it }, "steps were read before the call: ${h.speaker.spoken}")
        assertTrue(h.speaker.spoken.none { "I'm calling" in it }, "${h.speaker.spoken}")
        assertTrue(h.state.lastSpoken.orEmpty().startsWith("Calling "), "the screen shows the call: ${h.state.lastSpoken}")
        assertEquals(listOf("not_breathing"), h.state.journal.filter { it.type == "guidance" }.map { it.text }, "the steps are offered on screen")

        // Input: the call ends unanswered. Expected: the steps first, then the call result, said once.
        h.send(Event.CallEnded(h.state.activeCall!!.id, 25, 0))
        val after = h.speaker.spoken
        val at = after.indexOfFirst { steps in it }
        assertTrue(at >= 0 && after.indexOfFirst { "Nobody picked up" in it } > at, "$after")
        assertNull(h.state.deferredSpeech)
        h.send(Event.CallOutcome("x", AttemptResult.NO_ANSWER))
        assertEquals(1, h.speaker.spoken.count { steps in it }, "the steps were said twice")
    }

    @Test
    fun `with no signal the steps are said at once, since no call can be placed`() = runTest {
        val h = app(); h.signal.available = false; h.start()
        h.send(Event.UserSpeech("my friend is lying on the floor and his lips are turning blue"))
        assertEquals(0, h.dialer.dialed.size)
        assertTrue(h.speaker.spoken.any { h.config.cards.topic("not_breathing")!!.say in it }, "${h.speaker.spoken}")
    }

    @Test
    fun `a spoken question with no question mark and a misheard word does not start the calls`() = runTest {
        // Found on the phone: "is help coming?" was heard as "Is health coming", taken as the report, and phone B was called.
        for (q in listOf("Is health coming", "are they coming", "when will someone come", "will the ambulance come", "how long")) {
            val h = app(); h.start()
            h.send(Event.UserSpeech(q))
            assertTrue(h.dialer.dialed.isEmpty(), "'$q' started a call")
            assertFalse(h.state.described, "'$q' was kept as the report")
            assertTrue(h.speaker.spoken.last().contains("Tell me what happened"), "${h.speaker.spoken.last()}")
        }
        // A description that happens to start like a question is still a description and still calls.
        val h = app(); h.start(); h.send(Event.UserSpeech("is it normal that he collapsed and is not breathing"))
        assertTrue(h.state.described); assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `call 112 is never dialled, the help contacts are called instead and the user is told`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("call 112 now"))
        assertTrue(h.dialer.dialed.none { it.filter(Char::isDigit) in setOf("112", "911", "999", "140") })
        assertEquals(1, h.dialer.dialed.size, "the help contact is called, like the Call help button")
        assertTrue(h.speaker.spoken.any { "can't dial emergency numbers" in it }, "${h.speaker.spoken}")
        assertFalse("call 112" in h.summary(), "a request to call is not what happened to the person")
        // What they say next is still taken as the description.
        h.send(Event.UserSpeech("my father collapsed in the kitchen"))
        assertTrue("First report: my father collapsed in the kitchen" in h.summary(), h.summary())
    }

    @Test
    fun `a request to call help or an ambulance calls at once, a question about calls does not`() {
        val p = edu.aub.helpagent.core.coordinator.SpeechParsers
        for (s in listOf("call an ambulance", "please call for help", "call the police", "call 911", "get an ambulance")) assertTrue(p.asksToCall(s), s)
        for (s in listOf("he is not answering my call", "did you call anyone", "my phone is dying", "help me", "call him by his name")) assertFalse(p.asksToCall(s), s)
    }

    @Test
    fun `losing and regaining cellular service on the home screen leaves the app idle`() = runTest {
        val h = app()
        h.send(Event.SignalChanged(false))
        assertFalse(h.state.signalAvailable)
        h.send(Event.SignalChanged(true))

        assertTrue(h.state.signalAvailable)
        assertFalse(h.state.hasStarted)
        assertTrue(h.state.journal.isEmpty())
        assertEquals(HelpStatus.NOT_STARTED, h.state.helpStatus)
        assertTrue(h.speaker.spoken.isEmpty())
        assertTrue(h.dialer.dialed.isEmpty())
    }

    @Test
    fun `no signal stays quiet before a report and enables recovery after the report`() = runTest {
        val h = app()
        h.signal.available = false
        h.start()
        val card = h.config.cards.card("no_signal")!!.spoken
        assertFalse(h.state.signalAvailable)
        assertFalse(h.state.described)
        val before = h.speaker.spoken.toList()
        assertTrue(before.any { "Tell me what happened" in it })
        assertFalse(card in before)
        h.send(Event.SignalChanged(true))
        h.send(Event.SignalChanged(false))
        assertEquals(before, h.speaker.spoken)
        assertTrue(h.dialer.dialed.isEmpty())

        h.send(Event.UserSpeech("my friend fell and hit his head"))
        assertEquals(1, h.speaker.spoken.count { it == card })
        assertTrue(h.speaker.spoken.any { "Are there people near you" in it })
        assertEquals(HelpStatus.PENDING_NO_SIGNAL, h.state.helpStatus)
        h.send(Event.SignalChanged(true))
        h.send(Event.SignalChanged(true))
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `cellular service changes stay silent after automatic calls have been stopped`() = runTest {
        val h = app()
        h.start()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.send(Event.Button(ButtonKind.CANCEL))
        val spoken = h.speaker.spoken.toList()

        h.send(Event.SignalChanged(false))
        assertFalse(h.state.signalAvailable)
        h.send(Event.SignalChanged(true))
        assertTrue(h.state.signalAvailable)

        assertEquals(spoken, h.speaker.spoken)
        assertEquals(1, h.dialer.dialed.size)
        assertEquals(null, h.state.retry)
    }

    @Test
    fun `ending an incident cancels pending work without recording a handover`() = runTest {
        val h = app()
        h.start()
        h.send(Event.Button(ButtonKind.CALL_HELP))
        val attempt = h.state.activeCall!!
        h.send(Event.CallOutcome(attempt.id, AttemptResult.NO_ANSWER))
        assertTrue(h.state.retry != null)

        h.send(Event.Button(ButtonKind.END_INCIDENT))
        val spoken = h.speaker.spoken.toList()
        assertEquals(IncidentPhase.ENDED, h.state.phase)
        assertTrue(h.state.journal.any { it.type == "phase" && it.text == "incident ended by user" })
        assertEquals(null, h.state.pendingQuestion)
        assertEquals(null, h.state.retry)
        assertEquals(listOf(AttemptResult.NO_ANSWER), h.state.contactAttempts.map { it.result })

        h.coordinator.restore()
        h.send(Event.SignalChanged(false))
        h.send(Event.SignalChanged(true))
        h.send(Event.RetryDue(null))
        h.send(Event.TimerFinished("late"))
        assertEquals(spoken, h.speaker.spoken)
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `when things get life-threatening, the steps come first, not a note-taking sentence`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my wife has chest pain"))
        h.send(Event.Button(edu.aub.helpagent.core.events.ButtonKind.SOMETHING_CHANGED))
        val before = h.speaker.spoken.size
        h.send(Event.UserSpeech("now she is not breathing"))
        val next = h.speaker.spoken.drop(before)
        assertTrue(next.first().startsWith("If they are not breathing, start chest compressions"), "$next")
        assertTrue("now she is not breathing" in h.summary(), "the change is still recorded")
    }

    @Test
    fun `the ambulance is here - asked and confirmed by the user, then the summary is read`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("my friend fainted at work"))
        h.send(Event.UserSpeech("the ambulance is here"))
        assertEquals(QuestionKind.RESPONDER_CONFIRM, h.state.pendingQuestion?.kind)
        assertEquals(edu.aub.helpagent.core.model.IncidentPhase.ACTIVE, h.state.phase, "never assumed")
        assertFalse("the ambulance is here" in h.summary(), "not an observation about the person")
        h.send(Event.UserSpeech("yes"))
        assertEquals(edu.aub.helpagent.core.model.IncidentPhase.RESPONDER_ARRIVED, h.state.phase)
        assertTrue(h.speaker.spoken.any { it.startsWith("Incident started at") }, "the summary is read")

        val h2 = app(); h2.start(); h2.send(Event.UserSpeech("my friend fainted at work"))
        h2.send(Event.UserSpeech("the paramedics arrived")); h2.send(Event.UserSpeech("no"))
        assertEquals(edu.aub.helpagent.core.model.IncidentPhase.ACTIVE, h2.state.phase)
    }

    @Test
    fun `a question before any description is answered, not kept as the report, and nobody is called on it`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("what is the weather today"))
        h.send(Event.UserSpeech("how long will the ambulance take?"))
        assertEquals(0, h.dialer.dialed.size, "called on a question")
        assertFalse(h.state.described)
        assertTrue(h.speaker.spoken.takeLast(2).all { it.endsWith("Tell me what happened to the person.") }, "${h.speaker.spoken}")
        // A question that does say what happened still counts as the description.
        h.send(Event.UserSpeech("what should I do, my friend fell down the stairs"))
        assertTrue(h.state.described)
        assertTrue("First report: what should I do, my friend fell down the stairs" in h.summary())
        assertEquals(1, h.dialer.dialed.size)
    }

    @Test
    fun `the find-signal job for a bystander disappears once the signal is back`() = runTest {
        val h = app(); h.start(); h.send(Event.SignalChanged(false))
        h.send(Event.UserSpeech("my friend fell and hit his head"))
        assertTrue(edu.aub.helpagent.core.helpers.HelperAdvice.waitingTask(h.state, h.config)?.cardId == "no_signal")
        h.send(Event.SignalChanged(true))
        assertFalse(edu.aub.helpagent.core.helpers.HelperAdvice.waitingTask(h.state, h.config)?.cardId == "no_signal", "an out-of-date job was still offered")
    }

    @Test
    fun `arrival statements and questions about arrival are told apart`() {
        val p = edu.aub.helpagent.core.coordinator.SpeechParsers
        for (s in listOf("the ambulance is here", "the paramedics arrived", "help has arrived", "the police are outside", "the ambulance just arrived")) assertTrue(p.respondersHere(s), s)
        for (s in listOf("is the ambulance here?", "when will the ambulance arrive", "has help arrived", "the ambulance is coming", "call the ambulance", "where is the ambulance")) assertFalse(p.respondersHere(s), s)
    }

    @Test
    fun `seizure signs and a leg that cannot move are recognised, and they are not mistaken for moving the person`() {
        assertTrue("seizure" in topics("she is shaking and foaming at the mouth"))
        assertTrue("seizure" in topics("his whole body is jerking"))
        val fall = topics("my grandmother fell down the stairs and cant move her leg")
        assertTrue("fracture" in fall, "$fall")
        assertFalse("moving" in fall, "$fall")
        assertTrue("moving" in topics("can I move him to the sofa"))
        assertFalse("seizure" in topics("he is shivering from the cold"))
    }
}
