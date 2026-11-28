package edu.aub.helpagent.core.guidance

import kotlinx.serialization.Serializable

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
    /** Words that contradict the topic when present, e.g. "awake" for "not responding". */
    val unless: List<String> = emptyList(),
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

    /** True when [keyword] is stated, not denied, somewhere in [words]. */
    fun states(words: List<String>, keyword: String): Boolean {
        val phrase = tokens(keyword)
        val selfNegated = phrase.any { it in NEGATORS || it.startsWith("can't") || it == "cant" || it == "cannot" || it == "won't" || it == "wont" }
        var at = indexOfPhrase(words, phrase)
        while (at >= 0) {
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
        return topics.filter { t -> t.keywords.any { states(words, it) } && t.unless.none { states(words, it) } }
            .sortedByDescending { it.urgent } // stable: keeps the file's priority order within each group
            .take(max)
    }

    /** One spoken answer for the matched topics. */
    fun say(topics: List<GuidanceTopic>): String = topics.joinToString(" ") { it.say }
}
