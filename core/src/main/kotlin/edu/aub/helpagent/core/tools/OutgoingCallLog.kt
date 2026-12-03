package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.ContactAttempt

/** Match an outgoing log entry to the destination and time window of an app attempt. */
object OutgoingCallLog {
    data class Entry(val number: String?, val startedAt: Long, val connectedSeconds: Int?)

    fun connectedSeconds(attempt: ContactAttempt, endedAt: Long, entries: Sequence<Entry>): Int? {
        val expected = digits(attempt.dialedNumber) ?: return null
        return entries
            .filter { it.startedAt in attempt.startedAt..endedAt && digits(it.number) == expected }
            .take(2)
            .toList()
            .singleOrNull()
            ?.connectedSeconds
            ?.takeIf { it >= 0 }
    }

    private fun digits(number: String?): String? = number
        ?.let(NumberSafety::normalize)
        ?.removePrefix("+")
        ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
}
