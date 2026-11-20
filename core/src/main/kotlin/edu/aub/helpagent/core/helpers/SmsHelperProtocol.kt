package edu.aub.helpagent.core.helpers

import edu.aub.helpagent.core.data.Policy
import edu.aub.helpagent.core.model.TaskStatus

/**
 * Helpers by text message: works at any distance and needs no app and no Wi-Fi, only mobile
 * signal. A bystander scans one QR code, which opens a ready-written "JOIN" text to this phone.
 * Tasks go out as one text; the helper answers with a single digit.
 *
 * As with the web page, a helper only ever receives a task title.
 */
object SmsHelperProtocol {
    sealed class Incoming {
        data class Join(val name: String?) : Incoming()
        data class Reply(val status: TaskStatus) : Incoming()
        data object Leave : Incoming()
        data object Unknown : Incoming()
    }

    fun parse(body: String): Incoming {
        val t = body.trim()
        val u = t.uppercase().trim('.', '!', ' ')
        return when {
            u.startsWith("JOIN") -> Incoming.Join(t.drop(4).trim(' ', ':', '-', '.').take(24).ifBlank { null })
            u in setOf("1", "ACCEPT", "ACCEPTED", "YES", "OK") -> Incoming.Reply(TaskStatus.IN_PROGRESS)
            u in setOf("2", "DONE", "FINISHED") -> Incoming.Reply(TaskStatus.DONE)
            u in setOf("3", "CANT", "CAN'T", "CANNOT", "NO") -> Incoming.Reply(TaskStatus.BLOCKED)
            u in setOf("0", "STOP", "LEAVE") -> Incoming.Leave
            else -> Incoming.Unknown
        }
    }

    /** "+961 70 123 456" and "0096170123456" are the same helper. */
    fun normalize(number: String): String {
        val digits = number.filter { it.isDigit() }
        return "+" + if (number.trim().startsWith("00")) digits.drop(2) else digits
    }

    fun helperId(number: String) = PREFIX + normalize(number)
    fun isSmsHelper(helperId: String) = helperId.startsWith(PREFIX)
    fun numberOf(helperId: String) = helperId.removePrefix(PREFIX)

    /** QR content that opens the helper's messaging app with the text already written. */
    fun joinQr(ownNumber: String) = "SMSTO:${normalize(ownNumber)}:JOIN"

    fun welcome() = "Help Agent: thank you for helping. You will get one task by text. Reply 0 to leave."
    fun task(title: String) = "Help Agent task: $title. Reply 1 = I accept, 2 = done, 3 = I can't."
    fun ack(status: TaskStatus): String? = when (status) {
        TaskStatus.DONE -> "Help Agent: thank you, noted as done."
        TaskStatus.BLOCKED -> "Help Agent: understood, I will ask someone else."
        else -> null // accepting needs no reply; every text costs the sender money
    }
    fun unknown() = "Help Agent: reply 1 = I accept, 2 = done, 3 = I can't, 0 = leave."

    /**
     * Texts are only ever sent to a number that texted JOIN first, and never to a short code or
     * an emergency number even then.
     */
    fun sendable(number: String, policy: Policy): Boolean {
        val digits = number.filter { it.isDigit() }
        return digits.length > policy.shortCodeMaxDigits && policy.blockedNumbers.none { it.filter(Char::isDigit) == digits }
    }

    private const val PREFIX = "sms:"
}
