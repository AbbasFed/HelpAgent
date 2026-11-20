package edu.aub.helpagent.core

import edu.aub.helpagent.core.helpers.SmsHelperProtocol
import edu.aub.helpagent.core.helpers.SmsHelperProtocol.Incoming
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.testing.Harness
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Helpers by text message: what a reply means, and who may be texted. */
class SmsHelperProtocolTest {
    @Test
    fun `join with or without a name`() {
        assertEquals(Incoming.Join(null), SmsHelperProtocol.parse("JOIN"))
        assertEquals(Incoming.Join("Rami"), SmsHelperProtocol.parse(" join Rami "))
        assertEquals(Incoming.Join("Rami K"), SmsHelperProtocol.parse("Join: Rami K."))
    }

    @Test
    fun `one digit or one word answers a task`() {
        assertEquals(Incoming.Reply(TaskStatus.IN_PROGRESS), SmsHelperProtocol.parse("1"))
        assertEquals(Incoming.Reply(TaskStatus.IN_PROGRESS), SmsHelperProtocol.parse("ok"))
        assertEquals(Incoming.Reply(TaskStatus.DONE), SmsHelperProtocol.parse(" 2 "))
        assertEquals(Incoming.Reply(TaskStatus.DONE), SmsHelperProtocol.parse("Done!"))
        assertEquals(Incoming.Reply(TaskStatus.BLOCKED), SmsHelperProtocol.parse("3"))
        assertEquals(Incoming.Leave, SmsHelperProtocol.parse("0"))
        assertEquals(Incoming.Unknown, SmsHelperProtocol.parse("where should I stand?"))
    }

    @Test
    fun `same phone written differently is the same helper`() {
        assertEquals(SmsHelperProtocol.helperId("+961 70 123 456"), SmsHelperProtocol.helperId("0096170123456"))
        assertEquals("+96170123456", SmsHelperProtocol.numberOf(SmsHelperProtocol.helperId("+961-70-123456")))
        assertEquals("SMSTO:+96170123456:JOIN", SmsHelperProtocol.joinQr("+961 70 123 456"))
    }

    @Test
    fun `emergency numbers and short codes are never texted`() {
        val policy = Harness(llm = null).config.policy
        for (n in listOf("112", "140", "125", "911", "999", "175", "1234")) assertFalse(SmsHelperProtocol.sendable(n, policy), n)
        assertTrue(SmsHelperProtocol.sendable("+96170123456", policy))
    }

    @Test
    fun `task text carries only the title and the reply codes`() {
        val text = SmsHelperProtocol.task("Wait at the street and guide the ambulance")
        assertTrue("Wait at the street" in text && "1 =" in text && "2 =" in text && "3 =" in text)
        assertTrue(text.length <= 160, "must fit one text message")
    }
}
