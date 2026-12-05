package edu.aub.helpagent.core.guidance

import kotlinx.serialization.Serializable

/** One screen of a step-by-step guide: a short title, one instruction, and what to draw. */
@Serializable
data class GuideStep(
    val title: String,
    val text: String,
    /** Name of the animated illustration; see [GuideVisuals]. */
    val visual: String,
    /** A countdown shown with this step, e.g. cooling a burn. */
    val timerS: Int? = null,
    /** A beat to follow, e.g. chest compressions. */
    val bpm: Int? = null,
    /** How many times the action is done, e.g. five back blows. */
    val count: Int? = null,
    /** Remind to swap with someone else after this many seconds. */
    val swapS: Int? = null,
    /** Why this step, from the source guideline, with how strong its recommendation is. Shown, not spoken. */
    val why: String? = null,
)

/**
 * Conditions the app has no first-aid steps for (an infection, a fever, a rash): said honestly with [say] instead
 * of guessing a topic or starting the checks. [mayBeUnresponsive] words ("drowsy") still start the checks.
 */
@Serializable
data class NoTopic(val say: String, val keywords: List<String>, val mayBeUnresponsive: List<String> = emptyList()) {
    fun names(text: String): Boolean = GuidanceMatcher.tokens(text).let { w -> keywords.any { GuidanceMatcher.states(w, it) } }
    fun mayMeanUnresponsive(text: String): Boolean = GuidanceMatcher.tokens(text).let { w -> mayBeUnresponsive.any { GuidanceMatcher.states(w, it) } }
}

/** Every illustration the app can draw. A step naming anything else fails the data test. */
object GuideVisuals {
    val KNOWN = setOf(
        "tap_shout", "kneel_beside", "hands_on_chest", "compressions", "breathing",
        "recovery_arm", "recovery_cheek", "recovery_knee", "recovery_roll", "recovery_final",
        "cough", "back_blows", "abdominal_thrusts", "pressure", "more_cloth", "no_remove",
        "clear_area", "cushion_head", "no_mouth", "clock", "sit_rest", "cool_water", "remove_rings",
        "cover_cloth", "no_ice", "keep_still", "support_head", "no_straighten", "support_limb",
        "lie_legs_up", "blanket", "no_food",
        // added with the 2024 AHA / Red Cross first-aid guideline update
        "tourniquet", "pressure_bandage", "ice_cloth", "burn_size", "no_restrain", "chew_tablet",
        "warning_signs", "limb_colour", "leg_cross", "insulate", "warm_drink", "no_rub",
        "ask_dispatcher", "stroke_face", "stroke_arms", "stroke_speech",
        // added with the Canadian Red Cross Comprehensive Guide: allergy, asthma, diabetes, heat
        "epipen_thigh", "inhaler_puff", "sweet_drink", "cool_drink", "shade_move", "cool_fan",
        "move_away", "check_label", "reach_pole", "nose_pinch", "eye_flush", "eye_cover", "scrape_stinger",
    )
}

/**
 * One fixed piece of first-aid guidance. The text is written once, in the data file, and is the
 * only first-aid wording the app ever says: no model writes or rephrases it.
 */
@Serializable
data class GuidanceTopic(
    val id: String,
    val title: String,
    /** Life-threatening: said before anything else. */
    val urgent: Boolean = false,
    /** Whole words or phrases that mean this topic. */
    val keywords: List<String>,
    val say: String,
    /**
     * Words that contradict the topic when present, e.g. "awake" for "not responding". With [weak] set, they cancel
     * only the weak keywords: "infected" stops "wound" from meaning bleeding, but "infected and bleeding" still matches.
     */
    val unless: List<String> = emptyList(),
    /** Keywords that only hint at the topic ("wound"): they count only when no [unless] word is present. */
    val weak: List<String> = emptyList(),
    /** Longer phrases a keyword can be part of without meaning the topic: "blood sugar" is not "blood". */
    val except: List<String> = emptyList(),
    /** The same guidance one action at a time, for the illustrated step-by-step screen. */
    val steps: List<GuideStep> = emptyList(),
    /**
     * A guided check (node id in cards.json `checks`) that decides what applies better than this text, e.g.
     * "he collapsed" asks "do they respond?" and "are they breathing normally?" instead of reading both branches.
     */
    val check: String? = null,
)

