package edu.aub.helpagent.core.guidance

import kotlinx.serialization.Serializable

/**
 * The guided checks: a small fixed question tree that decides *which* fixed guidance applies when the
 * user's words alone don't say ("my friend isn't feeling well", "what should I do?", "he collapsed").
 *
 * Division of work (see docs/guided-checks.md):
 *  - the guidance topics in cards.json are the knowledge: reviewed text, looked up by id;
 *  - this tree is the workflow: which question comes next, decided by code, never by a model;
 *  - a model may at most turn an unclear reply into yes / no / not sure.
 *
 * A branch is either another node id, or `topic:<id>` to say that guidance topic and end the checks.
 */
@Serializable
data class CheckNode(
    val id: String,
    /** The question, said and shown. */
    val ask: String,
    /** Said before the question the first time this node is reached (an instruction, e.g. "tap their shoulders"). */
    val lead: String? = null,
    val yes: String? = null,
    val no: String? = null,
    /** Where "not sure" goes. Always the safer branch, e.g. not sure they breathe -> start compressions. */
    val unsure: String? = null,
    /** Free answer instead of yes/no: the reply is matched against the guidance topics; [fallback] when nothing matches. */
    val free: Boolean = false,
    val fallback: String? = null,
    /** Phrases that mean yes / no for this question ("awake" means they respond). Negation-aware, like topic keywords. */
    val yesWords: List<String> = emptyList(),
    val noWords: List<String> = emptyList(),
    /** Urgent topics whose words are just an answer here, not a jump: "he's unconscious" answers "do they respond?" with no. */
    val topicAnswers: Map<String, String> = emptyMap(),
)

/** A fixed ending that is not a topic (e.g. "breathing but not responding: recovery position"). */
@Serializable
data class CheckLeaf(val id: String, val say: String, /** Topic whose illustrated steps fit, offered under the answer. */ val topic: String? = null)

@Serializable
data class CheckFlow(
    val start: String,
    val nodes: List<CheckNode>,
    val leaves: List<CheckLeaf> = emptyList(),
    /** How many times one question is asked again after an unclear reply before taking its "not sure" branch. */
    val maxReasks: Int = 1,
) {
    fun node(id: String?) = nodes.firstOrNull { it.id == id }
    fun leaf(id: String?) = leaves.firstOrNull { it.id == id }
}

enum class CheckAnswer { YES, NO, UNSURE }

/** What to do after a reply. */
sealed interface CheckStep {
    /** Ask this node's question next. */
    data class Ask(val node: CheckNode) : CheckStep
    /** Say these topics and end the checks. */
    data class Topics(val topics: List<GuidanceTopic>) : CheckStep
    /** Say this fixed ending and end the checks. */
    data class Leaf(val leaf: CheckLeaf) : CheckStep
    /** The reply could not be read; ask again (or the caller may ask a model first). */
    data object Unclear : CheckStep
}

object CheckEngine {
    private val UNSURE_PHRASES = listOf(
        "not sure", "unsure", "don't know", "dont know", "do not know", "no idea", "can't tell", "cant tell", "cannot tell",
        "maybe", "i think", "i guess", "hard to tell", "not certain", "kind of", "sort of",
    )
    private val BARE_YES = setOf("yes", "yeah", "yep", "yup", "yea", "ok", "okay", "correct", "right", "sure")
    private val BARE_NO = setOf("no", "nope", "nah", "not")

