package edu.aub.helpagent.helpers

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import edu.aub.helpagent.core.data.Policy
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.helpers.SmsHelperProtocol
import edu.aub.helpagent.core.helpers.SmsHelperProtocol.Incoming
import java.util.concurrent.ConcurrentHashMap

/**
 * Helpers by text message (see [SmsHelperProtocol]). Listens for incoming texts only while a
 * helper session is open, acts only on JOIN and on replies from numbers that joined, and never
 * touches any other message on the phone.
 */
class SmsHelperChannel(private val context: Context, private val policy: () -> Policy, private val submit: (Event) -> Unit) {
    /** number -> (taskId, title) of the task that helper currently holds. */
    private val assignments = ConcurrentHashMap<String, Pair<String?, String?>>()
    private val joined = ConcurrentHashMap.newKeySet<String>()
    private var receiver: BroadcastReceiver? = null
    @Volatile var sent = 0
        private set

    fun canSend() = granted(Manifest.permission.SEND_SMS)
    fun canReceive() = granted(Manifest.permission.RECEIVE_SMS)
    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (receiver != null || !canReceive()) return
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                // One text can arrive in several parts; join them per sender.
                Telephony.Sms.Intents.getMessagesFromIntent(intent).groupBy { it.originatingAddress ?: "" }
                    .forEach { (from, parts) -> if (from.isNotBlank()) onIncoming(from, parts.joinToString("") { it.messageBody ?: "" }) }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION), ContextCompat.RECEIVER_EXPORTED)
        Log.i(TAG, "listening for helper texts")
    }

    fun stop() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null; joined.clear(); assignments.clear()
    }

    /** Handles one incoming text. Public so the debug hook can replay a message without the radio. */
    fun onIncoming(from: String, body: String) {
        val number = SmsHelperProtocol.normalize(from)
        val id = SmsHelperProtocol.helperId(number)
        val msg = SmsHelperProtocol.parse(body)
        // Anything that is not a JOIN, from someone who has not joined, is not ours: ignore it silently.
        if (msg !is Incoming.Join && number !in joined) return
        Log.i(TAG, "from helper ${number.takeLast(4)}: ${msg::class.simpleName}")
        when (msg) {
            is Incoming.Join -> {
                val first = joined.add(number)
                if (first) send(number, SmsHelperProtocol.welcome())
                submit(Event.HelperJoined(id, msg.name ?: "Helper ${number.takeLast(4)}"))
            }
            is Incoming.Reply -> {
                val task = assignments[number]?.first
                if (task == null) { send(number, "Help Agent: no task for you yet. I will text you one."); return }
                submit(Event.HelperUpdate(id, task, msg.status))
                SmsHelperProtocol.ack(msg.status)?.let { send(number, it) }
            }
            Incoming.Leave -> { joined.remove(number); assignments.remove(number); submit(Event.HelperLeft(id)) }
            Incoming.Unknown -> send(number, SmsHelperProtocol.unknown())
        }
    }

    fun pushAssignment(helperId: String, taskId: String?, title: String?) {
        val number = SmsHelperProtocol.numberOf(helperId)
        assignments[number] = taskId to title
        if (taskId != null && title != null) send(number, SmsHelperProtocol.task(title))
    }

    private fun send(number: String, text: String) {
        // Only people who texted JOIN are ever texted, and never a short code or emergency number.
        if (number !in joined || !SmsHelperProtocol.sendable(number, policy()) || !canSend()) {
            Log.w(TAG, "not sending to ${number.takeLast(4)} (joined=${number in joined}, permission=${canSend()})"); return
        }
        runCatching {
            val sms = if (android.os.Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
            sent++
            Log.i(TAG, "text sent to helper ${number.takeLast(4)}: ${text.take(40)}")
        }.onFailure { Log.w(TAG, "sending failed: ${it.message}") }
    }

    private companion object { const val TAG = "HelpAgentSms" }
}
