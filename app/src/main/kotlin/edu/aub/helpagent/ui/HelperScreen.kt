package edu.aub.helpagent.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.model.HelperStatus
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** M6: shows the two QR codes (Wi-Fi config, local URL), joined helpers and their tasks. */
@Composable
fun HelperScreen(vm: MainViewModel, onBack: () -> Unit) {
    val hub = vm.graph.helperHub
    val session by hub.session.collectAsState()
    val status by hub.status.collectAsState()
    val state by vm.state.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row { TextButton(onClick = onBack) { Text("← Back") }; Text("Helpers", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.padding(top = 12.dp)) }
        Text("Status: $status", fontSize = 13.sp)
        val s = session
        if (s == null) {
            Text("Start a helper session: the phone opens a local-only hotspot and a web page. Helpers scan two codes. They never see patient details.")
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                scope.launch {
                    vm.graph.executor.run(ToolCall(ToolNames.CREATE_HELPER_SESSION, buildJsonObject { put("n", JsonPrimitive(vm.graph.config.policy.defaultHelpersWanted)) }))
                }
            }) { Text("I need people – start session") }
        } else {
            Text("I need ${s.wanted} people to scan this.", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("1) Join Wi-Fi  ${s.ssid}" + (if (s.passphrase.isNotEmpty()) "  /  ${s.passphrase}" else ""), fontSize = 14.sp)
            Image(s.wifiQr.asImageBitmap(), "wifi qr", Modifier.size(220.dp))
            Text("2) Open  ${s.url}", fontSize = 14.sp)
            Image(s.urlQr.asImageBitmap(), "url qr", Modifier.size(220.dp))
            Row {
                Button(onClick = { scope.launch { vm.graph.executor.run(ToolCall(ToolNames.REQUEST_MORE_HELPERS, buildJsonObject { put("n", JsonPrimitive(1)) })) } }) { Text("Need one more") }
                Spacer(Modifier.size(8.dp))
                TextButton(onClick = { hub.stop(); vm.graph.store.update { it.copy(helperSession = null) } }) { Text("Stop session") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Joined helpers", fontWeight = FontWeight.Bold)
        if (state.helpers.isEmpty()) Text("none yet", fontSize = 13.sp)
        state.helpers.forEach { h ->
            val task = state.tasks.firstOrNull { it.assignee == h.id && it.status != edu.aub.helpagent.core.model.TaskStatus.DONE }
            Text("• ${h.name} (${h.status.name.lowercase()})" + (task?.let { " – ${it.title} [${it.status.name.lowercase()}]" } ?: " – no task"), fontSize = 15.sp,
                color = if (h.status == HelperStatus.LEFT) androidx.compose.ui.graphics.Color.Gray else androidx.compose.ui.graphics.Color.Black)
        }
        Spacer(Modifier.height(12.dp))
        Text("Open tasks", fontWeight = FontWeight.Bold)
        state.tasks.filter { it.status != edu.aub.helpagent.core.model.TaskStatus.DONE }.forEach { t ->
            Row(Modifier.fillMaxWidth()) {
                Text("• ${t.title} → ${t.assignee ?: "unassigned"}", Modifier.weight(1f), fontSize = 14.sp)
                state.helpers.filter { it.status == HelperStatus.ACTIVE }.forEach { h ->
                    TextButton(onClick = { scope.launch { vm.graph.executor.run(ToolCall(ToolNames.ASSIGN_TASK, buildJsonObject { put("helper_id", JsonPrimitive(h.id)); put("task_id", JsonPrimitive(t.id)) })) } }) { Text("→${h.name}") }
                }
            }
        }
    }
}
