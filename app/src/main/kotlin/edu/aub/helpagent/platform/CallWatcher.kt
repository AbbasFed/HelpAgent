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
        val totalS = ((System.currentTimeMillis() - offHookAt) / 1000).toInt()
        // The call log row is written shortly after the call ends.
        var connected: Int? = null
        repeat(6) { if (connected == null) { delay(500); connected = connectedSeconds(attempt.startedAt) } }
        Log.i(TAG, "call ${attempt.id} ended: total=${totalS}s connected=${connected}s")
        if (store.current.contactAttempts.any { it.id == attempt.id }) submit(Event.CallEnded(attempt.id, totalS, connected))
    }

    /** Duration of the newest outgoing call placed after [since], or null if the log cannot be read. */
    private fun connectedSeconds(since: Long): Int? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.DURATION),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} >= ?", arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), (since - 5_000).toString()),
                "${CallLog.Calls.DATE} DESC",
            )?.use { c -> if (c.moveToFirst()) c.getInt(0) else null }
        }.getOrNull()
    }

    private companion object { const val TAG = "HelpAgentCall" }
}
