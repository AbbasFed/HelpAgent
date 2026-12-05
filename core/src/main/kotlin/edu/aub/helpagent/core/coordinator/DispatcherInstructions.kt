package edu.aub.helpagent.core.coordinator

import edu.aub.helpagent.core.guidance.GuidanceMatcher
import edu.aub.helpagent.core.guidance.GuidanceTopic

/**
 * What the person on an answered call told the user to do. The user repeats it in their own words; this
 * turns it into short numbered steps addressed to the user, and finds the illustrated guide that shows how
 * (e.g. "do CPR" -> the CPR steps). Nothing is added or changed: only the lead-in ("they told me to") is
 * removed and "me"/"I" becomes "you", so the steps are exactly what the person on the call said.
 */
object DispatcherInstructions {
    private val NONE = setOf(
        "no", "nope", "nothing", "no instructions", "none", "not really", "no they didn't", "they didn't", "no nothing",
        "no they did not", "they did not", "no they didn't give me anything", "they didn't say anything", "nothing else",
    )
    private val NO_INSTRUCTIONS = Regex(
        """^(?:no[, ]+)?they (?:gave (?:(?:me|us) )?no |(?:didn't|didnt|did not) give (?:(?:me|us) )?(?:any )?)instructions$""",
    )
    private val YES_ONLY = setOf("yes", "yeah", "yep", "they did", "yes they did", "yes they gave me instructions", "yes they told me what to do", "they gave me instructions")

    fun isNone(w: String): Boolean {
        val words = w.replace('’', '\'')
        return words in NONE || NO_INSTRUCTIONS.matches(words)
    }
    fun isYesOnly(w: String) = w in YES_ONLY

    private const val VERBS = "do|keep|check|put|give|press|push|start|lay|lie|turn|roll|stay|call|cover|raise|lift|apply|open|tilt|remove|wait|watch|count|make|let|try|unlock|go|send|bring|hold|place|loosen|cool|run|wash|stop|look|listen|take|sit|move|don'?t|do not|never|tell|clear|support|use"
    private val SPLIT = Regex("""[.;!?\n]+|,\s*(?:and\s+)?(?:then\s+)?|\s+and then\s+|\s+then\s+|\s+after that\s+|\s+and also\s+|\s+and\s+(?=(?:$VERBS)\b)""")
    private val LEAD = Regex(
        """^(?:(?:and|so|then|also|okay|ok|well|yes|yeah|first|second|next|finally)[, ]+)*""" +
            """(?:(?:they|he|she|the (?:dispatcher|operator|paramedic|doctor|nurse|person|lady|man|guy|woman))\s+(?:told|asked|wants?|said|says|tells?|instructed)\s+(?:me|us)?\s*(?:to\s+|that\s+)?(?:(?:i|we)\s+(?:should|have to|need to|must)\s+)?""" +
            """|(?:i|we)\s+(?:have to|need to|should|must)\s+|to\s+)""",
        RegexOption.IGNORE_CASE,
    )
    private val YOU = listOf(
        "myself" to "yourself", "me" to "you", "my" to "your", "i'?m" to "you're", "i" to "you", "we" to "you", "us" to "you",
    ).map { (w, r) -> Regex("\\b$w\\b", RegexOption.IGNORE_CASE) to r }

    /** The instructions as short steps addressed to the user, in the order they were given. */
    fun steps(text: String): List<String> {
        val t = text.replace('’', '\'').trim()
        val pieces = SPLIT.split(t).map { p ->
            var s = p.trim()
            while (true) { val m = LEAD.find(s); if (m == null || m.value.isEmpty()) break; s = s.substring(m.value.length).trim() }
            YOU.forEach { (r, w) -> s = r.replace(s, w) }
            s.trim(' ', ',', '.')
        }.filter { p -> p.count { it.isLetter() } >= 3 && p.lowercase() !in setOf("okay", "yes", "yeah", "and", "then") }
        return pieces.ifEmpty { listOf(t) }.map { it.replaceFirstChar(Char::uppercase) }
    }

    private class Action(val topicId: String, pattern: String, val negationIsPartOfIt: Boolean = false) { val regex = Regex(pattern) }

