package edu.aub.helpagent.core.events

import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.TaskStatus
import kotlinx.serialization.Serializable

/** Everything that can enter the event queue: user, scheduler, phone, helpers. */
@Serializable
sealed class Event {
    /** Short human-readable description used in prompts and the journal. */
    abstract fun describe(): String

    @Serializable data class Start(
        val goal: String = "Help me get help for this person.",
        /** How the user began. Null: the configured default (explain first, or start calling). */
        val mode: StartMode? = null,
    ) : Event() {
        override fun describe() = "incident started; goal=\"$goal\"" + (mode?.let { "; ${it.name.lowercase()}" } ?: "")
    }

    @Serializable data class UserSpeech(val text: String) : Event() {
        override fun describe() = "user said: \"$text\""
    }

    /** A photo of the scene taken by the user; [path] is a file private to the app. */
    @Serializable data class UserPhoto(val path: String) : Event() {
        override fun describe() = "user sent a photo"
    }

    /** The user picked a first-aid topic from the list. */
    @Serializable data class TopicChosen(val topicId: String) : Event() {
        override fun describe() = "user chose topic $topicId"
    }

    /** The user opened the illustrated steps for a topic. Recorded for the handover; nothing is spoken by the agent. */
    @Serializable data class GuideOpened(val topicId: String) : Event() {
        override fun describe() = "user opened steps for $topicId"
    }

    @Serializable data class Button(val kind: ButtonKind) : Event() {
        override fun describe() = "user pressed ${kind.name}"
    }

    @Serializable data class CallOutcome(val attemptId: String, val result: AttemptResult, val etaMin: Int? = null) : Event() {
        override fun describe() = "call outcome for $attemptId: ${result.name}" + (etaMin?.let { ", eta ${it} min" } ?: "")
    }

    /** The phone saw the call end. [connectedS] comes from the call log: 0 = never answered, null = unknown. */
    @Serializable data class CallEnded(val attemptId: String, val totalS: Int, val connectedS: Int? = null) : Event() {
        override fun describe() = "call $attemptId ended after $totalS s" + when {
            connectedS == null -> ""
            connectedS == 0 -> ", not answered"
            else -> ", answered, connected $connectedS s"
        }
    }

    @Serializable data class TimerFinished(val timerId: String) : Event() {
        override fun describe() = "timer finished: $timerId"
    }

    @Serializable data class RetryDue(val contactId: String? = null) : Event() {
        override fun describe() = "retry due" + (contactId?.let { " for $it" } ?: "")
    }

    @Serializable data class SignalChanged(val available: Boolean) : Event() {
        override fun describe() = if (available) "cellular signal available again" else "cellular signal lost"
    }

    /** A fresh GPS position while the incident runs (sent only when it is better or the person moved). */
    @Serializable data class GpsUpdate(val lat: Double, val lng: Double, val accuracyM: Double) : Event() {
        override fun describe() = "GPS update (±${accuracyM.toInt()} m)"
    }

    @Serializable data class HelperJoined(val helperId: String, val name: String) : Event() {
        override fun describe() = "helper joined: $name ($helperId)"
    }

    @Serializable data class HelperUpdate(val helperId: String, val taskId: String?, val status: TaskStatus) : Event() {
        override fun describe() = "helper $helperId reports task ${taskId ?: "?"} ${status.name}"
    }

    @Serializable data class HelperLeft(val helperId: String) : Event() {
        override fun describe() = "helper left: $helperId"
    }

    /** App process was restarted while an incident was active. */
    @Serializable data object Restored : Event() {
        override fun describe() = "app restarted mid-incident; state restored"
    }

    @Serializable data object CancelRetries : Event() {
        override fun describe() = "user cancelled retries"
    }
}

@Serializable
enum class ButtonKind { REPEAT, DONE, NOT_DONE, SOMETHING_CHANGED, CALL_HELP, PREPARE_HANDOVER, RESPONDER_ARRIVED, HANDED_OVER, CANCEL, END_INCIDENT }

/** The two ways to begin from the home screen (call-first workflow). */
@Serializable
enum class StartMode {
    /** "Call for help now": dial at once; what happened can be told while it rings. */
    CALL_NOW,
    /** "Help me find where I am": say where the phone is first; the call button stays one tap away. */
    FIND_LOCATION,
}
