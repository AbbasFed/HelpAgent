package edu.aub.helpagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.BuildConfig
import edu.aub.helpagent.core.data.AgentMode
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.platform.SpeechInput

/** Section 7: one main screen. Card on top, one question, timers + help status, big buttons, mic. */
@Composable
fun MainScreen(vm: MainViewModel, onOpenFeasibility: () -> Unit, onOpenHelpers: () -> Unit) {
    val state by vm.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val speech by vm.speechStatus.collectAsState()
    val restored by vm.restoredNotice.collectAsState()
    val now by vm.now.collectAsState()
    val card = vm.graph.config.cards.card(state.activeCardId ?: "")
    var showDebug by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    val started = state.journal.isNotEmpty()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("HelpAgent  •  ${if (settings.agentMode == AgentMode.LLM) "agent" else "baseline B"}", fontWeight = FontWeight.Bold)
            Row {
                TextButton(onClick = { showSettings = !showSettings }) { Text("Settings") }
                if (BuildConfig.DEBUG_DRAWER) TextButton(onClick = { showDebug = !showDebug }) { Text("Debug") }
            }
        }
        if (restored) Text("Resumed incident after restart.", color = MaterialTheme.colorScheme.primary)

        if (showSettings) SettingsPanel(vm, settings, onOpenFeasibility)

        if (!started) {
            Spacer(Modifier.height(24.dp))
            Text("Help me get help for this person.", fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            BigButton("START", Color(0xFFB71C1C)) { vm.startIncident() }
        } else {
            // Top: current card
            Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))) {
                Column(Modifier.padding(16.dp)) {
                    Text(card?.title ?: "Getting ready…", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(card?.text ?: "", fontSize = 20.sp)
                }
            }
            // One outstanding question
            state.pendingQuestion?.let { q ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD))) {
                    Column(Modifier.padding(12.dp)) {
                        Text(q.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        if (q.kind == QuestionKind.CALL_OUTCOME) OutcomeButtons(vm)
                        if (q.kind == QuestionKind.PLACE_CLARIFY) q.options.forEach { opt ->
                            OutlinedButton(onClick = { vm.submit(Event.UserSpeech(opt)) }, Modifier.fillMaxWidth()) { Text(opt, fontSize = 18.sp) }
                        }
                    }
                }
            }
            StatusRow(state, now)
            state.lastSpoken?.let { Text("🔊 $it", fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp)) }

            // Big buttons
            Row(Modifier.fillMaxWidth()) {
                BigButton("Repeat", Color(0xFF546E7A), Modifier.weight(1f)) { vm.button(ButtonKind.REPEAT) }
                Spacer(Modifier.width(8.dp))
                BigButton("Done", Color(0xFF2E7D32), Modifier.weight(1f)) { vm.button(ButtonKind.DONE) }
                Spacer(Modifier.width(8.dp))
                BigButton("Not done", Color(0xFFEF6C00), Modifier.weight(1f)) { vm.button(ButtonKind.NOT_DONE) }
            }
            Spacer(Modifier.height(8.dp))
            BigButton("Something changed", Color(0xFF6A1B9A)) { vm.button(ButtonKind.SOMETHING_CHANGED) }
            Spacer(Modifier.height(8.dp))
            BigButton(callLabel(state), Color(0xFFB71C1C)) { vm.button(ButtonKind.CALL_HELP) }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                BigButton("Prepare handover", Color(0xFF1565C0), Modifier.weight(1f)) { vm.button(ButtonKind.PREPARE_HANDOVER) }
                Spacer(Modifier.width(8.dp))
                when (state.phase) {
                    IncidentPhase.ACTIVE -> BigButton("Responder arrived", Color(0xFF00695C), Modifier.weight(1f)) { vm.button(ButtonKind.RESPONDER_ARRIVED) }
                    IncidentPhase.RESPONDER_ARRIVED -> BigButton("Handed over", Color(0xFF00695C), Modifier.weight(1f)) { vm.button(ButtonKind.HANDED_OVER) }
                    IncidentPhase.HANDED_OVER -> BigButton("New incident", Color(0xFF455A64), Modifier.weight(1f)) { vm.startIncident() }
                }
            }
            if (state.retry != null) TextButton(onClick = { vm.button(ButtonKind.CANCEL) }) { Text("Cancel automatic retries") }
            TextButton(onClick = onOpenHelpers) { Text("Helpers (hotspot + QR)") }

            // Mic + typed fallback
            Spacer(Modifier.height(8.dp))
            val listening = speech is SpeechInput.Status.Listening
            BigButton(
                when (speech) {
                    is SpeechInput.Status.Listening -> "🎤 Listening… (tap to stop)"
                    is SpeechInput.Status.Unavailable -> "🎤 Offline speech unavailable – type below"
                    is SpeechInput.Status.Error -> "🎤 ${(speech as SpeechInput.Status.Error).message} – tap to retry"
                    else -> "🎤 Speak"
                },
                if (listening) Color(0xFFC62828) else Color(0xFF37474F),
            ) { if (listening) vm.speech.stop() else vm.speech.start() }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedTextField(typed, { typed = it }, Modifier.weight(1f), placeholder = { Text("…or type what you'd say") }, singleLine = true)
                Spacer(Modifier.width(6.dp))
                Button(onClick = { if (typed.isNotBlank()) { vm.submit(Event.UserSpeech(typed)); typed = "" } }) { Text("Send") }
            }
        }

        if (showDebug && BuildConfig.DEBUG_DRAWER) DebugDrawer(vm, state)
    }
}