    private val ACTIONS = listOf(
        Action("not_breathing", """\bcpr\b|chest compressions?|\bcompressions?\b|(?:push|press|pump)(?:ing)?\s+(?:hard\s+|down\s+)?(?:on|in)\s+(?:the middle of\s+)?(?:his|her|their|the)\s+chest|rescue breaths?|mouth to mouth"""),
        Action("choking", """back blows?|heimlich|abdominal thrusts?|(?:hit|slap|pat)\s+(?:him|her|them)\s+(?:hard\s+)?on the back|(?:hit|slap)\s+(?:his|her|their)\s+back"""),
        Action("heavy_bleeding", """pressure on\s+(?:the\s+|his\s+|her\s+|their\s+)?(?:wound|cut|bleeding|leg|arm|head|injury)|press\s+(?:hard\s+|firmly\s+)?on\s+the\s+(?:wound|cut|bleeding)|apply pressure|tourniquet|stop the bleeding"""),
        Action("unresponsive", """recovery position|on (?:his|her|their) side|roll (?:him|her|them)(?: over)?"""),
        Action("seizure", """(?:don'?t|do not)\s+hold\s+(?:him|her|them)\s+down|nothing in (?:his|her|their) mouth|time the seizure""", negationIsPartOfIt = true),
        Action("allergic_reaction", """epi\s?-?pens?|auto-?\s?injectors?|epinephrine|adrenaline\s+(?:pen|shot|injection)"""),
        Action("asthma", """inhalers?|puffers?"""),
        Action("diabetic", """give\s+(?:him|her|them)\s+(?:some\s+)?(?:sugar|juice|candy|sweets?|something sweet)|something sweet|glucose"""),
        Action("heat_illness", """(?:into|in)\s+the\s+shade|cool\s+(?:him|her|them)\s+down|fan\s+(?:him|her|them)|out\s+of\s+the\s+sun"""),
        Action("poisoning", """(?:don'?t|do not)\s+make\s+(?:him|her|them)\s+(?:vomit|throw up|be sick)""", negationIsPartOfIt = true),
        Action("poisoning", """fresh air|(?:bring|keep|find)\s+the\s+(?:bottle|container|packet|pills?)"""),
        Action("drowning", """out of the water|(?:throw|reach)\s+(?:him|her|them)\s+(?:a|the|something)"""),
        Action("nosebleed", """pinch\s+(?:his|her|their|the)\s+nose"""),
        Action("eye_injury", """(?:rinse|flush|wash)\s+(?:out\s+)?(?:his|her|their|the)\s+eyes?"""),
        Action("bites_stings", """scrape\s+(?:out\s+)?the\s+(?:sting|stinger)|wash\s+the\s+(?:bite|sting)|level with (?:the|his|her|their) heart"""),
        Action("burn", """(?:cool|cold|running) water|cool (?:the|his|her|their) burn|under (?:the )?(?:tap|water)"""),
        Action("head_neck", """keep (?:his|her|their) (?:head|neck) still|support (?:his|her|their) (?:head|neck)"""),
        Action("dizzy", """(?:raise|lift|put up) (?:his|her|their) legs|legs up"""),
        Action("cold", """keep (?:him|her|them) warm|blanket|cover (?:him|her|them)"""),
        Action("food_drink", """(?:don'?t|do not)\s+give\s+(?:him|her|them)\s+(?:anything|food|water|something)""", negationIsPartOfIt = true),
        Action("moving", """(?:don'?t|do not)\s+move\s+(?:him|her|them)|keep (?:him|her|them) still""", negationIsPartOfIt = true),
    )
    private val NEGATED = Regex("""(?:don'?t|do not|not|no|never|stop)\s+(?:\w+\s+){0,2}$""")

    private val TOLD = Regex(
        """^(?:(?:and|so|okay|ok|well|yes|yeah)[, ]+)*(?:(?:they|he|she|the (?:dispatcher|operator|paramedic|doctor|nurse|person|lady|man|guy|woman))\s+(?:told|asked|instructed|wants?|want(?:ed)?)\s+(?:me|us)\b|""" +
            """(?:they|he|she|the \w+)\s+said\s+(?:to\b|(?:that\s+)?(?:i|we)\s+(?:should|have to|need to|must)\b)|(?:i|we)\s+(?:have to|need to|should|must)\s+|(?:to\s+)?(?:$VERBS)\b)""",
    )

    /** "They told me to keep him still", "do CPR", "I have to press on the wound": an instruction, not a new report. */
    fun looksLikeInstructions(text: String): Boolean {
        val t = text.lowercase().replace('’', '\'').trim()
        return TOLD.containsMatchIn(t) || ACTIONS.any { it.regex.containsMatchIn(t) }
    }

    /** Guide topics the instructions are about, most urgent first ("do CPR" -> not_breathing). */
    fun topics(text: String, guidance: List<GuidanceTopic>): List<String> {
        val t = text.lowercase().replace('’', '\'')
        val fromActions = ACTIONS.filter { a ->
            a.regex.findAll(t).any { m -> a.negationIsPartOfIt || !NEGATED.containsMatchIn(t.substring(0, m.range.first)) }
        }.map { it.topicId }
        val fromSigns = GuidanceMatcher.match(text, guidance).map { it.id }
        val order = guidance.map { it.id }
        return (fromActions + fromSigns).distinct().filter { it in order }.sortedBy { order.indexOf(it) }
    }
}
