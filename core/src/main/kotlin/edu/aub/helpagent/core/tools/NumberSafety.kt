package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.data.Policy

/**
 * Calling safety (section 5): only allow-listed test numbers may be dialled; short codes and
 * known emergency numbers are hard-rejected regardless of what the directory or the LLM says.
 */
object NumberSafety {

    /** Emergency / short codes that are always rejected even if someone puts them in the allow-list. */
    val BUILTIN_BLOCKED: Set<String> = setOf(
        "112", "911", "999", "000", "100", "101", "102", "108", "110", "118", "119", "122", "123",
        "125", "140", "144", "145", "175", "15", "17", "18", "19", "911", "933", "997", "998",
    )

    sealed class Verdict {
        data object Allowed : Verdict()
        data class Rejected(val reason: String) : Verdict()
    }

    fun normalize(number: String): String = number.filter { it.isDigit() || it == '+' }

    fun check(rawNumber: String, allowedNumbers: Collection<String>, policy: Policy): Verdict {
        val n = normalize(rawNumber)
        if (n.isEmpty()) return Verdict.Rejected("empty number")
        val digits = n.removePrefix("+")
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return Verdict.Rejected("not a phone number: $rawNumber")
        if (digits in BUILTIN_BLOCKED || digits in policy.blockedNumbers.map(::normalize).map { it.removePrefix("+") }) {
            return Verdict.Rejected("emergency/short code $rawNumber is blocked in this demo")
        }
        if (digits.length <= policy.shortCodeMaxDigits) {
            return Verdict.Rejected("short code $rawNumber is blocked in this demo")
        }
        val allowed = allowedNumbers.map(::normalize)
        if (n !in allowed) return Verdict.Rejected("number $rawNumber is not in the allow-list")
        return Verdict.Allowed
    }
}
