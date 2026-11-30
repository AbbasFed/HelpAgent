package edu.aub.helpagent.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** M6: recruit bystanders. Two QR codes (join Wi-Fi, open page), who joined, and what each one is doing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelperScreen(vm: MainViewModel, onBack: () -> Unit) {
    val hub = vm.graph.helperHub
    val session by hub.session.collectAsState()
    val status by hub.status.collectAsState()
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Get people to help", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        containerColor = Color.White,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val s = session
            if (s == null) {
                VSpace(8)
                Panel(Palette.GreyBg) {
                    Text("How it works", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    VSpace(4)
                    Text(
                        "People nearby scan one code with their camera. It opens a ready-written text message to this phone; they just press send. " +
                            "I then text each of them one simple task, for example “wait at the street to guide the ambulance”, and they answer with one digit. " +
                            "No app, no Wi-Fi, and it works at any distance. They never see the patient's details.",
                        fontSize = 15.sp, lineHeight = 22.sp,
                    )
                }
                VSpace(12)
                BigButton("I need people — show the code", Palette.Teal, subtitle = "Asks for ${vm.graph.config.policy.defaultHelpersWanted} helpers; you can ask for more later") {
                    scope.launch {
                        vm.graph.executor.run(ToolCall(ToolNames.CREATE_HELPER_SESSION, buildJsonObject { put("n", JsonPrimitive(vm.graph.config.policy.defaultHelpersWanted)) }))
                    }
                }
            } else {
                VSpace(8)
                Text("I need ${s.wanted} ${if (s.wanted == 1) "person" else "people"} to scan this", fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
                VSpace(10)
                Panel(Palette.GreyBg) {
                    Text("By text message", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    val smsQr = s.smsQr
                    if (smsQr != null) {
                        Text("Scan, then press send. Or text JOIN to ${s.smsNumber}.", fontSize = 14.sp, color = Palette.Muted)
                        VSpace(6)
                        Image(smsQr.asImageBitmap(), "Text message QR code", Modifier.size(240.dp).align(Alignment.CenterHorizontally))
                    } else {
                        Text(s.smsProblem ?: "Not available.", fontSize = 14.sp, color = Palette.Amber, lineHeight = 20.sp)
                    }
                }
                VSpace(10)
                Panel(Palette.GreyBg) {
                    Text("No phone signal? Use Wi-Fi instead", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    val wifiQr = s.wifiQr; val urlQr = s.urlQr
                    if (wifiQr == null || urlQr == null) {
                        Text("Works without signal, but helpers must stay within Wi-Fi range of this phone.", fontSize = 14.sp, color = Palette.Muted, lineHeight = 20.sp)
                        VSpace(6)
                        BigOutlinedButton("Open the Wi-Fi codes", Palette.Grey) { scope.launch(kotlinx.coroutines.Dispatchers.Default) { hub.startWifi() } }
                    } else {
                        Text("Step 1 — join the Wi-Fi  ${s.ssid}" + (if (s.passphrase.isNotEmpty()) "  ·  ${s.passphrase}" else ""), fontSize = 14.sp, color = Palette.Muted)
                        Image(wifiQr.asImageBitmap(), "Wi-Fi QR code", Modifier.size(200.dp).align(Alignment.CenterHorizontally))
                        Text("Step 2 — open the page  ${s.url}", fontSize = 14.sp, color = Palette.Muted)
                        Image(urlQr.asImageBitmap(), "Page QR code", Modifier.size(200.dp).align(Alignment.CenterHorizontally))
                    }
                }
                VSpace(10)
                RowSpaced {
                    BigOutlinedButton("Need one more", Palette.Teal, Modifier.weight(1f)) {
                        scope.launch { vm.graph.executor.run(ToolCall(ToolNames.REQUEST_MORE_HELPERS, buildJsonObject { put("n", JsonPrimitive(1)) })) }
                    }
                    BigOutlinedButton("Stop", Palette.Grey, Modifier.weight(1f)) { hub.stop(); vm.graph.store.update { it.copy(helperSession = null) } }
                }
            }
            Text("Status: $status", fontSize = 12.sp, color = Palette.Muted, modifier = Modifier.padding(top = 6.dp))

            SectionLabel("Who joined")
            Panel(Palette.GreyBg) {
                if (state.helpers.isEmpty()) Text("Nobody yet. Helpers appear here as soon as they enter their name.", fontSize = 14.sp, color = Palette.Muted)
                state.helpers.forEach { h ->
                    val task = state.tasks.firstOrNull { it.assignee == h.id && it.status != TaskStatus.DONE }
                    val left = h.status == HelperStatus.LEFT
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (left) "○" else "●", color = if (left) Palette.Muted else Palette.Green, fontSize = 18.sp)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(h.name + if (left) " (left)" else "", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = if (left) Palette.Muted else Palette.Ink)
                            Text(task?.let { "${it.title} — ${taskWord(it.status)}" } ?: "No task yet", fontSize = 13.sp, color = Palette.Muted)
                        }
                    }
                }
            }

            val open = state.tasks.filter { it.status != TaskStatus.DONE }
            val active = state.helpers.filter { it.status == HelperStatus.ACTIVE }
            if (open.isNotEmpty()) {
                SectionLabel("Give a task to someone")
                Panel(Palette.GreyBg) {
                    open.forEach { t ->
                        Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("Now: ${t.assignee?.let { a -> state.helpers.firstOrNull { it.id == a }?.name ?: a } ?: "nobody"}", fontSize = 12.sp, color = Palette.Muted)
                        if (active.isEmpty()) Text("Waiting for a helper to join…", fontSize = 12.sp, color = Palette.Muted)
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            active.forEach { h ->
                                OutlinedButton(onClick = {
                                    scope.launch { vm.graph.executor.run(ToolCall(ToolNames.ASSIGN_TASK, buildJsonObject { put("helper_id", JsonPrimitive(h.id)); put("task_id", JsonPrimitive(t.id)) })) }
                                }, Modifier.padding(end = 6.dp)) { Text("→ ${h.name}") }
                            }
                        }
                    }
                }
            }
            VSpace(24)
        }
    }
}

private fun taskWord(s: TaskStatus): String = when (s) {
    TaskStatus.SUGGESTED -> "suggested"
    TaskStatus.PENDING -> "waiting"
    TaskStatus.IN_PROGRESS -> "accepted, in progress"
    TaskStatus.DONE -> "done"
    TaskStatus.BLOCKED -> "could not do it"
    TaskStatus.UNKNOWN -> "unknown"
}
