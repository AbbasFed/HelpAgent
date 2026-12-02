package edu.aub.helpagent.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import edu.aub.helpagent.AppGraph
import edu.aub.helpagent.core.agent.WakePhrase
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * Listens for "Help me, agent" while the app is closed or the screen is locked, using the phone's
 * own offline speech recogniser (the one the microphone button uses): nothing is downloaded, nothing
 * goes to the internet, and nothing heard is saved. Only the phrase is looked for.
 *
 * On the phrase: an incident starts (or the running one is resumed), the app comes to the front,
 * and the next sentence is taken as the description of what happened, so the user never has to
 * touch the phone. Nobody is called before that description, so a false start is harmless.
 *
 * Off by default; switched on in the app's Settings. While the app itself is on screen it stops
 * listening, so it never competes with the microphone button.
 */
class WakeWordService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var listening = false
    /** After the phrase: the next sentence is the description, until this time. */
    private var captureUntil = 0L
    private var quietUntil = 0L
    private val capturing get() = now() < captureUntil
    private var segmented = Build.VERSION.SDK_INT >= 33
    private var segmentFailures = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        channels()
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(LISTEN_ID, listeningNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(LISTEN_ID, listeningNotification())
        } catch (e: Exception) {
            // Android only lets a microphone service start while the app is open.
            Log.w(TAG, "cannot listen now: ${e.message}"); stopSelf(); return
        }
        active = true
        next(500)
        Log.i(TAG, "listening for \"${WakePhrase.PHRASE}\"")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        active = false; instance = null
        main.removeCallbacksAndMessages(null)
        runCatching { recognizer?.destroy() }; recognizer = null
        super.onDestroy()
    }

    private fun now() = System.currentTimeMillis()
    private val listenRunnable = Runnable { listen() }
    private fun next(delayMs: Long) { main.removeCallbacks(listenRunnable); main.postDelayed(listenRunnable, delayMs) }

    private fun listen() {
        if (!active) return
        if ((appVisible && !capturing) || now() < quietUntil) { next(1500); return }
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this) ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            next(10_000); return
        }
        val r = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also { it.setRecognitionListener(listener); recognizer = it }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (capturing) putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            else if (segmented) {
                // One long session through silences instead of a new one (and a beep) every few seconds.
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_MS)
            }
        }
        runCatching { r.startListening(i); listening = true }.onFailure { next(2000) }
        // End the long session ourselves, quietly, just before the recogniser would (and beep).
        if (!capturing && segmented) { main.removeCallbacks(quietRestart); main.postDelayed(quietRestart, SESSION_MS - 5_000L) }
    }

    private fun stopListening() { main.removeCallbacks(quietRestart); if (listening) runCatching { recognizer?.cancel() }; listening = false }

    private val quietRestart = Runnable { if (active && !capturing) { stopListening(); next(300) } }

    private val listener = object : RecognitionListener {
        override fun onPartialResults(b: Bundle) { debug("partial", b); if (!capturing && heardPhrase(b)) triggered() }
        override fun onSegmentResults(b: Bundle) { debug("segment", b); if (!capturing && heardPhrase(b)) triggered() }
        override fun onEndOfSegmentedSession() { Log.d(TAG, "segmented session ended"); listening = false; next(250) }
        override fun onResults(b: Bundle) {
            debug("final", b)
            listening = false
            when {
                capturing -> b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(::describe) ?: next(300)
                heardPhrase(b) -> triggered()
                else -> next(250)
            }
        }
        override fun onError(error: Int) {
            Log.d(TAG, "recogniser error $error (segmented=$segmented, failures=$segmentFailures)")
            listening = false
            // A phone whose recogniser cannot hold a long session falls back to short ones.
            if (segmented && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && ++segmentFailures >= 3) segmented = false
            next(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 250 else 2500)
        }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** Debug builds only: what the recogniser returned, to see why the phrase was or was not matched. */
    private fun debug(kind: String, b: Bundle) {
        if (edu.aub.helpagent.BuildConfig.DEBUG) Log.d(TAG, "$kind: ${b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().map { it.take(60) }}")
    }

    private fun heardPhrase(b: Bundle) = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().any(WakePhrase::matches)

    private fun triggered() {
        if (now() < quietUntil) return
        stopListening()
        quietUntil = now() + 8_000
        Log.i(TAG, "heard the phrase")
        val started = QuickStart.startOrResume(this)
        bringAppForward()
        if (!started) { next(8_000); return }
        // After "I'm here with you. Tell me what happened." the next sentence is the description.
        val graph = AppGraph.get(this)
        graph.scope.launch {
            graph.speaker.awaitIdle(10_000)
            main.post { quietUntil = 0; captureUntil = now() + 20_000; next(0) }
        }
    }

    private fun describe(text: String) {
        captureUntil = 0; quietUntil = now() + 15_000
        Log.i(TAG, "description taken by voice")
        AppGraph.get(this).coordinator.submit(Event.UserSpeech(text))
        next(15_000)
    }

    /** Over the lock screen if Android allows it (full-screen notification, like an incoming call), else a notification to tap. */
    private fun bringAppForward() {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Help Agent is with you")
            .setContentText("Tell me what happened.")
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
        }
        runCatching { startActivity(open) }
    }

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(LISTEN_CHANNEL, "Listening for \"${WakePhrase.PHRASE}\"", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Started by voice", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun listeningNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, LISTEN_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Say \"${WakePhrase.PHRASE}\" to start")
            .setContentText("Works offline. Nothing is recorded. Turn it off in Help Agent's Settings.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val TAG = "HelpAgentWake"
        private const val LISTEN_CHANNEL = "wake"
        private const val ALERT_CHANNEL = "wake_alert"
        private const val LISTEN_ID = 41
        private const val ALERT_ID = 42
        private const val SESSION_MS = 5 * 60 * 1000 // an Int; the recogniser reads it with getInt
        @Volatile private var instance: WakeWordService? = null
        /** True while the app is on screen: it uses the microphone itself then. */
        @Volatile private var appVisible = false

        val running: Boolean get() = instance != null

        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java)) }
                .onFailure { Log.w(TAG, "could not start: ${it.message}") }
        }

        fun stop(context: Context) { context.stopService(Intent(context, WakeWordService::class.java)) }

        fun setAppVisible(visible: Boolean) {
            appVisible = visible
            instance?.let { s -> s.main.post { if (visible && !s.capturing) s.stopListening() else s.next(800) } }
        }
    }
}
