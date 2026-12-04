package edu.aub.helpagent.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import edu.aub.helpagent.AppGraph
import edu.aub.helpagent.core.data.AgentMode
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.platform.DebugToggles
import edu.aub.helpagent.platform.IncidentService
import edu.aub.helpagent.platform.SpeechInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val graph: AppGraph = AppGraph.get(app)
    val state: StateFlow<IncidentState> = graph.store.state
    val settings = graph.settingsRepo.settings

    /** The feasibility screen temporarily redirects recognised speech to itself. */
    @Volatile var speechSink: ((String) -> Unit)? = null
    val speech = SpeechInput(app) { text -> speechSink?.invoke(text) ?: userSaid(text) }
    val speechStatus = speech.status
    val heard = speech.heard
    val busy = graph.coordinator.busy
    val draft = graph.draft
    /** True when the free-conversation model is in use (photos can be sent). */
    val canSendPhotos: Boolean get() = graph.conversational

    /** A new empty file for the camera to write into. */
    fun newPhotoFile(): java.io.File = java.io.File(getApplication<Application>().filesDir, "photos").apply { mkdirs() }.let { java.io.File(it, "photo-${System.currentTimeMillis()}.jpg") }
    fun sendPhoto(file: java.io.File) { if (file.length() > 0) { stopTalking(); submit(Event.UserPhoto(file.absolutePath)) } }
    val voices = graph.speaker.voices

    fun setVoice(name: String) {
        graph.settingsRepo.update { it.copy(voice = name) }
        graph.speaker.applyVoice()
    }
    fun previewVoice(name: String) = graph.speaker.preview(name)

    private val _restoredNotice = MutableStateFlow(false)
    val restoredNotice: StateFlow<Boolean> = _restoredNotice

    private val _now = MutableStateFlow(System.currentTimeMillis())
    val now: StateFlow<Long> = _now

    init {
        if (graph.store.restored && graph.store.current.hasStarted && !graph.store.current.phase.isClosed) {
            _restoredNotice.value = true
            IncidentService.ensureRunning(app)
            viewModelScope.launch { graph.coordinator.restore() }
        }
        viewModelScope.launch {
            while (true) { _now.value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
        }
    }

    val speaking = graph.speaker.speaking

    fun submit(e: Event) = graph.coordinator.submit(e)

    /** Anything the user does interrupts whatever the phone is still saying. */
    fun stopTalking() = graph.speaker.stop()
    fun userSaid(text: String) { stopTalking(); submit(Event.UserSpeech(text)) }
    fun startListening() { stopTalking(); speech.start() }

    fun startIncident() {
        IncidentService.ensureRunning(getApplication())
        _restoredNotice.value = false
        graph.coordinator.startIncident()
    }

    /** Opening the illustrated steps is recorded for the handover; the step screen does the talking. */
    fun openGuide(id: String) {
        stopTalking()
        // Browsing the steps from the home screen, with no incident running, records nothing.
        if (state.value.hasStarted && !state.value.phase.isClosed) submit(Event.GuideOpened(id))
    }
    fun speakStep(text: String) { graph.speaker.stop(); graph.speaker.speak(text) }

    fun chooseTopic(id: String) { stopTalking(); submit(Event.TopicChosen(id)) }

    fun button(kind: ButtonKind) { stopTalking(); submit(Event.Button(kind)) }

    fun callOutcome(result: AttemptResult, etaMin: Int?) {
        val attempt = state.value.activeCall ?: return
        stopTalking()
        submit(Event.CallOutcome(attempt.id, result, etaMin))
    }

    fun setMode(mode: AgentMode) {
        graph.settingsRepo.update { it.copy(agentMode = mode) }
        graph.rebuild()
    }

    fun setDemoCallNumber(number: String) {
        graph.settingsRepo.update { it.copy(testNumbers = it.testNumbers + ("test1" to number.trim())) }
    }

    fun openRedCrossDialer(): Boolean {
        val context = getApplication<Application>()
        stopTalking()
        val destination = if (edu.aub.helpagent.BuildConfig.DEBUG) {
            val number = graph.settings.testNumbers["test1"].orEmpty()
            val verdict = edu.aub.helpagent.core.tools.NumberSafety.check(number, listOf(number), graph.config.policy)
            if (number == graph.settingsRepo.defaults.testNumbers["test1"] ||
                verdict != edu.aub.helpagent.core.tools.NumberSafety.Verdict.Allowed
            ) {
                Toast.makeText(context, "Set a valid demo phone number in Settings.", Toast.LENGTH_LONG).show()
                return false
            }
            edu.aub.helpagent.core.tools.NumberSafety.normalize(number)
        } else {
            "140"
        }
        val dial = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", destination, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(dial)
            submit(Event.Button(ButtonKind.RED_CROSS_DIALER))
            true
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, "Open your phone app and dial $destination.", Toast.LENGTH_LONG).show()
            false
        }
    }

    /** Turns the "Help me, agent" listener on or off. Returns false if the microphone is not allowed. */
    fun setWakeWord(on: Boolean): Boolean {
        val ctx = getApplication<android.app.Application>()
        val mic = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (on && !mic) return false
        graph.settingsRepo.update { it.copy(wakeWord = on) }
        if (on) edu.aub.helpagent.platform.WakeWordService.start(ctx) else edu.aub.helpagent.platform.WakeWordService.stop(ctx)
        return true
    }

    fun setOwnNumber(number: String) = graph.settingsRepo.update { it.copy(ownNumber = number.trim()) }

    fun setChatModelPath(path: String) {
        graph.settingsRepo.update { it.copy(chatModelPath = path.trim()) }
        graph.rebuild()
    }

    fun setModelPath(path: String) {
        graph.settingsRepo.update { it.copy(modelPath = path.trim()) }
        graph.rebuild()
    }

    fun toggleNoGps(v: Boolean) { DebugToggles.simulateNoGps = v }
    fun toggleNoSignal(v: Boolean) {
        DebugToggles.simulateNoSignal = v
        submit(Event.SignalChanged(!v))
    }

    fun stepLogText(): String = graph.memoryLog.records.takeLast(40).joinToString("\n") {
        "#${it.step} ${it.event.take(40)} | ${it.tool ?: "say"} | ${it.parse} | ${it.validation.take(60)} | ${it.llmLatencyMs}ms"
    }

    override fun onCleared() { speech.destroy() }
}
