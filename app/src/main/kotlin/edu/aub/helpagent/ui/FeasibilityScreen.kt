package edu.aub.helpagent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.agent.AgentOutput
import edu.aub.helpagent.core.agent.AgentOutputParser
import edu.aub.helpagent.core.agent.LlmRequest
import edu.aub.helpagent.core.agent.ParseResult
import edu.aub.helpagent.core.tools.CompactState
import edu.aub.helpagent.llm.MediaPipeLlmClient
import edu.aub.helpagent.platform.SpeechInput
import kotlinx.coroutines.launch

/**
 * M1 feasibility spike: load model -> one spoken (or typed) input -> one JSON tool call ->
 * executed through the validator -> state saved -> spoken reply. Shows latency and memory.
 */
@Composable
fun FeasibilityScreen(vm: MainViewModel, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val speech by vm.speechStatus.collectAsState()
    var log by remember { mutableStateOf("Model path: ${settings.modelPath}\n") }
    var input by remember { mutableStateOf("A man collapsed next to me near Jafet library, he is breathing") }
    var busy by remember { mutableStateOf(false) }
    val client = remember(settings.modelPath) { MediaPipeLlmClient(vm.graph.context, settings.modelPath) }
    val pendingSpeech = remember { mutableStateOf<String?>(null) }

    fun append(s: String) { log += s + "\n" }

    androidx.compose.runtime.DisposableEffect(Unit) {
        vm.speechSink = { text -> input = text; pendingSpeech.value = text }
        onDispose { vm.speechSink = null }
    }

    fun runOnce(text: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (!client.modelExists) { append("Model file not found. Push it with adb (see README)."); return@launch }
                val stats = client.ensureLoaded()
                append("Loaded in ${stats.loadMs} ms, PSS ${stats.pssKbBefore / 1024} MB -> ${stats.pssKbAfter / 1024} MB")
                val graph = vm.graph
                if (graph.store.current.journal.isEmpty()) graph.store.update { it.copy(goal = "Help me get help for this person.") }
                val state = graph.store.current
                val allowed = graph.policy.allowedActions(state)
                val user = graph.prompts.userPrompt(state.goal, CompactState.toJson(state, graph.ctx), allowed, "user said: \"$text\"", emptyList())
                val resp = client.complete(LlmRequest(graph.prompts.systemPrompt, user))
                append("LLM ${resp.latencyMs} ms, prompt ${resp.promptChars} chars\nRAW: ${resp.text.take(400)}")
                when (val p = AgentOutputParser.parse(resp.text)) {
                    is ParseResult.Invalid -> { append("PARSE INVALID: ${p.reason}"); graph.speaker.speak("I did not understand the model output.") }
                    is ParseResult.Ok -> when (val o = p.output) {
                        is AgentOutput.Say -> { append("SAY: ${o.text}"); graph.speaker.speak(o.text) }
                        is AgentOutput.Action -> {
                            val r = graph.executor.run(o.call)
                            append("TOOL ${o.call.tool} -> ${r.validation} ${r.output.toString().take(300)} (${r.durationMs} ms)")
                            append("State saved: ${graph.store.current.observations.size} observations, ${graph.store.current.tasks.size} tasks, card=${graph.store.current.activeCardId}")
                            graph.speaker.speak(if (r.ok) "Done: ${o.call.tool.replace('_', ' ')}." else "That action was rejected.")
                        }
                    }
                }
                append("Memory now: PSS ${android.os.Debug.getPss() / 1024} MB")
            } catch (e: Throwable) {
                append("ERROR: ${e.javaClass.simpleName}: ${e.message}")
            } finally { busy = false }
        }
    }

    androidx.compose.runtime.LaunchedEffect(pendingSpeech.value) {
        pendingSpeech.value?.let { text -> pendingSpeech.value = null; append("HEARD: $text"); runOnce(text) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row { TextButton(onClick = onBack) { Text("← Back") }; Text("LLM feasibility test (M1)", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(top = 12.dp)) }
        Text("Loads the on-device model, sends one sentence through the real agent prompt, and shows the raw output, the validated tool call, latency and memory.", fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), label = { Text("Input (or use mic)") })
        Row {
            Button(onClick = { runOnce(input) }, enabled = !busy) { Text(if (busy) "Running…" else "Run once") }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = {
                if (speech is SpeechInput.Status.Listening) vm.speech.stop() else vm.speech.start()
            }) { Text(if (speech is SpeechInput.Status.Listening) "🎤 stop" else "🎤 speak") }
            TextButton(onClick = { scope.launch { client.ensureLoaded(); append("Preloaded.") } }, enabled = !busy) { Text("Preload") }
        }
        Text("Speech: ${speech::class.simpleName}  (on-device STT available: ${vm.speech.available})", fontSize = 12.sp)
        Text(log, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}