private fun callLabel(s: IncidentState): String = when {
    s.activeCall != null -> "Call in progress – report outcome"
    s.helpStatus == HelpStatus.CONFIRMED -> "Call help (already confirmed)"
    else -> "Call help"
}

@Composable
private fun OutcomeButtons(vm: MainViewModel) {
    var eta by remember { mutableStateOf("") }
    Column {
        Row(Modifier.fillMaxWidth()) {
            OutlinedButton({ vm.callOutcome(AttemptResult.NO_ANSWER, null) }, Modifier.weight(1f)) { Text("No answer") }
            Spacer(Modifier.width(6.dp))
            OutlinedButton({ vm.callOutcome(AttemptResult.ACCEPTED, eta.toIntOrNull()) }, Modifier.weight(1f)) { Text("Accepted") }
        }
        Row(Modifier.fillMaxWidth()) {
            OutlinedButton({ vm.callOutcome(AttemptResult.REACHED_NOT_CONFIRMED, null) }, Modifier.weight(1f)) { Text("Reached, not confirmed") }
            Spacer(Modifier.width(6.dp))
            OutlinedButton({ vm.callOutcome(AttemptResult.UNSURE, null) }, Modifier.weight(1f)) { Text("Not sure") }
        }
        OutlinedTextField(eta, { eta = it.filter(Char::isDigit) }, label = { Text("ETA minutes (if given)") }, singleLine = true)
    }
}

@Composable
private fun StatusRow(s: IncidentState, now: Long) {
    val contactName = { id: String? -> id?.let { cid -> "contact $cid" } ?: "" }
    val status = when (s.helpStatus) {
        HelpStatus.NOT_STARTED -> "Help not requested yet"
        HelpStatus.ATTEMPTING -> s.activeCall?.let { "Calling ${it.contactId}…" } ?: s.retry?.let { "Retry in ${((it.dueAt - now) / 1000).coerceAtLeast(0)} s" } ?: "Attempting to reach help"
        HelpStatus.PENDING_NO_SIGNAL -> "No signal – will retry when it returns"
        HelpStatus.REACHED_NOT_CONFIRMED -> "Reached, help not confirmed"
        HelpStatus.CONFIRMED -> "Help confirmed" + (s.etaMin?.let { ", ETA $it min" } ?: ", ETA unknown")
    }
    Text(status, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = if (s.helpStatus == HelpStatus.CONFIRMED) Color(0xFF2E7D32) else Color(0xFFB71C1C))
    Text("Location: ${s.location.status.name.lowercase().replace('_', ' ')}" + (s.location.label?.let { " – $it" } ?: ""), fontSize = 14.sp)
    s.timers.filter { !it.finished }.forEach { t ->
        Text("⏱ ${t.label}: ${((t.endsAt - now) / 1000).coerceAtLeast(0)} s", fontSize = 16.sp)
    }
    s.activeTask?.let { Text("Task: ${it.title} (${it.status.name.lowercase()})", fontSize = 14.sp) }
    @Suppress("UNUSED_VARIABLE") val unused = contactName
}

