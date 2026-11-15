package edu.aub.helpagent.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import edu.aub.helpagent.core.ports.DialResult
import edu.aub.helpagent.core.ports.Dialer
import edu.aub.helpagent.core.ports.LocationFix
import edu.aub.helpagent.core.ports.LocationProvider
import edu.aub.helpagent.core.ports.SignalMonitor
import edu.aub.helpagent.core.ports.Speaker
import edu.aub.helpagent.core.tools.NumberSafety
import java.util.Locale

/** Debug toggles from the debug drawer ("simulate no GPS" / "simulate no signal"). */
object DebugToggles {
    @Volatile var simulateNoGps = false
    @Volatile var simulateNoSignal = false
}

class AndroidLocationProvider(private val context: Context) : LocationProvider {
    override suspend fun currentFix(): LocationFix? {
        if (DebugToggles.simulateNoGps) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // Offline: GPS and passive providers only (network provider needs connectivity).
        val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return null
        val ageS = (SystemClock.elapsedRealtimeNanos() - best.elapsedRealtimeNanos) / 1_000_000_000L
        if (ageS > MAX_FIX_AGE_S) return null // a stale fix is not a fix; unknown stays unknown
        return LocationFix(best.latitude, best.longitude, best.accuracy.toDouble(), ageS)
    }

    companion object { const val MAX_FIX_AGE_S = 15 * 60L }
}

/** Dials via ACTION_CALL (needs CALL_PHONE) and re-checks the allow-list as a second barrier. */
class AndroidDialer(
    private val context: Context,
    private val allowed: () -> Collection<String>,
    private val policy: () -> edu.aub.helpagent.core.data.Policy,
    private val speaker: AndroidSpeaker? = null,
) : Dialer {
    override fun dial(number: String): DialResult {
        when (val v = NumberSafety.check(number, allowed(), policy())) {
            is NumberSafety.Verdict.Rejected -> return DialResult.Failed(v.reason)
            NumberSafety.Verdict.Allowed -> Unit
        }
        if (DebugToggles.simulateNoSignal) return DialResult.Failed("no signal (simulated)")
        val hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val intent = Intent(if (hasPermission) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Only the short "Calling X now" is waited for (the tool cut everything else), then the
        // phone keeps quiet until the call is over so nothing is spoken into the call.
        speaker?.awaitIdle(3_000)
        return try {
            context.startActivity(intent)
            speaker?.holdUntilCallEnds()
            DialResult.Initiated
        } catch (e: Exception) {
            Log.w("HelpAgent", "dial failed", e)
            DialResult.Failed(e.message ?: "dial failed")
        }
    }
}

class AndroidSpeaker(context: Context) : Speaker {
    private val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Sentences kept back while a phone call is going on. */
    private val held = ArrayDeque<String>()
    @Volatile private var holding = false
    @Volatile private var ready = false
    private val pending = ArrayDeque<String>()
    var networkRequired: Boolean? = null
        private set
    private val queued = java.util.concurrent.atomic.AtomicInteger(0)
    private val _speaking = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** True while the phone is talking; the UI shows a "Stop talking" button. */
    val speaking: kotlinx.coroutines.flow.StateFlow<Boolean> = _speaking
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = finished()
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = finished()
                override fun onStop(utteranceId: String?, interrupted: Boolean) = finished()
            })
            runCatching { tts.language = Locale.US }
            // Prefer an installed (offline) voice. Voices that require network are rejected.
            val offline = runCatching { tts.voices?.filter { !it.isNetworkConnectionRequired && it.locale.language == "en" } }.getOrNull()
            offline?.firstOrNull()?.let { tts.voice = it }
            networkRequired = runCatching { tts.voice?.isNetworkConnectionRequired }.getOrNull()
            synchronized(pending) { while (pending.isNotEmpty()) speakNow(pending.removeFirst()) }
        }
    }

    override fun speak(text: String) {
        if (holding) { synchronized(held) { held += text }; return }
        if (!ready) { synchronized(pending) { pending += text }; return }
        speakNow(text)
    }

    /** Blocks (off the main thread) until the phone has stopped talking, or [maxMs] passed. */
    fun awaitIdle(maxMs: Long) {
        val end = System.currentTimeMillis() + maxMs
        while (_speaking.value && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    /** Called right after a call is placed: hold all speech until the call has ended. */
    fun holdUntilCallEnds() {
        holding = true
        val startedAt = System.currentTimeMillis()
        var sawCall = false
        handler.postDelayed(object : Runnable {
            override fun run() {
                val inCall = runCatching { @Suppress("DEPRECATION") telephony.callState != TelephonyManager.CALL_STATE_IDLE }.getOrDefault(false)
                if (inCall) sawCall = true
                // Released when the call ended, or when no call ever started (e.g. the dialer was only opened).
                val release = (sawCall && !inCall) || (!sawCall && System.currentTimeMillis() - startedAt > 6_000)
                if (!release) { handler.postDelayed(this, 700); return }
                holding = false
                val texts = synchronized(held) { held.toList().also { held.clear() } }
                texts.forEach { speak(it) }
            }
        }, 700)
    }

    private fun speakNow(text: String) {
        queued.incrementAndGet(); _speaking.value = true
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "ha-" + System.nanoTime())
    }

    /** Silences the current sentence and drops everything queued behind it. */
    override fun stop() {
        synchronized(pending) { pending.clear() }
        synchronized(held) { held.clear() }
        tts.stop()
        queued.set(0); _speaking.value = false
    }

    private fun finished() { if (queued.decrementAndGet() <= 0) { queued.set(0); _speaking.value = tts.isSpeaking } }
    fun shutdown() { tts.shutdown() }
}

class AndroidSignalMonitor(private val context: Context) : SignalMonitor {
    override fun cellularAvailable(): Boolean {
        if (DebugToggles.simulateNoSignal) return false
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        return runCatching { tm.simState == TelephonyManager.SIM_STATE_READY && tm.networkOperator.isNotEmpty() }.getOrDefault(true)
    }
}
