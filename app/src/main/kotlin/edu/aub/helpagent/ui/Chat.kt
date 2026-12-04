package edu.aub.helpagent.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Timer
import androidx.compose.ui.graphics.vector.ImageVector
import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.data.Card
import edu.aub.helpagent.core.model.JournalEntry

/** One row of the conversation. Built from the incident journal, so it survives an app restart. */
sealed class ChatItem {
    abstract val ts: Long
    data class Assistant(val text: String, override val ts: Long) : ChatItem()
    data class User(val text: String, override val ts: Long) : ChatItem()
    /** Something the user did with a button rather than by talking. */
    data class UserAction(val label: String, override val ts: Long) : ChatItem()
    data class Step(val card: Card, override val ts: Long) : ChatItem()
    data class Photo(val path: String, override val ts: Long) : ChatItem()
    /** Offered under a guidance answer: opens the illustrated steps for these topics. */
    data class GuideLink(val topics: List<Pair<String, String>>, override val ts: Long) : ChatItem()
    /** What the phone or the policy did: calls, location, timers. */
    data class Note(val icon: ImageVector, val text: String, override val ts: Long) : ChatItem()
}

object Chat {
    private val buttonLabels = mapOf(
        "REPEAT" to "Say that again", "DONE" to "Yes, done", "NOT_DONE" to "Not yet", "SOMETHING_CHANGED" to "Something changed",
        "CALL_HELP" to "Call help", "PREPARE_HANDOVER" to "Read me the handover", "RESPONDER_ARRIVED" to "The responder is here",
        "HANDED_OVER" to "Handed over", "END_INCIDENT" to "Ended the incident", "CANCEL" to "Stop the automatic calls",
    )
    private val outcomeLabels = mapOf(
        "NO_ANSWER" to "Nobody answered", "ACCEPTED" to "They accepted — help is coming",
        "REACHED_NOT_CONFIRMED" to "Someone answered, but did not confirm", "UNSURE" to "I'm not sure what happened",
    )

    fun build(journal: List<JournalEntry>, config: AppConfig): List<ChatItem> = journal.mapNotNull { e ->
        val t = e.text.replace(" (demo)", "")
        when (e.type) {
            "event" -> when {
                t.startsWith("user said: ") -> ChatItem.User(t.removePrefix("user said: ").trim('"'), e.timestamp)
                t.startsWith("user pressed ") -> ChatItem.UserAction(buttonLabels[t.removePrefix("user pressed ")] ?: t.removePrefix("user pressed "), e.timestamp)
                t.startsWith("user chose topic ") -> ChatItem.UserAction("First aid: " + (config.cards.topic(t.removePrefix("user chose topic "))?.title ?: "topic"), e.timestamp)
                t == "user sent a photo" || t.startsWith("user opened steps") -> null
                t.startsWith("call outcome for ") -> {
                    val result = t.substringAfter(": ").substringBefore(",")
                    val eta = t.substringAfter(", eta ", "").takeIf { it.isNotBlank() }
                    ChatItem.UserAction((outcomeLabels[result] ?: result) + (eta?.let { " ($it)" } ?: ""), e.timestamp)
                }
                else -> null
            }
            "photo" -> ChatItem.Photo(e.text, e.timestamp)
            "guidance" -> ChatItem.GuideLink(t.split(",").mapNotNull { id -> config.cards.topic(id.trim())?.let { it.id to it.title } }, e.timestamp).takeIf { it.topics.isNotEmpty() }
            "guide" -> ChatItem.Note(Icons.Default.CheckCircle, "Steps opened — $t", e.timestamp)
            "say", "ask" -> if (t == "re-asked call outcome" || t.isBlank()) null else ChatItem.Assistant(t, e.timestamp)
            "card" -> config.cards.cards.firstOrNull { it.title == t.substringAfter("'").substringBeforeLast("'") }?.let { ChatItem.Step(it, e.timestamp) }
            "call" -> ChatItem.Note(Icons.Default.Call, pretty(t), e.timestamp)
            "location" -> ChatItem.Note(Icons.Default.LocationOn, "Location — $t", e.timestamp)
            "outcome" -> ChatItem.Note(Icons.Default.CheckCircle, pretty(t), e.timestamp)
            "retry" -> ChatItem.Note(Icons.Default.HourglassTop, pretty(t), e.timestamp)
            "signal" -> ChatItem.Note(Icons.Default.SignalCellularAlt, pretty(t), e.timestamp)
            "timer" -> ChatItem.Note(Icons.Default.Timer, pretty(t), e.timestamp)
            "phase" -> ChatItem.Note(Icons.Default.Flag, pretty(t), e.timestamp)
            // The photo description is already shown as the assistant's reply right below it.
            "observation" -> if (t.startsWith("photo, ") || t.startsWith("what happened:")) null else ChatItem.Note(Icons.Default.EditNote, "Recorded — $t", e.timestamp)
            "helpers" -> ChatItem.Note(Icons.Default.Groups, pretty(t), e.timestamp)
            "task" -> ChatItem.Note(Icons.Default.CheckCircle, "Task — " + t.replace("IN_PROGRESS", "accepted").replace("DONE", "done").replace("BLOCKED", "could not do it").replace("PENDING", "waiting").replace("->", "is now"), e.timestamp)
            else -> null
        }
    }

    private fun pretty(t: String): String {
        var s = t.replace(" (demo)", "")
        outcomeLabels.forEach { (k, v) -> s = s.replace(k, v.lowercase()) }
        return s.replaceFirstChar { it.uppercase() }
    }
}
