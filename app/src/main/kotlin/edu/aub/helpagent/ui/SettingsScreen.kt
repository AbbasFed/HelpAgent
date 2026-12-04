package edu.aub.helpagent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.BuildConfig
import edu.aub.helpagent.core.data.AgentMode
import kotlinx.coroutines.delay
import java.io.File

/** Settings: who may be called, which brain runs, where the model file is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit, onOpenFeasibility: () -> Unit, onOpenDebug: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val defaults = vm.graph.settingsRepo.defaults

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        containerColor = Color.White,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {

            SectionLabel("Phone this app may call")
            Panel(Palette.GreyBg) {
                Text(
                    "For safety the app can only dial the number below — use your own test phone. " +
                        "Emergency numbers (112, 140, 911…) and short codes are always refused, even if typed here.",
                    fontSize = 14.sp, lineHeight = 20.sp,
                )
                VSpace(8)
                run {
                    var v by remember { mutableStateOf(settings.testNumbers["test1"] ?: "") }
                    val isPlaceholder = v.isNotBlank() && v == defaults.testNumbers["test1"]
                    // Save shortly after typing stops, so there is no Save button to forget.
                    LaunchedEffect(v) { delay(700); if (v.trim() != (settings.testNumbers["test1"] ?: "")) vm.setTestNumber(v) }
                    OutlinedTextField(
                        v, { v = it }, Modifier.fillMaxWidth().padding(vertical = 4.dp), singleLine = true,
                        label = { Text("Test phone") },
                        placeholder = { Text("+961 70 123 456") },
                        supportingText = { Text(if (isPlaceholder) "Placeholder — replace with a real test phone" else "Saved automatically", fontSize = 12.sp) },
                        isError = isPlaceholder,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                }
                Text("Every demo contact (dispatch, ambulance, hospital) rings this phone.", fontSize = 12.sp, color = Palette.Muted)
            }

            SectionLabel("Automatic calls")
            Panel(Palette.GreyBg) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Call for help automatically", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            if (settings.automaticCalls) "After you describe what happened, the app calls by itself and keeps trying every 30 seconds until someone confirms help is coming."
                            else "Off: the app never calls by itself. It calls only when you tap Call help now or ask it to call.",
                            fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp,
                        )
                    }
                    androidx.compose.material3.Switch(settings.automaticCalls, { on -> vm.setAutomaticCalls(on) })
                }
            }

            SectionLabel("This phone's number")
            Panel(Palette.GreyBg) {
                var own by remember { mutableStateOf(settings.ownNumber) }
                OutlinedTextField(
                    own, { own = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Your number, with country code") },
                    placeholder = { Text("+961 70 123 456") }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                LaunchedEffect(own) { delay(700); if (own.trim() != settings.ownNumber) vm.setOwnNumber(own) }
                VSpace(6)
                Text("Helpers scan a code that texts JOIN to this number, so they can help from any distance without an app or Wi-Fi.", fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp)
            }

            SectionLabel("Start by voice")
            Panel(Palette.GreyBg) {
                var refused by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Listen for \u201cHelp me, agent\u201d", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text("Starts an incident even when the app is closed or the phone is locked, then takes what you say next as the description.", fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp)
                    }
                    androidx.compose.material3.Switch(settings.wakeWord, { on -> refused = !vm.setWakeWord(on) })
                }
                VSpace(6)
                Text(
                    if (refused) "Allow the microphone for Help Agent first."
                    else "Uses the phone's own offline speech recogniser: no internet, nothing recorded or saved. Android shows a notification while it listens, and it uses more battery. Nobody is called until you describe what happened.",
                    fontSize = 13.sp, color = if (refused) Palette.Red else Palette.Muted, lineHeight = 18.sp,
                )
            }

            SectionLabel("Assistant mode")
            Panel(Palette.GreyBg) {
                val modelFound = File(settings.modelPath).exists()
                ModeRow(
                    selected = settings.agentMode == AgentMode.LLM,
                    title = "AI agent",
                    detail = "Understands what you say with an on-device language model. " +
                        if (modelFound) "Model file found ✓" else "Model file NOT found — it will fall back to fixed rules.",
                    warn = !modelFound,
                ) { vm.setMode(AgentMode.LLM) }
                ModeRow(
                    selected = settings.agentMode == AgentMode.BASELINE,
                    title = "Rule-based",
                    detail = "Fixed steps, no model needed. Same calls, retries and safety rules.",
                ) { vm.setMode(AgentMode.BASELINE) }
            }

            SectionLabel("Voice")
            Panel(Palette.GreyBg) {
                val voices by vm.voices.collectAsState()
                Text("Offline voices on this phone (${vm.graph.speaker.engineName}). Tap one to hear it and use it.", fontSize = 14.sp, lineHeight = 20.sp)
                if (voices.isEmpty()) Text("No offline English voice found. Install one in the phone's Text-to-speech settings.", fontSize = 13.sp, color = Palette.Amber)
                val current = settings.voice
                ModeRow(selected = current.isBlank(), title = "Automatic", detail = "The phone's standard American voice") { vm.setVoice(""); vm.previewVoice(vm.graph.speaker.currentVoice) }
                voices.filter { "-x-" in it.name }.forEachIndexed { i, v ->
                    ModeRow(selected = v.name == current, title = "Voice ${i + 1}", detail = v.label) { vm.setVoice(v.name); vm.previewVoice(v.name) }
                }
            }

            SectionLabel("AI model file")
            Panel(Palette.GreyBg) {
                var mp by remember { mutableStateOf(settings.modelPath) }
                OutlinedTextField(mp, { mp = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Path to the .task file on this phone") })
                LaunchedEffect(mp) { delay(700); if (mp.trim() != settings.modelPath) vm.setModelPath(mp) }
                VSpace(6)
                Text(
                    if (File(settings.modelPath).exists()) "Found (${File(settings.modelPath).length() / (1024 * 1024)} MB)."
                    else "Not found. Copy it with:  adb push gemma3-1b-it-int4.task /data/local/tmp/llm/",
                    fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp,
                )
            }

            SectionLabel("Conversation model (text + photos)")
            Panel(Palette.GreyBg) {
                var cp by remember { mutableStateOf(settings.chatModelPath) }
                OutlinedTextField(cp, { cp = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Path to the Gemma 3n .task file") })
                LaunchedEffect(cp) { delay(700); if (cp.trim() != settings.chatModelPath) vm.setChatModelPath(cp) }
                VSpace(6)
                Text(
                    if (File(settings.chatModelPath).exists()) "Found (${File(settings.chatModelPath).length() / (1024 * 1024)} MB). The assistant talks freely, suggests first-aid steps and can look at photos."
                    else "Not found. Without it the assistant only understands short sentences and cannot look at photos.",
                    fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp,
                )
            }

            SectionLabel("For developers")
            BigOutlinedButton("LLM feasibility test (M1)", Palette.Blue, subtitle = "Load the model, run one input, see latency and memory") { onOpenFeasibility() }
            if (BuildConfig.DEBUG_DRAWER) { VSpace(8); BigOutlinedButton("Debug tools", Palette.Grey, subtitle = "Simulate no GPS / no signal, fire timers, see logs") { onOpenDebug() } }
            VSpace(24)
        }
    }
}

@Composable
private fun ModeRow(selected: Boolean, title: String, detail: String, warn: Boolean = false, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onSelect() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(4.dp))
        Column {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 13.sp, lineHeight = 18.sp, color = if (warn) Palette.Amber else Palette.Muted)
        }
    }
}