@Composable
fun BigButton(label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().height(60.dp), colors = ButtonDefaults.buttonColors(containerColor = color)) {
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SettingsPanel(vm: MainViewModel, settings: edu.aub.helpagent.core.data.Settings, onOpenFeasibility: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Settings", fontWeight = FontWeight.Bold)
            Row { Text("Mode: "); TextButton({ vm.setMode(AgentMode.LLM) }) { Text(if (settings.agentMode == AgentMode.LLM) "[LLM agent]" else "LLM agent") }
                TextButton({ vm.setMode(AgentMode.BASELINE) }) { Text(if (settings.agentMode == AgentMode.BASELINE) "[Baseline B]" else "Baseline B") } }
            Text("Allow-listed test numbers (only these can be dialled):", fontSize = 13.sp)
            for (slot in listOf("test1", "test2", "test3")) {
                var v by remember(settings) { mutableStateOf(settings.testNumbers[slot] ?: "") }
                Row(Modifier.fillMaxWidth()) {
                    OutlinedTextField(v, { v = it }, Modifier.weight(1f), label = { Text(slot) }, singleLine = true)
                    TextButton({ vm.setTestNumber(slot, v) }) { Text("Save") }
                }
            }
            var mp by remember(settings) { mutableStateOf(settings.modelPath) }
            Row(Modifier.fillMaxWidth()) {
                OutlinedTextField(mp, { mp = it }, Modifier.weight(1f), label = { Text("Model .task path") }, singleLine = true)
                TextButton({ vm.setModelPath(mp) }) { Text("Save") }
            }
            TextButton(onClick = onOpenFeasibility) { Text("Open LLM feasibility test screen (M1)") }
        }
    }
}

@Composable
private fun DebugDrawer(vm: MainViewModel, state: IncidentState) {
    var noGps by remember { mutableStateOf(edu.aub.helpagent.platform.DebugToggles.simulateNoGps) }
    var noSignal by remember { mutableStateOf(edu.aub.helpagent.platform.DebugToggles.simulateNoSignal) }
    Column(Modifier.fillMaxWidth().background(Color(0xFFECEFF1)).padding(8.dp)) {
        Text("DEBUG", fontWeight = FontWeight.Bold)
        Row { Text("Simulate no GPS"); Switch(noGps, { noGps = it; vm.toggleNoGps(it) }) ; Spacer(Modifier.width(12.dp)); Text("Simulate no signal"); Switch(noSignal, { noSignal = it; vm.toggleNoSignal(it) }) }
        Row {
            TextButton({ vm.submit(Event.SignalChanged(true)) }) { Text("signal on") }
            TextButton({ vm.submit(Event.RetryDue(state.retry?.contactId)) }) { Text("fire retry") }
            state.timers.firstOrNull { !it.finished }?.let { t -> TextButton({ vm.submit(Event.TimerFinished(t.timerId)) }) { Text("fire ${t.timerId}") } }
        }
        Text("Controller: ${vm.graph.controllerId}", fontSize = 12.sp)
        HorizontalDivider()
        Text("Event log", fontWeight = FontWeight.Bold)
        state.journal.takeLast(25).forEach { Text("${java.text.SimpleDateFormat("HH:mm:ss").format(it.timestamp)} [${it.type}] ${it.text}", fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
        HorizontalDivider()
        Text("Agent steps", fontWeight = FontWeight.Bold)
        Text(vm.stepLogText(), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        HorizontalDivider()
        Text("State dump", fontWeight = FontWeight.Bold)
        Text(edu.aub.helpagent.core.tools.CompactState.toJson(state, vm.graph.ctx).toString(), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
