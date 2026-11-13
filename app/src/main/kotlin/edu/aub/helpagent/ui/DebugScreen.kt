package edu.aub.helpagent.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.tools.CompactState
import edu.aub.helpagent.platform.DebugToggles
import java.text.SimpleDateFormat

/** Section 7 debug drawer: simulate conditions, fire timers, and read the logs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsState()
    var noGps by remember { mutableStateOf(DebugToggles.simulateNoGps) }
    var noSignal by remember { mutableStateOf(DebugToggles.simulateNoSignal) }
    val fmt = remember { SimpleDateFormat("HH:mm:ss") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Debug tools", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        containerColor = Color.White,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            SectionLabel("Simulate")
            Panel(Palette.GreyBg) {
                ToggleRow("No GPS (next incident asks for a landmark)", noGps) { noGps = it; vm.toggleNoGps(it) }
                ToggleRow("No phone signal", noSignal) { noSignal = it; vm.toggleNoSignal(it) }
                VSpace(8)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    OutlinedButton({ vm.submit(Event.SignalChanged(true)) }) { Text("Signal returns") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton({ vm.submit(Event.RetryDue(state.retry?.contactId)) }, enabled = state.retry != null) { Text("Fire retry now") }
                    state.timers.filter { !it.finished }.forEach { t ->
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({ vm.submit(Event.TimerFinished(t.timerId)) }) { Text("Fire ${t.label}") }
                    }
                }
                VSpace(6)
                Text("Controller: ${vm.graph.controllerId}   ·   incident ${state.incidentId}", fontSize = 12.sp, color = Palette.Muted)
            }

            SectionLabel("Event log (latest 40)")
            Panel(Palette.GreyBg) {
                if (state.journal.isEmpty()) Text("No incident yet.", fontSize = 13.sp, color = Palette.Muted)
                state.journal.takeLast(40).forEach {
                    Text("${fmt.format(it.timestamp)} [${it.type}] ${it.text}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                }
            }

            SectionLabel("Agent steps (LLM mode)")
            Panel(Palette.GreyBg) {
                val steps = vm.stepLogText()
                Text(if (steps.isBlank()) "No LLM steps recorded. Full log: files/logs/agent-steps.jsonl" else steps,
                    fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
            }

            SectionLabel("State as the agent sees it")
            Panel(Palette.GreyBg) {
                Text(CompactState.toJson(state, vm.graph.ctx).toString(), fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
            }
            VSpace(24)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked, onChange)
    }
}
