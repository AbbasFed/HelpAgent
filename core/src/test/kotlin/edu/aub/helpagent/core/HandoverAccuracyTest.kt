package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.LlmClient
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.LlmResponse
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.eval.TEST_SETTINGS
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.testing.Harness
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The summary read to the responders must match the record: nothing reported is called verified,
 * nothing unconfirmed is called confirmed, nothing is left out that the user said.
 */
class HandoverAccuracyTest {
    private fun app(gps: Boolean = true, llm: LlmClient? = null, vision: Boolean = false): Harness =
        Harness(config = ConfigLoader.fromResources(TEST_SETTINGS.copy(explainFirst = true)), llm = null,
            controllerFactory = { h -> GuidedAgent(llm, h.executor, h.ctx, vision = vision) })
            .also { it.location.fix = if (gps) LocationFix(33.8995, 35.4810, 8.0, 2) else null }

    private fun Harness.handover() = HandoverBuilder(config).build(state, clock.now())
    private fun Harness.text() = handover().fullText(moreDetail = true)

    @Test
    fun `what the user first said is reported as what happened`() = runTest {
        val h = app(); h.start()
        h.send(Event.UserSpeech("my friend collapsed in the parking lot"))
        val summary = h.handover().section("summary")!!.spoken(false)
        assertTrue("my friend collapsed in the parking lot" in summary, summary)
        assertTrue("(reported)" in summary, "the user's account is reported, not verified: $summary")
        assertFalse("No description" in summary, summary)
    }

    @Test
    fun `help that was not confirmed is never described as confirmed`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.NO_ANSWER))
        h.send(Event.RetryDue(h.state.retry?.contactId))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.REACHED_NOT_CONFIRMED))
        val t = h.text()
        assertFalse("Help confirmed" in t, t)
        assertFalse(Regex("ETA \\d").containsMatchIn(t), "an arrival time appeared without a confirmation: $t")
        assertTrue("did not confirm help" in t, t)
        assertTrue("whether help is coming" in t, t)
        assertTrue("result no answer" in t && "result reached not confirmed" in t, "every call and its real result is listed: $t")
    }

    @Test
    fun `the arrival time is exactly the one given with the confirmation, or unknown`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.CallOutcome(h.state.activeCall!!.id, AttemptResult.ACCEPTED, 12))
        assertTrue("reported ETA 12 minutes" in h.text())

        val h2 = app(); h2.start(); h2.send(Event.UserSpeech("he fell"))
        h2.send(Event.CallOutcome(h2.state.activeCall!!.id, AttemptResult.ACCEPTED, null))
        val t = h2.text()
        assertTrue("ETA unknown" in t && "Unknown: ETA" in t, t)
    }

    @Test
    fun `a photo description stays marked as not verified`() = runTest {
        val llm = object : LlmClient {
            override val id = "fake-vision"
            override suspend fun complete(request: LlmRequest) = LlmResponse("A man lying on the floor next to a chair.", 10, 10)
        }
        val h = app(llm = llm, vision = true); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.UserPhoto("/tmp/photo.jpg"))
        val line = h.handover().section("observations")!!.lines.first { "photo" in it }
        assertTrue("not verified" in line && "(reported" in line, line)
    }

    @Test
    fun `first-aid steps that were only shown are never listed as done`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he is bleeding a lot"))
        h.send(Event.GuideOpened("heavy_bleeding"))
        val actions = h.handover().section("actions")!!.spoken(false)
        assertTrue("not confirmed as done" in actions, actions)
        assertFalse(Regex("Confirmed done:[^.]*Bleeding").containsMatchIn(actions), actions)
    }

    @Test
    fun `GPS, a matched place and an unmatched place are worded differently`() = runTest {
        val gps = app(gps = true); gps.start(); gps.send(Event.UserSpeech("he fell"))
        assertTrue("verified by GPS" in gps.text())

        val named = app(gps = false); named.start(); named.send(Event.UserSpeech("he fell")); named.send(Event.UserSpeech("Jafet library"))
        val t = named.text()
        assertTrue("reported by the user and matched to Jafet" in t, t)
        assertFalse("verified by GPS" in t)

        val unknownPlace = app(gps = false); unknownPlace.start(); unknownPlace.send(Event.UserSpeech("he fell")); unknownPlace.send(Event.UserSpeech("behind the blue kiosk"))
        val u = unknownPlace.text()
        assertTrue("not matched to a known place" in u || "Location unknown" in u, u)
        assertFalse("verified" in u.substringAfter("Location.").substringBefore("Latest observations"), u)
    }

    @Test
    fun `a change and a correction both reach the summary that is read`() = runTest {
        val h = app(); h.start(); h.send(Event.UserSpeech("he fell"))
        h.send(Event.Button(ButtonKind.SOMETHING_CHANGED)); h.send(Event.UserSpeech("he stopped answering me"))
        h.send(Event.Button(ButtonKind.RESPONDER_ARRIVED))
        h.send(Event.UserSpeech("correction: he is diabetic"))
        val t = h.text()
        assertTrue("he stopped answering me (reported by user)" in t, t)
        assertTrue("he is diabetic" in t, t)
    }

    @Test
    fun `an incident with nothing recorded invents nothing`() = runTest {
        val h = app(gps = false); h.start()
        val t = h.text()
        assertTrue("Location unknown" in t)
        assertTrue("No help has been requested yet" in t)
        assertTrue("No actions were confirmed as done" in t)
        assertTrue("what happened to the person" in t)
        assertFalse("verified" in t, t)
    }
}
