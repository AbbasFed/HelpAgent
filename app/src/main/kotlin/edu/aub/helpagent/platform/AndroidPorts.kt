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
        // The phone's own location service: GPS, plus (Android 12+) the "fused" position that also uses
        // Wi-Fi and cell towers (much better indoors, where GPS sees no satellites). The app itself makes no
        // network call; with no signal and no Wi-Fi at all this falls back to GPS alone.
        val fixes = providers(lm)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .map { l -> LocationFix(l.latitude, l.longitude, l.accuracy.toDouble(), (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000L) }
            .filter { it.fixAgeS <= MAX_FIX_AGE_S } // a stale fix is not a fix; unknown stays unknown
        // The most precise among the recent ones; a precise but older fix loses to a recent one only if it is much older.
        val last = fixes.filter { it.fixAgeS <= 120 }.minByOrNull { it.accuracyM } ?: fixes.minByOrNull { it.fixAgeS }
        // A recent, precise fix is used as is; otherwise ask the GPS for a fresh one (it used to take only
        // the last remembered position, often minutes old and ~100 m off). Short wait: the call must not wait.
        if (last != null && last.fixAgeS <= 60 && last.accuracyM <= 30) return last
        val freshProvider = if (android.os.Build.VERSION.SDK_INT >= 31 && runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
        val fresh = if (android.os.Build.VERSION.SDK_INT >= 30 && runCatching { lm.isProviderEnabled(freshProvider) }.getOrDefault(false)) {
            kotlinx.coroutines.withTimeoutOrNull(FRESH_FIX_WAIT_MS) {
                kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
                    val cancel = android.os.CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    runCatching {
                        @Suppress("MissingPermission")
                        lm.getCurrentLocation(freshProvider, cancel, context.mainExecutor) { loc -> if (cont.isActive) cont.resumeWith(Result.success(loc)) }
                    }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(null)) }
                }
            }
        } else null
        return fresh?.let { LocationFix(it.latitude, it.longitude, it.accuracy.toDouble(), 0) }?.takeIf { last == null || it.accuracyM <= last.accuracyM } ?: last
    }

    companion object {
        /** GPS first; the fused (GPS + Wi-Fi + cell) and network positions where the phone has them; passive last. */
        fun providers(lm: LocationManager): List<String> = buildList {
            add(LocationManager.GPS_PROVIDER)
            if (android.os.Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }.filter { p -> runCatching { lm.isProviderEnabled(p) || p == LocationManager.PASSIVE_PROVIDER }.getOrDefault(false) }
        const val MAX_FIX_AGE_S = 15 * 60L
        const val FRESH_FIX_WAIT_MS = 6_000L
    }
}

/**
 * While the app is on screen during an incident, follows the GPS and passes on a position only when
 * it is clearly better (more precise, or the person moved), so the record and the map stay accurate.
 */
