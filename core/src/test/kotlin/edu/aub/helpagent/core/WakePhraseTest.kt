package edu.aub.helpagent.core

import edu.aub.helpagent.core.agent.WakePhrase
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Help me, agent" starts an incident with the app closed: it must be heard, and near misses must not count. */
class WakePhraseTest {
    @Test
    fun `the phrase is recognised however the recogniser writes it`() {
        for (s in listOf("help me agent", "Help me, agent", "HELP ME AGENT!", "help me agent please", "oh no help me agent", "help me, agents", "Help me... agent"))
            assertTrue(WakePhrase.matches(s), "missed '$s'")
    }

    @Test
    fun `near misses and everyday sentences do not start an incident`() {
        for (s in listOf("", "help me", "agent", "help agent", "help me with the agent file", "can you help me find the agent", "the agent will help me",
                "help me out", "help mean agent", "real estate agent", "help him agent", "me agent help"))
            assertFalse(WakePhrase.matches(s), "started on '$s'")
    }
}
