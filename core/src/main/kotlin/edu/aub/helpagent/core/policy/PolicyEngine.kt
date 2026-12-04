package edu.aub.helpagent.core.policy

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.data.Contact
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.tools.ToolNames
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic rules from section 5 of the spec, driven by policy.json.
 * The LLM never decides any of this; it only gets the result as "allowed actions".
 */
class PolicyEngine(private val config: AppConfig) {

    val policy get() = config.policy

    /** False when the user turned automatic calls off in Settings: only Call help (or asking for a call) dials. */
    val automaticCalls get() = config.settings.automaticCalls

    /** True only when policy.json sets a call limit and this incident has reached it. There is no limit by default. */
    fun limitReached(state: IncidentState): Boolean = policy.retry.maxAttemptsTotal?.let { state.contactAttempts.size >= it } ?: false

    // ---------- Retry ----------

    sealed class RetryDecision {
        data object Eligible : RetryDecision()
        data class NotEligible(val reason: String) : RetryDecision()
    }

    fun retryEligibility(state: IncidentState): RetryDecision = when {
        // Once responders are here or the incident is closed, nothing is called again.
        state.phase != IncidentPhase.ACTIVE -> RetryDecision.NotEligible("the incident is no longer active")
        !automaticCalls -> RetryDecision.NotEligible("automatic calls are off in Settings")
        state.activeCall != null -> RetryDecision.NotEligible("a call is active")
        state.helpStatus == HelpStatus.CONFIRMED -> RetryDecision.NotEligible("help already confirmed")
        state.retryCancelledByUser -> RetryDecision.NotEligible("user cancelled retries")
        !state.signalAvailable -> RetryDecision.NotEligible("no cellular signal")
        limitReached(state) ->
            RetryDecision.NotEligible("max attempts reached (${policy.retry.maxAttemptsTotal})")
        eligibleContacts(state).isEmpty() -> RetryDecision.NotEligible("no eligible contact left")
        else -> RetryDecision.Eligible
    }

    fun canCall(state: IncidentState): Boolean =
        state.activeCall == null &&
            state.helpStatus != HelpStatus.CONFIRMED &&
            state.signalAvailable &&
            state.phase == IncidentPhase.ACTIVE &&
            !limitReached(state)

    /** A call the agent may start on its own (not asked for by the user). */
    fun canCallAutomatically(state: IncidentState): Boolean = automaticCalls && canCall(state)

    /**
     * Why no further call can be placed for this incident, in words said to the user as they are;
     * null when Call help would place one. Used wherever the app would otherwise say "tap Call
     * help", so it never suggests a button that would do nothing.
     */
    fun noCallReason(state: IncidentState): String? = when {
        state.phase != IncidentPhase.ACTIVE -> "The responders are already here, so I won't call anyone else."
        config.directory.contacts.none { config.settings.numberFor(it) != null } ->
            "No phone numbers are set, so I can't call anyone. Add one in Settings."
        limitReached(state) ->
            "I've already made ${policy.retry.maxAttemptsTotal} calls for this incident, the most I'm allowed to make, so I won't call again. If you still need help, call from your phone."
        nextContact(state) == null ->
            "Every number has already been tried without an answer, so I won't call again for this incident. If you still need help, call from your phone."
        else -> null
    }

    // ---------- Contacts ----------

    /**
     * Eligible contacts ordered by type preference then distance. Skips contacts that failed twice; with no call
     * limit, once every contact has failed twice the list starts again from the least-tried contact.
     */
    fun eligibleContacts(state: IncidentState, need: String? = null): List<Contact> {
        val pref = policy.contactPreference
        val lat = state.location.lat
        val lng = state.location.lng
        val numbered = config.directory.contacts.filter { config.settings.numberFor(it) != null }
        val fresh = numbered.filter { state.failuresFor(it.id) < policy.retry.maxFailuresPerContact }
        val pool = if (fresh.isEmpty() && policy.retry.maxAttemptsTotal == null) numbered else fresh
        return pool
            .sortedWith(
                compareBy<Contact>({ state.failuresFor(it.id) / policy.retry.maxFailuresPerContact.coerceAtLeast(1) }, { pref.indexOf(it.type).let { i -> if (i < 0) Int.MAX_VALUE else i } })
                    .thenBy { if (lat != null && lng != null) distanceKm(lat, lng, it.lat, it.lng) else 0.0 }
            )
    }

