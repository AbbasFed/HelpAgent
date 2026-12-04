package edu.aub.helpagent.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TaskStatus { SUGGESTED, PENDING, IN_PROGRESS, DONE, BLOCKED, UNKNOWN }

/** A thing somebody should do. Only user/helper confirmation moves it to DONE (see invariants). */
@Serializable
data class Task(
    val id: String,
    val title: String,
    val assignee: String? = "user",
    val status: TaskStatus = TaskStatus.SUGGESTED,
    val updatedAt: Long,
    val source: String,
    val cardId: String? = null,
)

@Serializable
enum class ObservationSource { USER, GPS, HELPER, SYSTEM }

@Serializable
data class Observation(
    val id: String,
    val text: String,
    val field: String? = null,
    val value: String? = null,
    val source: ObservationSource,
    val confirmed: Boolean,
    val timestamp: Long,
)

@Serializable
enum class LocationStatus { UNKNOWN, GPS_FIX, USER_REPORTED, RESOLVED, AMBIGUOUS }

@Serializable
data class Location(
    val status: LocationStatus = LocationStatus.UNKNOWN,
    val lat: Double? = null,
    val lng: Double? = null,
    val accuracyM: Double? = null,
    val fixAgeS: Long? = null,
    val placeId: String? = null,
    val label: String? = null,
    /** Candidate place ids when status == AMBIGUOUS. */
    val candidates: List<String> = emptyList(),
    /** What the user said about where they are ("next to the pharmacy on Bliss Street"); reported, kept with any GPS fix. */
    val userNote: String? = null,
    /** Street, area, landmarks and Plus Code for the latest GPS fix, ready to read to the dispatcher. */
    val card: edu.aub.helpagent.core.location.LocationCard? = null,
)

@Serializable
enum class AttemptResult { INITIATED, NO_ANSWER, REACHED_NOT_CONFIRMED, ACCEPTED, UNSURE }

@Serializable
data class ContactAttempt(
    val id: String,
    val contactId: String,
    val startedAt: Long,
    val result: AttemptResult = AttemptResult.INITIATED,
    val etaMin: Int? = null,
    val endedAt: Long? = null,
    /** Seconds from dialling to hang-up, measured by the phone (null = not measured). */
    val totalS: Int? = null,
    /** Seconds the call was actually connected, from the phone's call log (0 = never answered, null = unknown). */
    val connectedS: Int? = null,
    /** Destination captured when dialing. Older incidents can still load without it. */
    val dialedNumber: String? = null,
) {
    /** Verified by the phone, not by the user. */
    val answered: Boolean? get() = connectedS?.let { it > 0 }
    val isActive: Boolean get() = result == AttemptResult.INITIATED
}

@Serializable
enum class HelpStatus { NOT_STARTED, ATTEMPTING, PENDING_NO_SIGNAL, REACHED_NOT_CONFIRMED, CONFIRMED }

@Serializable
enum class HelperStatus { JOINED, ACTIVE, LEFT }

@Serializable
data class Helper(
    val id: String,
    val name: String,
    val joinedAt: Long,
    val lastHeartbeat: Long,
    val status: HelperStatus = HelperStatus.JOINED,
)

@Serializable
enum class IncidentPhase {
    ACTIVE, RESPONDER_ARRIVED, HANDED_OVER, ENDED;

    val isClosed: Boolean get() = this == HANDED_OVER || this == ENDED
}

@Serializable
data class RetryPlan(val dueAt: Long, val contactId: String? = null)

@Serializable
data class TimerState(
    val timerId: String,
    val label: String,
    val startedAt: Long,
    val durationS: Int,
    val endsAt: Long,
    val finished: Boolean = false,
)

/** What the app is currently waiting for from the user. */
@Serializable
enum class QuestionKind { NONE, LOCATION, PLACE_CLARIFY, CALL_OUTCOME, FREE_TEXT, HANDOVER_CORRECTION, DESCRIBE, TOPIC_CONFIRM, RESPONDER_CONFIRM, CHECK, DISPATCH_INSTRUCTIONS }

