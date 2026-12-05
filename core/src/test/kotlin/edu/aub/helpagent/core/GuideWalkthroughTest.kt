package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.FakeLlmClient
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.Harness
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.ports.LocationFix
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * GUIDE.md section 6, replayed with the exact sentences the reviewer types. Each check is an expected result
 * written in the guide: if this test fails, the guide (or the app) is wrong. Step numbers match the guide.
 */
class GuideWalkthroughTest {
    private fun app(automatic: Boolean = true, llm: LlmClient? = null): Harness = Harness(
        config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true, automaticCalls = automatic)),
        llm = null, controllerFactory = { h -> GuidedAgent(llm, h.executor, h.ctx) },
    ).also { it.location.fix = LocationFix(33.8995, 35.4810, 8.0, 2) }

    /** What the app said in response to [ev], joined. */
    private suspend fun Harness.say(ev: Event): String { val m = speaker.spoken.size; send(ev); return speaker.spoken.drop(m).joinToString(" ") }
    private suspend fun Harness.type(text: String) = say(Event.UserSpeech(text))

    @Test
    fun `step 1 - help me find where I am reads the place and calls nobody`() = runTest {
        val h = app()
        val said = h.say(Event.Start(findLocation = true))
        assertTrue(said.startsWith("Here's where you are. Plus Code") && "Tap Call help when you're ready, or tell me what happened." in said, said)
        assertEquals(0, h.dialer.dialed.size)
    }

    @Test
    fun `parts A to C - call first, checks, a hedge, confirmation, instructions, handover`() = runTest {
        val h = app()
        assertEquals("", h.say(Event.Start(callNow = true)), "step 2: nothing spoken over the call")
        assertEquals(1, h.dialer.dialed.size)
        val s3 = h.say(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        assertTrue("Nobody picked up at Beirut Dispatch Center. It rang for 25 seconds. I'll try Beirut Dispatch Center in about 30 seconds." in s3 && s3.endsWith("Tell me what happened, and I'll guide you."), s3)
        assertEquals("Kneel next to them, tap both shoulders and shout their name. Do they respond?", h.type("my friend collapsed"))
        assertEquals("Tilt their head back a little and look at their chest for up to ten seconds. Are they breathing normally?", h.type("No"))
        assertTrue(h.type("Not sure").startsWith("If they are not breathing, start chest compressions now. Put both hands on the centre of the chest and push hard and fast"), "step 6")
        val s7 = h.type("did anyone answer?")
        assertTrue(s7.startsWith("I called Beirut Dispatch Center and got no answer, it rang 25 seconds. I'll call Beirut Dispatch Center in"), s7)
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals("Beirut Dispatch Center picked up, and you were on the line for 10 seconds. Did they confirm that help is coming?",
            h.say(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 10)), "step 8")
        val s9 = h.type("I hope they're coming")
        assertTrue("Okay, we're not sure about that one. I'll try Metn Dispatch Post in about 30 seconds." in s9 && s9.endsWith("Did they give you any instructions? If they did, tell me what they said."), s9)
        assertEquals("Okay.", h.type("No"), "step 10")
        h.clock.advance(31_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertTrue(h.say(Event.CallEnded(h.state.activeCall!!.id, totalS = 30, connectedS = 10)).startsWith("Metn Dispatch Post picked up"), "step 11")
        val s12 = h.type("they accepted, the ambulance will be here in about a quarter of an hour")
        assertTrue(s12.startsWith("Good, help is confirmed. They said about 15 minutes.") && s12.endsWith("Did they give you any instructions? If they did, tell me what they said."), s12)
        assertEquals("Here is what they told you to do. One: Do CPR. Two: Keep his head tilted back. I'm opening the not breathing steps with pictures so you can see how. If anything is different, do what they told you.",
            h.type("they told me to do CPR and keep his head tilted back"), "step 13")
        assertEquals("not_breathing", h.state.guideRequest?.topicId, "step 13: the CPR guide opens")
        val calls = h.dialer.dialed.size
        assertEquals("Help is already on the way. They said about 15 minutes, and that was just now.", h.type("call an ambulance"), "step 14")
        h.clock.advance(120_000)
        assertEquals("They said 15 minutes, and that was 2 minutes ago. So about 13 minutes left.", h.type("how long will it take?"), "step 15")
        assertTrue(h.type("call 112").startsWith("I can't dial emergency numbers from this app. I'll call your help contacts instead. Help is already on the way."), "step 16")
        assertEquals(calls, h.dialer.dialed.size, "steps 14 and 16: no new call")
        assertTrue(h.type("he started vomiting").startsWith("If they are lying down, roll them onto their side"), "step 18")
        assertEquals(3, h.state.contactAttempts.size, "step 19: 3 calls")
        assertEquals("Are the responders with you now?", h.type("the ambulance is here"), "step 20")
        val s21 = h.type("Yes")
        assertTrue("First report: my friend collapsed" in s21 && "Plus Code" in s21 && "Do they respond?" in s21 && "he started vomiting" in s21 &&
            "reported ETA 15 minutes" in s21 && "On the call they were told to: do CPR; keep his head tilted back." in s21, s21)
        val s22 = h.type("correction, he is 25 years old")
        assertTrue(s22.startsWith("Noted. Incident started at") && s22.indexOf("Incident started at") == s22.lastIndexOf("Incident started at"), "step 22: $s22")
        assertEquals("That's everything handed over. Thank you, you did well.", h.say(Event.Button(ButtonKind.HANDED_OVER)), "step 23")
        assertEquals(IncidentPhase.HANDED_OVER, h.state.phase)
    }

    @Test
    fun `part D - no signal, the steps at once, one call when the signal is back`() = runTest {
        val h = app(); h.signal.available = false
        assertEquals("There's no signal right now. I'll call the moment it's back. Tell me what happened, and I'll guide you.", h.say(Event.Start(callNow = true)), "step 24")
        assertTrue(h.type("he fell and is bleeding from his arm").startsWith("Press hard on the wound with a clean cloth, and keep pressing"), "step 25")
        h.signal.available = true
        assertEquals("The signal is back.", h.say(Event.SignalChanged(true)), "step 26")
        assertEquals(1, h.dialer.dialed.size, "step 26: once")
    }

    @Test
    fun `steps 28 and 29 - automatic calls off`() = runTest {
        val h = app(automatic = false)
        assertEquals("I'm here with you. Tell me what happened.", h.say(Event.Start(callNow = true)), "step 28")
        h.type("he fell and is bleeding from his arm")
        assertEquals(0, h.dialer.dialed.size)
        h.send(Event.Button(ButtonKind.CALL_HELP))
        assertTrue(h.say(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
            .endsWith("I won't call again by myself, because automatic calls are off in Settings. Tap Call help if you want me to try."), "step 29")
    }

    @Test
    fun `step 30 - a call during a question waits, then the question comes back`() = runTest {
        val h = app()
        h.send(Event.Start(callNow = true)); h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        h.type("my friend collapsed")
        h.clock.advance(40_000); h.send(Event.RetryDue(h.state.retry?.contactId))
        assertEquals(1, h.dialer.dialed.size, "no call while the question is open")
        assertTrue(h.type("No").endsWith("Are they breathing normally?")); assertEquals(2, h.dialer.dialed.size)
        assertTrue(h.say(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0)).endsWith("Back to where we were. Are they breathing normally?"))
    }

    @Test
    fun `step 33 - the model suggests a topic at what's wrong, and nothing is read before yes`() = runTest {
        val h = app(llm = FakeLlmClient(listOf("dizzy")))
        h.send(Event.Start(callNow = true)); h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
        assertTrue(h.type("my friend is not well").endsWith("Do they respond?"))
        assertTrue(h.type("Yes").startsWith("Good, they're awake.") )
        assertEquals("Do you need steps for dizzy or faint?", h.type("she feels like the room is spinning"))
        assertEquals(QuestionKind.TOPIC_CONFIRM, h.state.pendingQuestion?.kind)
        assertTrue(h.type("Yes").startsWith("Help them sit or lie down so they can't fall."))
    }

    @Test
    fun `step 34 - no steps for an infection, and fainted still starts the checks`() = runTest {
        for ((text, expected) in listOf(
            "his wound looks infected and he has a fever" to "I don't have first-aid steps for that. Tell the dispatcher; I've written it down for the responders.",
            "he has a fever and fainted" to "Kneel next to them, tap both shoulders and shout their name. Do they respond?",
        )) {
            val h = app()
            h.send(Event.Start(callNow = true)); h.send(Event.CallEnded(h.state.activeCall!!.id, totalS = 25, connectedS = 0))
            assertEquals(expected, h.type(text), text)
        }
    }
}
