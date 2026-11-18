package edu.aub.helpagent.platform

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Offline speech-to-text via the platform SpeechRecognizer in on-device mode (API 31+).
 * On older phones or when on-device recognition is unavailable, [available] is false and the UI
 * falls back to buttons + text entry.
 */
class SpeechInput(private val context: Context, private val onResult: (String) -> Unit) {

    sealed class Status {
        data object Idle : Status()
        data object Listening : Status()
        data class Error(val message: String) : Status()
        data object Unavailable : Status()
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    /** What has been heard so far while listening, so the user can see the microphone is working. */
    private val _heard = MutableStateFlow("")
    val heard: StateFlow<String> = _heard

    val available: Boolean = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    private var recognizer: SpeechRecognizer? = null

    fun start() {
        if (!available) { _status.value = Status.Unavailable; return }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { it.setRecognitionListener(listener) }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        _heard.value = ""
        _status.value = Status.Listening
        recognizer?.startListening(intent)
    }

    fun stop() { recognizer?.stopListening() }
    fun destroy() { recognizer?.destroy(); recognizer = null }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) {
            // Stopped early or timed out, but words were already heard: use them instead of failing.
            val soFar = _heard.value
            if (soFar.isNotBlank()) { _heard.value = ""; _status.value = Status.Idle; onResult(soFar); return }
            _status.value = Status.Error(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission missing"
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Offline language pack missing"
                    else -> "Speech error $error"
                }
            )
        }
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            val final = text?.takeIf { it.isNotBlank() } ?: _heard.value
            _heard.value = ""
            _status.value = if (final.isBlank()) Status.Error("Didn't catch that") else Status.Idle
            if (final.isNotBlank()) onResult(final)
        }
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { _heard.value = it }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