@Serializable
data class GuideRequest(val topicId: String, val at: Long)

@Serializable
data class PendingQuestion(val kind: QuestionKind, val text: String, val options: List<String> = emptyList())

/** One line of the incident journal (what happened, in order). Drives the handover and debug drawer. */
@Serializable
data class JournalEntry(val timestamp: Long, val type: String, val text: String)

@Serializable
data class HelperSessionInfo(
    val ssid: String,
    val passphrase: String,
    val url: String,
    val startedAt: Long,
    val wanted: Int,
)

@Serializable
data class IncidentState(
    val incidentId: String,
    val startedAt: Long,
    val goal: String = "Help me get help for this person.",
    val phase: IncidentPhase = IncidentPhase.ACTIVE,
    val helpStatus: HelpStatus = HelpStatus.NOT_STARTED,
    val location: Location = Location(),
    val tasks: List<Task> = emptyList(),
    val observations: List<Observation> = emptyList(),
    val contactAttempts: List<ContactAttempt> = emptyList(),
    val helpers: List<Helper> = emptyList(),
    val activeCardId: String? = null,
    val timers: List<TimerState> = emptyList(),
    val retry: RetryPlan? = null,
    val retryCancelledByUser: Boolean = false,
    val signalAvailable: Boolean = true,
    val pendingQuestion: PendingQuestion? = null,
    val lastSpoken: String? = null,
    val etaMin: Int? = null,
    val confirmedContactId: String? = null,
    val helperSession: HelperSessionInfo? = null,
    /** Jobs for which the user was already told that a bystander could do them (said once each). */
    val helperOffers: List<String> = emptyList(),
    /** The user was asked once for a shop, building or street nearby because GPS was imprecise. */
    val placeDetailAsked: Boolean = false,
    val journal: List<JournalEntry> = emptyList(),
    /** Set by the UI "Something changed" button until the user explains the change. */
    val awaitingChangeDescription: Boolean = false,
    /** The user has said what happened (or pressed Call help); only then does the app start calling. */
    val described: Boolean = false,
    /** A guidance topic the model suggested and the user has not confirmed yet. */
    val suggestedTopicId: String? = null,
    /** The guided-check question being asked (a node id in cards.json `checks`), while [pendingQuestion] is CHECK. */
    val checkNodeId: String? = null,
    /** How many times the current check question was asked again after an unclear reply. */
    val checkReasks: Int = 0,
    /** The guided checks reached an answer once in this incident; later unmatched sentences are not checked again. */
    val checksDone: Boolean = false,
    /** Call first: first-aid steps held back while the first call was placed, said when it ends. */
    val deferredSpeech: String? = null,
    /** What the person on an answered call told the user to do, as the user reported it (for the handover). */
    val dispatcherInstructions: List<String> = emptyList(),
    /** An illustrated guide to show now (e.g. CPR after "they told me to do CPR"); the screen opens it once the voice stops. */
    val guideRequest: GuideRequest? = null,
) {
    val hasStarted: Boolean
        get() = described || phase != IncidentPhase.ACTIVE || contactAttempts.isNotEmpty() ||
            journal.any { it.type == "event" && it.text.startsWith("incident started;") }

    val activeCall: ContactAttempt? get() = contactAttempts.firstOrNull { it.isActive }
    val activeTask: Task? get() = tasks.lastOrNull { it.cardId == activeCardId && it.status != TaskStatus.DONE }
        ?: tasks.lastOrNull { it.status in setOf(TaskStatus.SUGGESTED, TaskStatus.PENDING, TaskStatus.IN_PROGRESS) }

    fun failuresFor(contactId: String): Int =
        contactAttempts.count { it.contactId == contactId && it.result in setOf(AttemptResult.NO_ANSWER, AttemptResult.UNSURE) }

    fun withJournal(ts: Long, type: String, text: String): IncidentState =
        copy(journal = (journal + JournalEntry(ts, type, text)).takeLast(MAX_JOURNAL))

    companion object {
        const val MAX_JOURNAL = 300
    }
}
