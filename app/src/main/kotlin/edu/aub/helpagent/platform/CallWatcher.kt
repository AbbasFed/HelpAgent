package edu.aub.helpagent.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.ContactAttempt
import edu.aub.helpagent.core.store.IncidentStore
import edu.aub.helpagent.core.tools.OutgoingCallLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Watches the calls the app places. When a call ends it reports how long it lasted and, from the
 * phone's own call log, whether it was ever connected (duration 0 = nobody answered). Whether help
 * was *promised* is still only known to the user.
 */
class CallWatcher(private val context: Context, private val store: IncidentStore, private val scope: CoroutineScope, private val submit: (Event) -> Unit) {
    private val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    @Volatile private var watching: String? = null

    fun start() {
        scope.launch {
            store.state.collect { s -> s.activeCall?.let { a -> if (a.id != watching) { watching = a.id; scope.launch { watch(a) } } } }
        }
    }

    private fun inCall() = runCatching { @Suppress("DEPRECATION") telephony.callState != TelephonyManager.CALL_STATE_IDLE }.getOrDefault(false)

    private suspend fun watch(attempt: ContactAttempt) {
        // Wait for the dialer to actually place the call; give up if it never does.
        var waited = 0
        while (!inCall() && waited < 10_000) { delay(250); waited += 250 }
        if (!inCall()) { Log.i(TAG, "no call seen for ${attempt.id}"); return }
        val offHookAt = System.currentTimeMillis()
        while (inCall()) delay(300)
        val endedAt = System.currentTimeMillis()
        val totalS = ((endedAt - offHookAt) / 1000).toInt()
        // The call log row is written shortly after the call ends.
        var connected: Int? = null
        if (attempt.dialedNumber != null &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        ) {
            repeat(6) {
                if (connected == null) {
                    delay(500)
                    connected = connectedSeconds(attempt, endedAt)
                }
            }
        }
        Log.i(TAG, "call ${attempt.id} ended: total=${totalS}s connected=${connected}s")
        if (store.current.contactAttempts.any { it.id == attempt.id }) submit(Event.CallEnded(attempt.id, totalS, connected))
    }

    /** Return unknown when the Android log cannot identify exactly one matching call. */
    private fun connectedSeconds(attempt: ContactAttempt, endedAt: Long): Int? {
        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} BETWEEN ? AND ?",
                arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), attempt.startedAt.toString(), endedAt.toString()),
                "${CallLog.Calls.DATE} DESC",
            )?.use { cursor ->
                val entries = generateSequence {
                    if (cursor.moveToNext()) {
                        OutgoingCallLog.Entry(cursor.getString(0), cursor.getLong(1), if (cursor.isNull(2)) null else cursor.getInt(2))
                    } else null
                }
                OutgoingCallLog.connectedSeconds(attempt, endedAt, entries)
            }
        }.getOrNull()
    }

    private companion object { const val TAG = "HelpAgentCall" }
}
