package edu.aub.helpagent.ui

import android.app.Application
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
        // One test phone now: older installs may have three slots set; keep the first number for all of them.
        val t = graph.settings.testNumbers
        val one = SLOTS.firstNotNullOfOrNull { t[it]?.trim()?.takeIf(String::isNotBlank) }
        if (one != null && SLOTS.any { t[it]?.trim() != one }) setTestNumber(one)
        // Only once per process: a recreated screen is not an app restart.
        val firstScreen = graph.restoreChecked.compareAndSet(false, true)
        if (firstScreen && graph.store.restored && graph.store.current.hasStarted && !graph.store.current.phase.isClosed) {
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

    fun startIncident(findLocation: Boolean = false) {
        IncidentService.ensureRunning(getApplication())
        _restoredNotice.value = false
        // Started on purpose: call for help first, ask what happened after. Finding the place first calls nobody yet.
        graph.coordinator.startIncident(callNow = !findLocation, findLocation = findLocation)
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

    /** The one test phone the app may call. Every demo contact (dispatch, ambulance, hospital) rings this number. */
    fun setTestNumber(number: String) {
        graph.settingsRepo.update { it.copy(testNumbers = it.testNumbers + SLOTS.map { s -> s to number.trim() }) }
        graph.rebuild()
    }

    /** Turning automatic calls off also stops a retry that is already waiting, and says so. */
    fun setAutomaticCalls(on: Boolean) {
        graph.settingsRepo.update { it.copy(automaticCalls = on) }
        graph.rebuild()
        val s = state.value
        if (!on && s.retry != null && !s.phase.isClosed) submit(Event.Button(ButtonKind.CANCEL))
    }

    /** True once at least one test number differs from the shipped placeholders. */
    fun testNumbersConfigured(): Boolean {
        val s = settings.value
        val d = graph.settingsRepo.defaults.testNumbers
        return s.allowedNumbers.any { n -> n !in d.values }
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

    private companion object { val SLOTS = listOf("test1", "test2", "test3") }
}
