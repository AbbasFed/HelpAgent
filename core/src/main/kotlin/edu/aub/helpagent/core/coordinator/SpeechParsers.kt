package edu.aub.helpagent.core.coordinator

import edu.aub.helpagent.core.model.AttemptResult

/**
 * Turns what the user says after a call into a call result and an arrival time. Both are
 * deliberately conservative: "accepted" is the one answer that stops the retries, so anything
 * negated, hedged or unclear is never read as accepted, and an arrival time is only taken from
 * an explicit number of minutes or hours.
 */
object SpeechParsers {
    /** "The ambulance is here", "the paramedics arrived": a statement, not the question "is the ambulance here?". */
    fun respondersHere(lower: String): Boolean {
        val t = lower.trim()
        if (t.endsWith("?") || t.startsWith("is ") || t.startsWith("are ") || t.startsWith("when ") || t.startsWith("has ") || t.startsWith("have ")) return false
        return RESPONDERS_HERE.containsMatchIn(t)
    }

    private val RESPONDERS_HERE = Regex("""\b(ambulance|paramedics?|responders?|medics?|police|civil defen[cs]e|red cross|rescue team|help)\b(\s+\w+){0,2}?\s+(is\s+here|are\s+here|has\s+arrived|have\s+arrived|arrived|just\s+arrived|came|is\s+outside|are\s+outside)\b""")

    fun isYes(w: String) = w in setOf("yes", "yeah", "yep", "yes they are", "they are", "yes they're here", "correct", "they're here", "yes please")
    fun isNo(w: String) = w in setOf("no", "nope", "not yet", "no they're not", "no not yet")

    /** "Call 112", "call an ambulance", "phone the police", "call for help": the user wants a call made now. */
    fun asksToCall(lower: String): Boolean =
        Regex("""\b(call|phone|ring|dial|get)\b(\s+\w+){0,3}?\s+(\d{3}|an? ambulance|the ambulance|ambulance|the police|police|emergency|for help|help|someone|the red cross|civil defen[cs]e)\b""").containsMatchIn(lower)

    /** The request names a short emergency number (112, 911, 999, 140...), which the app never dials. */
    fun namesEmergencyNumber(lower: String): Boolean = Regex("""\b\d{3}\b""").containsMatchIn(lower)

    private val UNSURE = Regex("\\b(not sure|unsure|no idea|don'?t think|doubt|don'?t know|do not know|unclear|maybe|i think so|not certain|hard to say|couldn'?t hear|could not hear)\\b")
    private val NO_ANSWER = Regex(
        "\\b(no answer|no one answered|nobody answered|no one picked|nobody picked|didn'?t answer|did not answer|didn'?t pick|did not pick|" +
            "not answering|voicemail|voice mail|busy|no response|kept ringing|just rang|rang out|hung up|line (was |is )?dead|didn'?t connect|did not connect|couldn'?t reach|could not reach|out of service|switched off)\\b",
    )
    /** Somebody answered, but help was not promised. Checked before ACCEPTED because it contains the same words. */
    private val NOT_CONFIRMED = Regex(
        "\\b(not confirm\\w*|didn'?t confirm|did not confirm|couldn'?t confirm|could not confirm|wouldn'?t confirm|haven'?t confirm\\w*|" +
            "not accept\\w*|didn'?t accept|did not accept|refus\\w+|declin\\w+|won'?t come|will not come|can'?t come|cannot come|not coming|aren'?t coming|" +
            "nobody is coming|no one is coming|nobody'?s coming|no commitment|call(ing)? (me |us )?back|would check|will check|check and|reached but|answered but|picked up but|" +
            "can'?t send|cannot send|couldn'?t send|could not send|no ambulance|nothing available|not available|wrong number|not their area|another number)\\b",
    )
    private val ACCEPTED = Regex(
        "\\b(accept\\w*|they are coming|they'?re coming|are coming|is coming|on the way|on their way|on its way|confirmed|they confirm\\w*|sending|will send|dispatch\\w*|" +
            "yes they|they said yes|help is coming|coming now|be here in|arrive in|arriving in)\\b",
    )

    /**
     * Words that turn a following acceptance phrase into a hope, a guess, a condition or a report that
     * nobody said it: "I hope they're coming", "they didn't say if they're coming". Only words BEFORE the
     * acceptance phrase and in the same clause count, so "they're coming, they asked if he is breathing"
     * is still accepted. Found by a fresh review case; see docs/diagnosis-hedged-confirmation.md.
     */
    private val HEDGE = Regex(
        "\\b(if|whether|hope|hoping|hopefully|wish|might|may|probably|perhaps|possibly|think|guess|suppose|supposed|assume|believe|" +
            "try|trying|didn'?t say|did not say|didn'?t tell|did not tell|never said|never told|nobody said|no one said|nobody told|no one told)\\b",
    )
    // Speech recognition can insert a comma after a pause inside the hedge.
    private val CLAUSE_BREAK = Regex("[;.!?:]|\\bbut\\b")
    private val QUESTION_START = Regex("^\\s*(are|is|will|would|did|do|does|has|have|can|could|when|how|why)\\b")