class GpsWatcher(
    private val context: Context,
    private val incidentId: () -> String,
    /** Every position, incident or not: keeps the "where am I" card ready before anyone presses start. */
    private val onFix: (lat: Double, lng: Double, accuracyM: Double) -> Unit = { _, _, _ -> },
    private val submit: (edu.aub.helpagent.core.events.Event) -> Unit,
) {
    private var listener: android.location.LocationListener? = null
    private var sent: android.location.Location? = null
    private var sentFor: String? = null

    fun start() {
        if (listener != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val l = android.location.LocationListener { loc ->
            onFix(loc.latitude, loc.longitude, loc.accuracy.toDouble())
            if (sentFor != incidentId()) { sent = null; sentFor = incidentId() } // a new incident starts from scratch
            val prev = sent
            val better = prev == null || loc.accuracy < prev.accuracy * 0.8f - 2f || loc.distanceTo(prev) > maxOf(30f, loc.accuracy)
            if (better) { sent = loc; submit(edu.aub.helpagent.core.events.Event.GpsUpdate(loc.latitude, loc.longitude, loc.accuracy.toDouble())) }
        }
        // Show the last known position at once while a fresh fix warms up.
        AndroidLocationProvider.providers(lm).mapNotNull { p -> runCatching { @Suppress("MissingPermission") lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 10 * 60 * 1_000_000_000L }
            .minByOrNull { it.accuracy }?.let { onFix(it.latitude, it.longitude, it.accuracy.toDouble()) }
        // GPS outdoors; the fused position indoors. The watcher keeps whichever is better.
        // Registered even while Location is switched off: positions start arriving as soon as it is turned on.
        val wanted = listOfNotNull(LocationManager.GPS_PROVIDER, if (android.os.Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null)
        for (p in wanted.filter { p -> runCatching { lm.allProviders.contains(p) }.getOrDefault(false) }) runCatching {
            @Suppress("MissingPermission")
            lm.requestLocationUpdates(p, 3_000L, 5f, l, android.os.Looper.getMainLooper())
            listener = l
        }
    }

    fun stop() {
        listener?.let { l -> runCatching { (context.getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(l) } }
        listener = null
    }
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
        // Wait for what is being said (the first-aid steps for the first description) to finish, then the
        // phone keeps quiet until the call is over so nothing is spoken into the call. The longest step
        // takes about 14 s; 3 s cut it on the phone.
        speaker?.awaitIdle(15_000)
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

/**
 * Offline text-to-speech. Uses Google's speech engine when it is installed (its offline voices
 * sound far more natural than most vendor engines), picks the best-quality offline English
 * voice, and lets the user choose another one in Settings.
 */
class AndroidSpeaker(private val context: Context, private val preferredVoice: () -> String = { "" }) : Speaker {
    data class VoiceInfo(val name: String, val label: String)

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
    /** True while the phone is talking; the UI shows a speaking indicator and a stop button. */
    val speaking: kotlinx.coroutines.flow.StateFlow<Boolean> = _speaking
    override fun isSpeaking(): Boolean = _speaking.value
    private val _voices = kotlinx.coroutines.flow.MutableStateFlow<List<VoiceInfo>>(emptyList())
    /** Offline English voices available on this phone, best first. */
    val voices: kotlinx.coroutines.flow.StateFlow<List<VoiceInfo>> = _voices
    var engineName: String = "system default"
        private set

    private val hasGoogleEngine = runCatching { context.packageManager.getPackageInfo(GOOGLE_TTS, 0) }.isSuccess
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext, { status -> if (status == TextToSpeech.SUCCESS) onReady() }, if (hasGoogleEngine) GOOGLE_TTS else null)

    private fun onReady() {
        engineName = if (hasGoogleEngine) "Google speech" else "system default"
        tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finished()
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = finished()
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished()
        })
        runCatching { tts.language = Locale.US }
        tts.setSpeechRate(0.97f)
        // Offline voices only: a voice that needs the network would be silent in airplane mode.
        val offline = runCatching { tts.voices?.filter { !it.isNetworkConnectionRequired && it.locale.language == "en" && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) } }
            .getOrNull().orEmpty()
            .sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }.thenBy { if (it.locale.country == "US") 0 else if (it.locale.country == "GB") 1 else 2 }.thenBy { it.name })
        _voices.value = offline.map { VoiceInfo(it.name, label(it)) }
        Log.i("HelpAgent", "TTS engine=$engineName voices=" + offline.joinToString { "${it.name}(q${it.quality})" })
        applyVoice()
        ready = true
        synchronized(pending) { while (pending.isNotEmpty()) speakNow(pending.removeFirst()) }
    }

    private fun label(v: android.speech.tts.Voice): String {
        val accent = when (v.locale.country) { "US" -> "American"; "GB" -> "British"; "AU" -> "Australian"; "IN" -> "Indian"; "NG" -> "Nigerian"; else -> v.locale.displayCountry }
        return "$accent · " + v.name.substringAfter("-x-", v.name).substringBefore("-local").uppercase()
    }

    /** Applies the voice chosen in Settings, or the best available one. */
    fun applyVoice() {
        val all = runCatching { tts.voices }.getOrNull().orEmpty()
        val wanted = preferredVoice()
        val chosen = all.firstOrNull { it.name == wanted } ?: _voices.value.firstOrNull()?.let { best -> all.firstOrNull { it.name == best.name } }
        chosen?.let { runCatching { tts.voice = it } }
        networkRequired = runCatching { tts.voice?.isNetworkConnectionRequired }.getOrNull()
    }

    val currentVoice: String get() = runCatching { tts.voice?.name }.getOrNull() ?: ""

    fun preview(voiceName: String) {
        stop()
        runCatching { tts.voices?.firstOrNull { it.name == voiceName }?.let { tts.voice = it } }
        speakNow("Help is on the way. They said about ten minutes.")
    }

    override fun speak(raw: String) {
        // "(demo)" marks the test directory on screen; it is not something to read out.
        val text = raw.replace(" (demo)", "")
        if (text.isBlank()) return
        if (holding) { synchronized(held) { held += text }; return }
        if (!ready) { synchronized(pending) { pending += text }; return }
        speakNow(text)
    }

    /** Blocks (off the main thread) until the phone has stopped talking, or [maxMs] passed. */
    fun awaitIdle(maxMs: Long) {
        val end = System.currentTimeMillis() + maxMs
        while (_speaking.value && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    private fun inCall() = runCatching { @Suppress("DEPRECATION") telephony.callState != TelephonyManager.CALL_STATE_IDLE }.getOrDefault(false)

    /**
     * Called right after a call is placed: hold all speech until the call has ended. The release
     * waits a few seconds after the call, because the call watcher normally reports first with a
     * more precise message ("nobody answered, it rang 25 seconds") and replaces what was held.
     */
    fun holdUntilCallEnds() {
        holding = true
        val startedAt = System.currentTimeMillis()
        var sawCall = false
        var endedAt = 0L
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!holding) return
                val inCall = inCall()
                val now = System.currentTimeMillis()
                if (inCall) { sawCall = true; endedAt = 0L } else if (sawCall && endedAt == 0L) endedAt = now
                val release = (endedAt != 0L && now - endedAt > RELEASE_AFTER_CALL_MS) || (!sawCall && now - startedAt > 8_000)
                if (!release) { handler.postDelayed(this, 500); return }
                holding = false
                val texts = synchronized(held) { held.toList().also { held.clear() } }
                texts.forEach { speak(it) }
            }
        }, 500)
    }

    private fun speakNow(text: String) {
        queued.incrementAndGet(); _speaking.value = true
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "ha-" + System.nanoTime())
    }

    /** Silences the current sentence and drops everything queued behind it. */
    override fun stop() {
        synchronized(pending) { pending.clear() }
        synchronized(held) { held.clear() }
        if (holding && !inCall()) holding = false
        tts.stop()
        queued.set(0); _speaking.value = false
    }

    private fun finished() { if (queued.decrementAndGet() <= 0) { queued.set(0); _speaking.value = tts.isSpeaking } }
    fun shutdown() { tts.shutdown() }

    companion object {
        const val GOOGLE_TTS = "com.google.android.tts"
        const val RELEASE_AFTER_CALL_MS = 4_000L
    }
}

class AndroidSignalMonitor(private val context: Context) : SignalMonitor {
    override fun cellularAvailable(): Boolean {
        if (DebugToggles.simulateNoSignal) return false
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        return runCatching { tm.simState == TelephonyManager.SIM_STATE_READY && tm.networkOperator.isNotEmpty() }.getOrDefault(true)
    }
}
