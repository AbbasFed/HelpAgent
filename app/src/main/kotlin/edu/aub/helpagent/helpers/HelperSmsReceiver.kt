package edu.aub.helpagent.helpers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import edu.aub.helpagent.AppGraph
import edu.aub.helpagent.core.helpers.SmsHelperRouter
import edu.aub.helpagent.platform.SqlitePersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Every incoming text on the phone, delivered by the system even when the app is closed. A helper's
 * "2 = done" must not be lost because Android stopped the app in the background.
 *
 * Nothing is done unless the saved incident has a helper session open; then the text goes to the
 * same router as always, and the receiver waits until the resulting event is processed and saved.
 */
class HelperSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val texts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Cheap check first: an app that is not running is not started (or its model loaded) for ordinary texts.
                val graph = AppGraph.peek()
                val state = graph?.store?.current ?: SqlitePersistence(context.applicationContext).load()
                if (state == null || !SmsHelperRouter.listening(state)) return@launch
                val g = graph ?: AppGraph.get(context)
                // One text can arrive in several parts; join them per sender.
                texts.groupBy { it.originatingAddress ?: "" }
                    .forEach { (from, parts) -> if (from.isNotBlank()) g.helperHub.sms.onIncoming(from, parts.joinToString("") { it.messageBody ?: "" }) }
                g.coordinator.awaitIdle(8_000)
            } catch (e: Exception) {
                Log.w("HelpAgentSms", "incoming text not handled: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