    fun nextContact(state: IncidentState, preferredId: String? = null): Contact? {
        val eligible = eligibleContacts(state)
        return eligible.firstOrNull { it.id == preferredId } ?: eligible.firstOrNull()
    }

    // ---------- Cards / timers ----------

    fun cardFor(trigger: String): String? = policy.cardFor(trigger)

    // ---------- Allowed actions ----------

    fun allowedActions(state: IncidentState): Set<String> {
        val allowed = linkedSetOf(
            ToolNames.GET_INCIDENT_STATE,
            ToolNames.GET_ALLOWED_ACTIONS,
            ToolNames.RECORD_OBSERVATION,
            ToolNames.BUILD_HANDOVER,
            ToolNames.SPEAK_HANDOVER,
        )
        if (state.phase.isClosed) return allowed

        allowed += ToolNames.UPDATE_TASK
        allowed += ToolNames.SHOW_CARD
        allowed += ToolNames.START_TIMER
        allowed += ToolNames.GET_LOCATION
        allowed += ToolNames.RESOLVE_PLACE
        allowed += ToolNames.FIND_ASSISTANCE_CONTACTS

        if (state.location.status in setOf(LocationStatus.UNKNOWN, LocationStatus.AMBIGUOUS, LocationStatus.USER_REPORTED)) {
            allowed += ToolNames.REQUEST_LOCATION
        }
        if (canCall(state)) allowed += ToolNames.CALL_DEMO_CONTACT
        if (state.activeCall != null) allowed += ToolNames.REQUEST_CALL_OUTCOME
        if (state.retry == null && retryEligibility(state) is RetryDecision.Eligible) allowed += ToolNames.SCHEDULE_RETRY
        if (state.retry != null) allowed += ToolNames.CANCEL_RETRY

        if (state.helperSession == null) allowed += ToolNames.CREATE_HELPER_SESSION
        if (state.helperSession != null) {
            allowed += ToolNames.REQUEST_MORE_HELPERS
            if (state.helpers.any { it.status != edu.aub.helpagent.core.model.HelperStatus.LEFT }) allowed += ToolNames.ASSIGN_TASK
        }
        return allowed
    }

    // ---------- Outcome effects (deterministic, section 5) ----------

    /** Applies the policy consequences of a call outcome; returns the new state + whether a retry should be scheduled. */
    data class OutcomeEffect(val state: IncidentState, val scheduleRetry: Boolean, val cancelRetries: Boolean)

    fun applyOutcome(state: IncidentState, attemptId: String, result: AttemptResult, etaMin: Int?, now: Long): OutcomeEffect {
        // Only a call that is still open can receive a result.
        val attempt = state.contactAttempts.firstOrNull { it.id == attemptId && it.isActive } ?: return OutcomeEffect(state, false, false)
        val updatedAttempts = state.contactAttempts.map {
            if (it.id == attemptId && it.isActive) it.copy(result = result, etaMin = etaMin, endedAt = now) else it
        }
        var s = state.copy(contactAttempts = updatedAttempts)
        return when (result) {
            AttemptResult.ACCEPTED -> {
                s = s.copy(
                    helpStatus = HelpStatus.CONFIRMED,
                    etaMin = etaMin,
                    confirmedContactId = attempt.contactId,
                    retry = null,
                )
                OutcomeEffect(s, scheduleRetry = false, cancelRetries = true)
            }
            AttemptResult.REACHED_NOT_CONFIRMED -> {
                s = s.copy(helpStatus = HelpStatus.REACHED_NOT_CONFIRMED)
                OutcomeEffect(s, scheduleRetry = retryEligibility(s) is RetryDecision.Eligible, cancelRetries = false)
            }
            AttemptResult.NO_ANSWER, AttemptResult.UNSURE -> {
                s = s.copy(helpStatus = if (s.signalAvailable) HelpStatus.ATTEMPTING else HelpStatus.PENDING_NO_SIGNAL)
                OutcomeEffect(s, scheduleRetry = retryEligibility(s) is RetryDecision.Eligible, cancelRetries = false)
            }
            AttemptResult.INITIATED -> OutcomeEffect(s, false, false)
        }
    }

    companion object {
        fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
            return r * 2 * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}
