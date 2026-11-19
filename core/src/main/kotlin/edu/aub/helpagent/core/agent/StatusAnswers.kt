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
                eta == null -> "Help is confirmed, but they did not give a time."
                agoMin == null || agoMin < 1 -> "They said about $eta minutes."
                agoMin >= eta -> "They said $eta minutes, $agoMin minutes ago. They should be here any moment."
                else -> "They said $eta minutes, $agoMin minutes ago. About ${eta - agoMin} minutes left."
            }
        }
        else -> "I cannot say yet: help is not confirmed. " + progress(s, config, now)
    }

    fun calls(s: IncidentState, config: AppConfig, now: Long): String {
        if (s.contactAttempts.isEmpty()) return "I have not called anyone yet. " + progress(s, config, now)
        val lines = s.contactAttempts.takeLast(3).map { describe(it, config) }
        return lines.joinToString(" ") + " " + progress(s, config, now)
    }

    fun describe(a: ContactAttempt, config: AppConfig): String {
        val name = config.directory.contacts.firstOrNull { it.id == a.contactId }?.name?.removeSuffix(" (demo)") ?: "a contact"
        val phone = when (a.answered) {
            true -> "answered, ${duration(a.connectedS ?: 0)} on the line"
            false -> "not answered" + (a.totalS?.let { ", rang ${duration(it)}" } ?: "")
            null -> a.totalS?.let { "lasted ${duration(it)}" }
        }
        val result = when (a.result) {
            AttemptResult.INITIATED -> "in progress"
            AttemptResult.NO_ANSWER -> "no answer"
            AttemptResult.REACHED_NOT_CONFIRMED -> "reached, help not confirmed"
            AttemptResult.ACCEPTED -> "help accepted" + (a.etaMin?.let { ", $it minutes" } ?: "")
            AttemptResult.UNSURE -> "result not sure"
        }
        return "$name: $result" + (phone?.let { " ($it)" } ?: "") + "."
    }

    fun duration(seconds: Int): String = if (seconds < 60) "$seconds seconds" else "${seconds / 60} min ${seconds % 60} s"

    fun location(s: IncidentState): String = when (s.location.status) {
        LocationStatus.UNKNOWN -> "I do not know where you are yet. Tell me a nearby landmark."
        LocationStatus.GPS_FIX -> "I have your GPS position" + (s.location.accuracyM?.let { ", accurate to about ${it.toInt()} metres." } ?: ".")
        LocationStatus.USER_REPORTED -> "You told me you are near ${s.location.label}. I could not match it to a known landmark."
        LocationStatus.RESOLVED -> "You are at ${s.location.label}."
        LocationStatus.AMBIGUOUS -> "I am not sure which ${s.location.label} you mean."
    }

    fun nextStep(s: IncidentState, config: AppConfig, now: Long): String {
        val card = config.cards.card(s.activeCardId ?: "")
        return (card?.let { "${it.title}. ${it.body} " } ?: "") + progress(s, config, now)
    }

    fun overall(s: IncidentState, config: AppConfig, now: Long): String = when (s.helpStatus) {
        HelpStatus.CONFIRMED -> eta(s, config, now)
        else -> progress(s, config, now)
    }

    /** One sentence about what is happening with the request for help right now. */
    fun progress(s: IncidentState, config: AppConfig, now: Long): String {
        fun name(id: String?) = config.directory.contacts.firstOrNull { it.id == id }?.name?.removeSuffix(" (demo)") ?: "the next contact"
        val active = s.activeCall
        val retry = s.retry
        return when {
            s.helpStatus == HelpStatus.CONFIRMED -> "Help is on the way."
            active != null -> "I am calling ${name(active.contactId)} now."
            s.helpStatus == HelpStatus.PENDING_NO_SIGNAL -> "There is no phone signal. I will call as soon as it returns."
            retry != null -> "I will call ${name(retry.contactId)} in ${((retry.dueAt - now) / 1000).coerceAtLeast(0)} seconds."
            s.contactAttempts.isEmpty() -> "Press Call help and I will call right away."
            else -> "Nobody has confirmed yet. Press Call help to try again."
        }
    }
}
