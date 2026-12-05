package edu.aub.helpagent.core.guidance

import java.text.Normalizer

/**
 * The decision model (ml/README.md): reads what the person said and gives a probability for every case.
 * Case ids are the guidance topic ids in cards.json, plus "none" (not a first-aid case). Highest first.
 */
fun interface CaseClassifier {
    fun classify(text: String): List<Pair<String, Float>>
}

/**
 * What the model's probabilities mean for the app. Thresholds are first guesses, to be tuned with phone tests:
 *  - one case at [SURE] or more: that guide;
 *  - otherwise, when the top two together reach [PAIR] (and the top one at least [MIN]): "it's one of these two",
 *    the urgent one first;
 *  - otherwise the model does not know, and the old word matcher and guided checks decide, as before.
 * "none" on top (not an emergency) gives no guide.
 */
object ModelMatcher {
    const val SURE = 0.85f
    const val PAIR = 0.80f
    const val MIN = 0.35f
    const val NONE = "none"

    /**
     * A long story ("we were at a wedding, the drive took three hours, ... and now my father is not breathing") puts
     * the emergency at the end, past what the model reads at once. Long texts are also read as their last 20, 35 and
     * 60 words; the window naming an emergency most surely wins. "Not a case" only when every window says so.
     */
    fun read(text: String, classifier: CaseClassifier): List<Pair<String, Float>> {
        val words = text.trim().split(Regex("\\s+"))
        if (words.size <= 30) return classifier.classify(text)
        val windows = listOf(text) + listOf(20, 35, 60).filter { it < words.size }.map { words.takeLast(it).joinToString(" ") }
        return windows.map { classifier.classify(it) }.maxBy { r -> r.firstOrNull()?.takeIf { it.first != NONE }?.second ?: -1f }
    }

    data class Decision(val topics: List<GuidanceTopic>, val kind: String, val ranked: List<Pair<String, Float>>)

    fun decide(text: String, topics: List<GuidanceTopic>, classifier: CaseClassifier): Decision {
        val ranked = read(text, classifier)
        val byId = topics.associateBy { it.id }
        val top = ranked.getOrNull(0) ?: return Decision(GuidanceMatcher.match(text, topics), "no answer", ranked)
        val second = ranked.getOrNull(1)
        val one = byId[top.first]
        return when {
            top.first == NONE && top.second >= 0.5f -> Decision(emptyList(), "not a case", ranked)
            one != null && top.second >= SURE -> Decision(listOf(one), "sure", ranked)
            one != null && second != null && byId[second.first] != null && top.second >= MIN && top.second + second.second >= PAIR ->
                Decision(listOf(one, byId.getValue(second.first)).sortedByDescending { it.urgent }, "one of two", ranked)
            else -> Decision(GuidanceMatcher.match(text, topics), "unsure: word matcher", ranked)
        }
    }
}

/**
 * BERT uncased WordPiece, the tokenizer the encoder was trained with (bge-small-en-v1.5 vocab.txt):
 * lower case, accents removed, punctuation split off, then greedy longest-match sub-words.
 */
class WordPieceTokenizer(vocab: List<String>, private val maxLen: Int = 128) {
    private val ids = vocab.withIndex().associate { it.value to it.index }
    private val unk = ids.getValue("[UNK]")
    private val cls = ids.getValue("[CLS]")
    private val sep = ids.getValue("[SEP]")

    fun encode(text: String): IntArray {
        val out = ArrayList<Int>()
        out += cls
        for (w in basic(text)) out += pieces(w)
        // Too long: keep the END, where people say what is happening now (the start is usually the backstory).
        val body = if (out.size > maxLen - 1) listOf(cls) + out.takeLast(maxLen - 2) else out
        return (body + sep).toIntArray()
    }

    private fun basic(text: String): List<String> {
        val t = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        val words = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.isNotEmpty()) { words += cur.toString(); cur.clear() } }
        for (c in t) {
            when {
                c.isWhitespace() -> flush()
                c.code == 0 || c.code == 0xfffd || Character.isISOControl(c) -> {}
                isPunct(c) -> { flush(); words += c.toString() }
                else -> cur.append(c)
            }
        }
        flush()
        return words
    }

    private fun isPunct(c: Char): Boolean {
        val cp = c.code
        if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
        return when (Character.getType(c).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
            else -> false
        }
    }

    private fun pieces(word: String): List<Int> {
        if (word.length > 100) return listOf(unk)
        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var found: Int? = null
            while (start < end) {
                val sub = (if (start > 0) "##" else "") + word.substring(start, end)
                val id = ids[sub]
                if (id != null) { found = id; break }
                end--
            }
            if (found == null) return listOf(unk)
            out += found
            start = end
        }
        return out
    }
}