    /** Reads a reply to a yes/no question. Unsure is checked first so "I don't know" never reads as "no". */
    fun answer(node: CheckNode, text: String): CheckAnswer? {
        val words = GuidanceMatcher.tokens(text)
        if (words.isEmpty()) return null
        val joined = words.joinToString(" ")
        if (UNSURE_PHRASES.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(joined) }) return CheckAnswer.UNSURE
        if (node.noWords.any { GuidanceMatcher.states(words, it) }) return CheckAnswer.NO
        if (node.yesWords.any { GuidanceMatcher.states(words, it) }) return CheckAnswer.YES
        return when (words.first()) {
            in BARE_YES -> CheckAnswer.YES
            in BARE_NO -> CheckAnswer.NO
            else -> null
        }
    }

    /**
     * Reads the first question's answer from a report that was not a reply to it ("my brother is unconscious"):
     * only this question's own yes/no words count. Hedges ("I think", "maybe") and a bare yes or no answer
     * nothing here, because the question was never asked.
     */
    fun answerFromReport(node: CheckNode, text: String): CheckAnswer? {
        val words = GuidanceMatcher.tokens(text)
        return when {
            node.noWords.any { GuidanceMatcher.states(words, it) } -> CheckAnswer.NO
            node.yesWords.any { GuidanceMatcher.states(words, it) } -> CheckAnswer.YES
            else -> null
        }
    }

    /** Where a branch leads. Unknown targets end the checks with nothing, which a data test forbids. */
    fun go(flow: CheckFlow, target: String?, topics: List<GuidanceTopic>): CheckStep? {
        if (target == null) return null
        if (target.startsWith("topic:")) return topics.firstOrNull { it.id == target.removePrefix("topic:") }?.let { CheckStep.Topics(listOf(it)) }
        flow.leaf(target)?.let { return CheckStep.Leaf(it) }
        return flow.node(target)?.let { CheckStep.Ask(it) }
    }

    /**
     * The next step after [text] was said in reply to [node]. Order matters, and is the safety rule:
     *  1. an urgent topic in the reply ("he stopped breathing") jumps straight to it, whatever was asked;
     *  2. a free question takes any matched topic, or its fallback;
     *  3. a yes/no question follows the answer;
     *  4. otherwise a non-urgent topic in the reply is said ("yes, and he burned his hand" answers first);
     *  5. otherwise the reply is unclear.
     */
    fun next(flow: CheckFlow, node: CheckNode, text: String, topics: List<GuidanceTopic>): CheckStep {
        val matched = GuidanceMatcher.match(text, topics)
        val asAnswer = matched.firstNotNullOfOrNull { t -> node.topicAnswers[t.id]?.let { parse(it) } }
        val jump = matched.filter { it.urgent && it.id !in node.topicAnswers }
        if (jump.isNotEmpty()) return CheckStep.Topics(jump)
        if (node.free) return if (matched.isNotEmpty()) CheckStep.Topics(matched) else go(flow, node.fallback, topics) ?: CheckStep.Unclear
        val a = asAnswer ?: answer(node, text)
        if (a != null) return follow(flow, node, a, topics)
        if (matched.isNotEmpty()) return CheckStep.Topics(matched)
        return CheckStep.Unclear
    }

    fun follow(flow: CheckFlow, node: CheckNode, a: CheckAnswer, topics: List<GuidanceTopic>): CheckStep {
        val target = when (a) { CheckAnswer.YES -> node.yes; CheckAnswer.NO -> node.no; CheckAnswer.UNSURE -> node.unsure ?: node.no }
        return go(flow, target, topics) ?: CheckStep.Unclear
    }

    private fun parse(s: String) = when (s.lowercase()) { "yes" -> CheckAnswer.YES; "no" -> CheckAnswer.NO; else -> CheckAnswer.UNSURE }

    /** The topic ids the checks starting at [from] can end on, including the topics behind leaves. */
    fun reachableTopics(flow: CheckFlow, from: String): Set<String> {
        val seen = mutableSetOf<String>()
        val found = mutableSetOf<String>()
        fun walk(target: String?) {
            if (target == null || !seen.add(target)) return
            if (target.startsWith("topic:")) { found += target.removePrefix("topic:"); return }
            flow.leaf(target)?.let { l -> l.topic?.let { found += it }; return }
            flow.node(target)?.let { n -> listOf(n.yes, n.no, n.unsure, n.fallback).forEach(::walk) }
        }
        walk(from)
        return found
    }

    /** Every branch target that does not exist. Empty for valid data. */
    fun brokenLinks(flow: CheckFlow, topics: List<GuidanceTopic>): List<String> {
        val targets = flow.nodes.flatMap { n -> listOfNotNull(n.yes, n.no, n.unsure, n.fallback).map { n.id to it } } + ("start" to flow.start)
        val broken = targets.filter { (_, t) ->
            if (t.startsWith("topic:")) topics.none { it.id == t.removePrefix("topic:") } else flow.node(t) == null && flow.leaf(t) == null
        }.map { (from, t) -> "$from -> $t" }
        val badTopicAnswers = flow.nodes.flatMap { n -> n.topicAnswers.keys.filter { k -> topics.none { it.id == k } }.map { "${n.id}: topicAnswers $it" } }
        val badLeafTopics = flow.leaves.mapNotNull { l -> l.topic?.takeIf { t -> topics.none { it.id == t } }?.let { "${l.id}: topic $it" } }
        val missingUnsure = flow.nodes.filter { !it.free && it.unsure == null && it.no == null }.map { "${it.id}: no not-sure branch" }
        return broken + badTopicAnswers + badLeafTopics + missingUnsure
    }
}
