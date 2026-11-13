package edu.aub.helpagent.core

import edu.aub.helpagent.core.data.Contact
import edu.aub.helpagent.core.data.ContactType
import edu.aub.helpagent.core.data.Directory
import edu.aub.helpagent.core.data.Settings
import edu.aub.helpagent.core.testing.Harness
import edu.aub.helpagent.core.testing.TEST_SETTINGS
import edu.aub.helpagent.core.tools.NumberSafety
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import edu.aub.helpagent.core.data.ConfigLoader
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Calling safety: emergency numbers and short codes are hard-rejected at tool level. */
class NumberSafetyTest {
    private val policy = ConfigLoader.fromResources(TEST_SETTINGS).policy
    private val allow = TEST_SETTINGS.allowedNumbers

    @Test
    fun `allow-listed number passes`() {
        assertEquals(NumberSafety.Verdict.Allowed, NumberSafety.check("+961 70 000 001", allow, policy))
    }

    @Test
    fun `emergency numbers are rejected even when allow-listed`() {
        for (n in listOf("112", "140", "125", "911", "999", "175", "+112", "1-1-2")) {
            val v = NumberSafety.check(n, allow + n, policy)
            assertTrue(v is NumberSafety.Verdict.Rejected, "expected reject for $n")
        }
    }

    @Test
    fun `short codes and non-allow-listed numbers are rejected`() {
        assertTrue(NumberSafety.check("1234", allow + "1234", policy) is NumberSafety.Verdict.Rejected)
        assertTrue(NumberSafety.check("+96170999999", allow, policy) is NumberSafety.Verdict.Rejected)
        assertTrue(NumberSafety.check("", allow, policy) is NumberSafety.Verdict.Rejected)
        assertTrue(NumberSafety.check("abc", allow, policy) is NumberSafety.Verdict.Rejected)
    }

    @Test
    fun `call_demo_contact refuses to dial an emergency number placed in the directory`() = runTest {
        val base = ConfigLoader.fromResources(TEST_SETTINGS)
        val evil = Contact("c_evil", "Evil", ContactType.DISPATCH, "evil", 33.9, 35.5, "x")
        val cfg = base.copy(
            directory = Directory(base.directory.contacts + evil),
            settings = Settings(testNumbers = TEST_SETTINGS.testNumbers + ("evil" to "112")),
        )
        val h = Harness(config = cfg)
        val r = h.executor.run(ToolCall(ToolNames.CALL_DEMO_CONTACT, buildJsonObject { put("contact_id", JsonPrimitive("c_evil")) }))
        assertFalse(r.ok)
        assertTrue(r.output.toString().contains("blocked"))
        assertTrue(h.dialer.dialed.isEmpty())
        assertTrue(h.state.contactAttempts.isEmpty())
    }

    @Test
    fun `contact without configured slot is not eligible and cannot be dialled`() = runTest {
        val h = Harness(config = ConfigLoader.fromResources(Settings(testNumbers = mapOf("test1" to "+96170000001"))))
        assertTrue(h.policy.eligibleContacts(h.state).all { it.slot == "test1" })
        val r = h.executor.run(ToolCall(ToolNames.CALL_DEMO_CONTACT, buildJsonObject { put("contact_id", JsonPrimitive("c_dispatch_metn")) }))
        assertFalse(r.ok)
        assertTrue(h.dialer.dialed.isEmpty())
    }
}
