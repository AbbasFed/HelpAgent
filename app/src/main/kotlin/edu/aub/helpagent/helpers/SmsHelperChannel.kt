package edu.aub.helpagent.helpers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import edu.aub.helpagent.core.data.Policy
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.helpers.SmsHelperProtocol
import edu.aub.helpagent.core.helpers.SmsHelperRouter
import edu.aub.helpagent.core.model.IncidentState

/**
 * Helpers by text message (see [SmsHelperProtocol]). Acts on incoming texts only while a helper
 * session is open and never touches any other message on the phone.
 *
 * What to do with each text is decided by [SmsHelperRouter] in core, from the incident record, so
 * a helper's reply is understood the same way after the app was restarted.
 */
class SmsHelperChannel(
    private val context: Context,
    private val policy: () -> Policy,
    state: () -> IncidentState,
    private val submit: (Event) -> Unit,
) {
    private val router = SmsHelperRouter(state, policy)
    @Volatile var sent = 0
        private set

    fun canSend() = granted(Manifest.permission.SEND_SMS)
    fun canReceive() = granted(Manifest.permission.RECEIVE_SMS)
    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    // Incoming texts reach the app through HelperSmsReceiver (declared in the manifest), so a reply
    // is not lost when Android closed the app in the background. Whether one is acted on is decided
    // from the saved incident (SmsHelperRouter.listening): opening or closing the helper session is
    // a change to that record, not to a listener.
    fun start() { Log.i(TAG, "listening for helper texts") }
    fun stop() {}

    /** Handles one incoming text. Public so the debug hook can replay a message without the radio. */
    fun onIncoming(from: String, body: String) {
        val actions = router.onIncoming(from, body)
        if (actions.isNotEmpty()) Log.i(TAG, "from helper ${SmsHelperProtocol.normalize(from).takeLast(4)}: ${actions.size} action(s)")
        actions.forEach(::perform)
    }

    fun pushAssignment(helperId: String, taskId: String?, title: String?) {
        router.assignment(helperId, taskId, title)?.let(::perform)
    }

    private fun perform(a: SmsHelperRouter.Action) = when (a) {
        is SmsHelperRouter.Action.Submit -> submit(a.event)
        is SmsHelperRouter.Action.Send -> send(a.number, a.text)
    }

    private fun send(number: String, text: String) {
        // The router only produces texts for people who texted JOIN; this is the last check before the radio.
        if (!SmsHelperProtocol.sendable(number, policy()) || !canSend()) {
            Log.w(TAG, "not sending to ${number.takeLast(4)} (permission=${canSend()})"); return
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