    /** True when any acceptance phrase in [t] is preceded, in its own clause, by a hedge word. */
    private fun hedgedAcceptance(t: String): Boolean = ACCEPTED.findAll(t).any { m ->
        val before = t.substring(0, m.range.first)
        val clauseStart = CLAUSE_BREAK.findAll(before).lastOrNull()?.range?.last?.plus(1) ?: 0
        HEDGE.containsMatchIn(before.substring(clauseStart))
    }

    private val LEADING_YES = Regex("^\\s*(yes|yeah|yep|yup|they did)\\b")

    /**
     * "Yes, in ten minutes", "Yes. Ten minutes.": the answer to "did they confirm that help is coming?" starts
     * with yes and adds the time. A yes followed by a hedge, a doubt, a refusal or a question is not a yes.
     */
    fun isLeadingYes(text: String): Boolean {
        val t = text.lowercase().replace('’', '\'')
        if (!LEADING_YES.containsMatchIn(t) || '?' in t || HEDGE.containsMatchIn(t)) return false
        return outcome(t).let { it == null || it == AttemptResult.ACCEPTED }
    }

    internal fun isHedgedConfirmation(text: String): Boolean =
        hedgedAcceptance(text.lowercase().replace('’', '\''))

    fun outcome(text: String): AttemptResult? {
        val t = text.lowercase().replace('’', '\'')
        return when {
            NOT_CONFIRMED.containsMatchIn(t) -> AttemptResult.REACHED_NOT_CONFIRMED
            UNSURE.containsMatchIn(t) -> AttemptResult.UNSURE
            NO_ANSWER.containsMatchIn(t) -> AttemptResult.NO_ANSWER
            !ACCEPTED.containsMatchIn(t) -> null
            // "Are they coming?" asks, it does not answer: left unrecognised so the app answers it from the record.
            '?' in t || QUESTION_START.containsMatchIn(t) -> null
            // A hoped, guessed or unreported promise is not a promise. UNSURE keeps the retry running.
            hedgedAcceptance(t) -> AttemptResult.UNSURE
            else -> AttemptResult.ACCEPTED
        }
    }

    private val UNITS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90)
    private val NUMBER = "(\\d{1,3}|(?:${TENS.keys.joinToString("|")})(?:[ -](?:${UNITS.keys.take(9).joinToString("|")}))?|${UNITS.keys.joinToString("|")})"
    private val MINUTES = Regex("\\b$NUMBER\\s*(?:mins?|minutes?)\\b")
    private val HOURS = Regex("\\b(half an|an|a|$NUMBER)\\s*(?:hours?|hrs?)\\b")
    private val AND_A_HALF = Regex("\\b(?:hours?|hrs?) and a half\\b")
    private val AND_A_QUARTER = Regex("\\b(?:hours?|hrs?) and a quarter\\b")
    /** "a quarter of an hour" is 15, "three quarters of an hour" 45: never the hour it ends with. */
    private val QUARTER_OF_AN_HOUR = Regex("\\b(three )?quarters? of an? (?:hour|hr)\\b")

    private fun number(token: String): Int? = token.toIntOrNull() ?: UNITS[token] ?: token.split(' ', '-').let { parts ->
        TENS[parts[0]]?.let { tens -> tens + (parts.getOrNull(1)?.let { UNITS[it] } ?: 0) }
    }

    /**
     * Minutes until arrival, from an explicit amount only. A range gives its upper end
     * ("ten to fifteen minutes" -> 15): promising less time than was said would be the worse error.
     */
    fun etaMinutes(text: String): Int? {
        val t = text.lowercase()
        val quarter = QUARTER_OF_AN_HOUR.find(t)?.let { if (it.groupValues[1].isNotEmpty()) 45 else 15 }
        val hours = quarter ?: HOURS.find(t)?.let { m ->
            val base = when (val h = m.groupValues[1]) { "half an" -> 30; "an", "a" -> 60; else -> number(h)?.times(60) }
            base?.plus(if (AND_A_HALF.containsMatchIn(t)) 30 else if (AND_A_QUARTER.containsMatchIn(t)) 15 else 0)
        }
        val minutes = MINUTES.findAll(t).mapNotNull { number(it.groupValues[1]) }.maxOrNull()
        val total = when {
            hours != null && minutes != null -> hours + minutes
            else -> hours ?: minutes
        }
        return total?.takeIf { it in 1..600 }
    }
}