/**
 * Finds the guidance topics a sentence is about, by whole-word matching only. It is deliberately
 * strict: a wrong topic is worse than none, because the caller can always ask the user to pick.
 *
 *  - "breathing" never matches the keyword "eat" (whole words, not substrings);
 *  - "he is not bleeding", "no blood", "the bleeding stopped" do not match bleeding (negation);
 *  - "collapsed but awake and talking" does not match "not responding" (contradiction).
 */
object GuidanceMatcher {
    private val NEGATORS = setOf("not", "no", "isn't", "isnt", "wasn't", "wasnt", "aren't", "arent", "without", "never", "don't", "dont", "doesn't", "doesnt", "didn't", "didnt", "stopped", "stop", "neither", "nor")
    private val ENDED = setOf("stopped", "gone", "ended", "finished", "over")

    fun tokens(text: String): List<String> =
        text.lowercase().replace('’', '\'').split(Regex("[^a-z0-9']+")).map { it.trim('\'') }.filter { it.isNotEmpty() }

    /** Index of the first place [phrase] occurs as whole words in [words], or -1. */
    private fun indexOfPhrase(words: List<String>, phrase: List<String>, from: Int = 0): Int {
        if (phrase.isEmpty()) return -1
        for (i in from..words.size - phrase.size) if (words.subList(i, i + phrase.size) == phrase) return i
        return -1
    }

    /**
     * True when [keyword] is stated, not denied, somewhere in [words]. An occurrence that is part of one of the
     * [except] phrases ("blood" in "blood sugar") does not count.
     */
    fun states(words: List<String>, keyword: String, except: List<String> = emptyList()): Boolean {
        val phrase = tokens(keyword)
        val selfNegated = phrase.any { it in NEGATORS || it.startsWith("can't") || it == "cant" || it == "cannot" || it == "won't" || it == "wont" }
        val covered = except.flatMap { e ->
            val ep = tokens(e)
            generateSequence(indexOfPhrase(words, ep).takeIf { it >= 0 }) { i -> indexOfPhrase(words, ep, i + 1).takeIf { it >= 0 } }
                .map { i -> i until i + ep.size }.toList()
        }
        var at = indexOfPhrase(words, phrase)
        while (at >= 0) {
            if (covered.any { r -> at in r && at + phrase.size - 1 in r }) { at = indexOfPhrase(words, phrase, at + 1); continue }
            val before = words.subList((at - 3).coerceAtLeast(0), at)
            val after = words.subList(at + phrase.size, (at + phrase.size + 2).coerceAtMost(words.size))
            val denied = !selfNegated && (before.any { it in NEGATORS } || after.any { it in ENDED })
            if (!denied) return true
            at = indexOfPhrase(words, phrase, at + 1)
        }
        return false
    }

    /** The topics [text] is about, most urgent first, at most [max]. Empty when unsure. */
    fun match(text: String, topics: List<GuidanceTopic>, max: Int = 2): List<GuidanceTopic> {
        val words = tokens(text)
        if (words.isEmpty()) return emptyList()
        return topics.filter { t -> matches(words, t) }
            .sortedByDescending { it.urgent } // stable: keeps the file's priority order within each group
            .take(max)
    }

    /**
     * Without weak keywords an [GuidanceTopic.unless] word cancels the topic (as before). With them, it cancels only
     * the weak ones, so a clear word ("bleeding", "blood", "stabbed") still matches.
     */
    private fun matches(words: List<String>, t: GuidanceTopic): Boolean {
        val contradicted = t.unless.any { states(words, it) }
        if (t.weak.isEmpty()) return !contradicted && t.keywords.any { states(words, it, t.except) }
        return t.keywords.any { k -> states(words, k, t.except) && (k !in t.weak || !contradicted) }
    }

    /** One spoken answer for the matched topics. */
    fun say(topics: List<GuidanceTopic>): String = topics.joinToString(" ") { it.say }
}
