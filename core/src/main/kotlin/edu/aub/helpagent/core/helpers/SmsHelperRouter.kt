package edu.aub.helpagent.core.helpers

import edu.aub.helpagent.core.data.Policy
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.helpers.SmsHelperProtocol.Incoming
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.Task
import edu.aub.helpagent.core.model.TaskStatus

/**
 * Decides what to do with one incoming text message from a (possible) helper.
 *
 * Who has joined and which task each helper holds are read from the incident record, not kept in
 * memory, so a helper's reply is understood the same way after the app was closed and reopened.
 *
 * Rules:
 *  - a text that is not JOIN, from a number that has not joined, is ignored and never answered;
 *  - short codes and emergency numbers are never treated as helpers and never texted;
 *  - a reply only ever updates the open task assigned to that helper;
 *  - after the incident is handed over, nothing is acted on.
 */
class SmsHelperRouter(private val state: () -> IncidentState, private val policy: () -> Policy) {

    sealed class Action {
        /** An event for the incident coordinator. */
        data class Submit(val event: Event) : Action()
        /** A text to send. Only ever to a number that texted JOIN. */
        data class Send(val number: String, val text: String) : Action()
    }

    fun isJoined(number: String): Boolean {
        val id = SmsHelperProtocol.helperId(number)
        return state().helpers.any { it.id == id && it.status != HelperStatus.LEFT }
    }

    /** The task this helper is currently responsible for (not yet done), if any. */
    fun openTask(helperId: String): Task? =
        state().tasks.lastOrNull { it.assignee == helperId && it.status != TaskStatus.DONE }

    fun onIncoming(from: String, body: String): List<Action> {
        val number = SmsHelperProtocol.normalize(from)
        if (!SmsHelperProtocol.sendable(number, policy())) return emptyList()
        if (!listening(state())) return emptyList()
        val id = SmsHelperProtocol.helperId(number)
        val msg = SmsHelperProtocol.parse(body)
        val joined = isJoined(number)
        if (msg !is Incoming.Join && !joined) return emptyList()
        return when (msg) {
            is Incoming.Join -> listOfNotNull(
                if (!joined) Action.Send(number, SmsHelperProtocol.welcome()) else null,
                Action.Submit(Event.HelperJoined(id, msg.name ?: "Helper ${number.takeLast(4)}")),
            )
            is Incoming.Reply -> {
                val task = openTask(id) ?: return listOf(Action.Send(number, NO_TASK))
                listOfNotNull(
                    Action.Submit(Event.HelperUpdate(id, task.id, msg.status)),
                    SmsHelperProtocol.ack(msg.status)?.let { Action.Send(number, it) },
                )
            }
            Incoming.Leave -> listOf(Action.Submit(Event.HelperLeft(id)))
            Incoming.Unknown -> listOf(Action.Send(number, SmsHelperProtocol.unknown()))
        }
    }

    /** The text that carries a new assignment; null for helpers who did not join by text. */
    fun assignment(helperId: String, taskId: String?, title: String?): Action.Send? {
        if (!SmsHelperProtocol.isSmsHelper(helperId) || taskId == null || title == null) return null
        val number = SmsHelperProtocol.numberOf(helperId)
        if (!SmsHelperProtocol.sendable(number, policy())) return null
        return Action.Send(number, SmsHelperProtocol.task(title))
    }

    companion object {
        /**
         * Texts are only looked at while the saved incident has a helper session open and is not
         * handed over. Every other message on the phone is left alone, whether the app is running or not.
         */
        fun listening(s: IncidentState): Boolean = s.helperSession != null && s.phase != IncidentPhase.HANDED_OVER

        const val NO_TASK = "Help Agent: you have no open task right now. I will text you if there is one."
    }
}
