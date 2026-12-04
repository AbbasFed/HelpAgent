package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.ContactAttempt
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.LocationStatus

/**
 * Answers to the user's questions ("how long will it take?", "did anyone answer?") built only
 * from the incident record. The language model decides that a sentence is a question; it never
 * writes the answer, so nothing is invented and no medical advice can slip in.
 */
object StatusAnswers {

    private val QUESTION_PHRASES = listOf(
        "how long", "how much time", "when will", "when is", "when are", "eta", "arrive", "arriving", "is help coming", "are they coming", "is anyone coming",
        "who did you call", "who have you called", "did anyone answer", "did they answer", "did someone answer", "anyone answer", "did you call", "have you called",
        "where am i", "where are we", "what is my location", "do you know where",
        "what should i do", "what do i do", "what now", "what next", "what can i do", "what's happening", "what is happening",
    )

    /**
     * True for anything phrased as a question to the app ("how long…", "can I give him water?",
     * "what is the weather?"), as opposed to a statement about what happened.
     */
    fun isQuestionLike(text: String): Boolean {
        val t = text.lowercase().trim()
        return isQuestion(t) || t.endsWith("?") ||
            listOf("can i ", "should i ", "do i ", "may i ", "can we ", "should we ", "is it ok", "is it okay", "what about ",
                "what is ", "what's ", "how do ", "how are ", "how is ", "who is ", "why ", "where is ", "tell me about ",
                // Spoken questions often arrive with no "?" and a misheard word ("Is health coming"), found on the phone.
                "is ", "are ", "will ", "would ", "does ", "did ", "has ", "have ", "could ", "can you ", "when ", "how ", "where ", "who ", "what ").any { t.startsWith(it) }
    }

    /** True when the sentence asks about the incident itself (help, calls, place, next step). */
    fun isQuestion(text: String): Boolean = text.lowercase().replace('’', '\'').let { t -> QUESTION_PHRASES.any { it in t } }

    fun answer(question: String, s: IncidentState, config: AppConfig, now: Long): String {
        val q = question.lowercase()
        fun has(vararg words: String) = words.any { it in q }
        return when {
            has("how long", "when", "eta", "how much time", "minutes", "arrive", "coming") -> eta(s, config, now)
            has("who", "call", "answer", "phone", "reach", "contact") -> calls(s, config, now)
            has("where", "location", "address") -> location(s)
            has("what should", "what do i", "what now", "what next", "next", "help me", "what can") -> nextStep(s, config, now)
            else -> overall(s, config, now)
        }
    }

    fun eta(s: IncidentState, config: AppConfig, now: Long): String = when (s.helpStatus) {
        HelpStatus.CONFIRMED -> {
            val confirmedAt = s.contactAttempts.lastOrNull { it.result == AttemptResult.ACCEPTED }?.endedAt
            val agoMin = confirmedAt?.let { ((now - it) / 60_000).toInt() }
            val eta = s.etaMin
            when {
                eta == null -> "Help is on the way, but they didn't tell us how long."
                agoMin == null || agoMin < 1 -> "They said about $eta minutes, and that was just now."
                agoMin >= eta -> "They said $eta minutes, and that was $agoMin minutes ago, so they should be here any moment."
                else -> "They said $eta minutes, and that was $agoMin minutes ago. So about ${eta - agoMin} minutes left."
            }
        }
        else -> "I can't tell you yet, because help is not confirmed. " + progress(s, config, now)
    }

    fun calls(s: IncidentState, config: AppConfig, now: Long): String {
        if (s.contactAttempts.isEmpty()) return "I haven't called anyone yet. " + progress(s, config, now)
        val lines = s.contactAttempts.takeLast(3).map { describe(it, config) }
        return lines.joinToString(" ") + " " + progress(s, config, now)
    }

    fun describe(a: ContactAttempt, config: AppConfig): String {
        val name = config.directory.contacts.firstOrNull { it.id == a.contactId }?.name?.removeSuffix(" (demo)") ?: "a contact"
        val phone = when (a.answered) {
            true -> ", and you were on the line for ${duration(a.connectedS ?: 0)}"
            false -> a.totalS?.let { ", it rang ${duration(it)}" } ?: ""
            null -> a.totalS?.let { ", the call lasted ${duration(it)}" } ?: ""
        }
        return when (a.result) {
            AttemptResult.INITIATED -> "I'm on the call with $name now."
            AttemptResult.NO_ANSWER -> "I called $name and got no answer$phone."
            AttemptResult.REACHED_NOT_CONFIRMED -> "$name answered but didn't confirm help$phone."
            AttemptResult.ACCEPTED -> "$name accepted" + (a.etaMin?.let { " and said about $it minutes" } ?: "") + "$phone."
            AttemptResult.UNSURE -> "I called $name, but we're not sure how it went$phone."
        }
    }

    fun duration(seconds: Int): String = when {
        seconds == 1 -> "1 second"
        seconds < 60 -> "$seconds seconds"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }

    fun location(s: IncidentState): String = when (s.location.status) {
        LocationStatus.UNKNOWN -> "I don't know where you are yet. Tell me a landmark nearby."
        LocationStatus.GPS_FIX -> "I have your GPS position" + (s.location.accuracyM?.let { ", accurate to about ${it.toInt()} metres." } ?: ".")
        LocationStatus.USER_REPORTED -> "You told me you're near ${s.location.label}, but I couldn't match it to a place I know."
        LocationStatus.RESOLVED -> "You're at ${s.location.label}."
        LocationStatus.AMBIGUOUS -> "I'm not sure which ${s.location.label} you mean."
    }

    fun nextStep(s: IncidentState, config: AppConfig, now: Long): String {
        val card = config.cards.card(s.activeCardId ?: "")
        return card?.spoken ?: progress(s, config, now)
    }

    fun overall(s: IncidentState, config: AppConfig, now: Long): String = when (s.helpStatus) {
        HelpStatus.CONFIRMED -> eta(s, config, now)
        else -> progress(s, config, now)
    }

    /** A short acknowledgement after recording what the user said; varied so it does not sound like a recording. */
    fun noted(s: IncidentState): String = listOf("Okay, I've noted that.", "Got it, that's written down.", "Thanks, I've added that.")[s.observations.size % 3]

    /** One sentence about what is happening with the request for help right now. */
    fun progress(s: IncidentState, config: AppConfig, now: Long): String {
        fun name(id: String?) = config.directory.contacts.firstOrNull { it.id == id }?.name?.removeSuffix(" (demo)") ?: "the next contact"
        val active = s.activeCall
        val retry = s.retry
        return when {
            s.helpStatus == HelpStatus.CONFIRMED -> "Help is on the way."
            active != null -> "I'm calling ${name(active.contactId)} right now."
            s.helpStatus == HelpStatus.PENDING_NO_SIGNAL -> "There's no phone signal, so I'll call the moment it's back."
            retry != null -> "I'll call ${name(retry.contactId)} in ${((retry.dueAt - now) / 1000).coerceAtLeast(0)} seconds."
            s.helpStatus != HelpStatus.CONFIRMED && edu.aub.helpagent.core.policy.PolicyEngine(config).noCallReason(s) != null ->
                "Nobody has confirmed yet. " + edu.aub.helpagent.core.policy.PolicyEngine(config).noCallReason(s)
            s.contactAttempts.isEmpty() -> "Tap Call help and I'll call right away."
            else -> "Nobody has confirmed yet. Tap Call help and I'll try again."
        }
    }
}
