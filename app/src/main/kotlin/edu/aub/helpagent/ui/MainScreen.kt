package edu.aub.helpagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.platform.SpeechInput
import java.io.File

/**
 * Section 7: one main screen. Top to bottom: what is happening (status), the one question the
 * assistant is waiting for, what to do now (card + task), the assistant's last words, the big
 * action buttons, and a talk bar (mic + typed fallback) pinned at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, onOpenSettings: () -> Unit, onOpenDebug: () -> Unit, onOpenHelpers: () -> Unit) {
    val state by vm.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val speech by vm.speechStatus.collectAsState()
    val restored by vm.restoredNotice.collectAsState()
    val now by vm.now.collectAsState()
    val speaking by vm.speaking.collectAsState()
    val started = state.journal.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Help Agent", fontWeight = FontWeight.Bold)
                        Text(
                            if (settings.agentMode == AgentMode.LLM) "AI agent · offline" else "Rule-based · offline",
                            fontSize = 12.sp, color = Palette.Muted,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                    if (BuildConfig.DEBUG_DRAWER) IconButton(onClick = onOpenDebug) { Icon(Icons.Default.BugReport, "Debug") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
            )
        },
        bottomBar = { if (started) TalkBar(vm, speech, state) },
        containerColor = Color.White,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            SetupBanners(vm, settings.agentMode, settings.modelPath, vm.testNumbersConfigured())
            if (restored) Panel(Palette.BlueBg) { Text("Resumed the incident from before the app was closed. Everything you did is still here.", fontSize = 15.sp) }

            if (!started) HomeContent(vm) else IncidentContent(vm, state, now, speaking, onOpenHelpers)
            VSpace(24)
        }
    }
}

/* ---------------- before START ---------------- */

@Composable
private fun HomeContent(vm: MainViewModel) {
    VSpace(20)
    Text("Someone needs help?", fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp)
    VSpace(8)
    Text(
        "I will guide you step by step, call for help, keep trying until someone confirms, and keep a record you can hand to the responders. " +
            "Everything works without internet.",
        fontSize = 17.sp, lineHeight = 24.sp, color = Palette.Ink,
    )
    VSpace(20)
    BigButton("START — get help for this person", Palette.Red, icon = Icons.Default.Call, subtitle = "I start calling your test contacts as soon as I know where you are") { vm.startIncident() }
    SectionLabel("How it works")
    Panel(Palette.GreyBg) {
        Step("1", "I show you one thing to do at a time, and say it out loud.")
        Step("2", "Tell me where you are (GPS, or name a nearby landmark).")
        Step("3", "As soon as I know where you are I call your test contacts in order (I say who I am calling first), and retry if nobody answers. “Call help” forces a call at any time.")
        Step("4", "After each call, tell me what happened. When help is confirmed, I keep you updated.")
        Step("5", "When responders arrive, I read them a summary of everything.")
    }
    SectionLabel("How to talk to me")
    Panel(Palette.GreyBg) {
        Text("Tap the microphone and speak right away, or type in the box. You can say things like:", fontSize = 15.sp)
        VSpace(6)
        Text("• “I'm near Jafet library”\n• “He is breathing but not responding”\n• “Nobody answered”\n• “They accepted, ten minutes”", fontSize = 15.sp, lineHeight = 22.sp)
    }
}

@Composable
private fun Step(n: String, text: String) {
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Surface(color = Palette.Red, shape = CircleShape) {
            Text(n, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

/* ---------------- during the incident ---------------- */

@Composable
private fun IncidentContent(vm: MainViewModel, state: IncidentState, now: Long, speaking: Boolean, onOpenHelpers: () -> Unit) {
    val config = vm.graph.config
    val card = vm.graph.config.cards.card(state.activeCardId ?: "")

    // 1. What is happening with the request for help.
    val sv = helpStatusView(state, now, config)
    VSpace(8)
    Panel(sv.bg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(sv.icon, null, Modifier.size(30.dp), tint = sv.color)
            Spacer(Modifier.width(10.dp))
            Text(sv.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = sv.color, lineHeight = 25.sp)
        }
        VSpace(6)
        Text(sv.detail, fontSize = 15.sp, lineHeight = 21.sp)
        VSpace(10)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoPill(Icons.Default.LocationOn, locationText(state), if (state.location.status.name == "UNKNOWN") Palette.Amber else Palette.Blue)
        }
        VSpace(6)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoPill(Icons.Default.Call, attemptsSummary(state, config.policy.retry.maxAttemptsTotal), Palette.Grey)
            state.timers.filter { !it.finished }.forEach { t ->
                InfoPill(Icons.Default.Timer, "${t.label}: ${fmtCountdown(secondsLeft(t.endsAt, now))}", Palette.Blue)
            }
        }
    }

    // 2. The one question the assistant is waiting for.
    state.pendingQuestion?.let { q -> VSpace(10); QuestionCard(vm, state, q.kind, q.text, q.options) }

    // 3. What to do now.
    if (card != null && state.phase != IncidentPhase.HANDED_OVER) {
        SectionLabel("What to do now")
        Panel(Palette.AmberBg) {
            Text(card.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
            VSpace(6)
            Text(cardBody(card.text), fontSize = 19.sp, lineHeight = 27.sp)
            if (isPlaceholder(card.text)) {
                VSpace(8)
                Text("Draft guidance — not medically reviewed", fontSize = 12.sp, color = Palette.Muted)
            }
            state.activeTask?.let { task ->
                VSpace(12)
                if (task.status == TaskStatus.DONE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✓ You marked this as done", fontWeight = FontWeight.SemiBold, color = Palette.Green, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.button(ButtonKind.NOT_DONE) }) { Text("Undo") }
                    }
                } else {
                    Text("Have you done this?", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    VSpace(6)
                    RowSpaced {
                        BigButton("Yes, done", Palette.Green, Modifier.weight(1f)) { vm.button(ButtonKind.DONE) }
                        BigOutlinedButton("Not yet", Palette.Amber, Modifier.weight(1f)) { vm.button(ButtonKind.NOT_DONE) }
                    }
                }
            }
        }
    }

    // 4. The assistant's last words.
    state.lastSpoken?.let { spoken ->
        VSpace(10)
        Surface(Modifier.fillMaxWidth(), color = Palette.GreyBg, shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = Palette.Grey)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Assistant said", fontSize = 12.sp, color = Palette.Muted)
                    Text(spoken, fontSize = 16.sp, lineHeight = 22.sp)
                }
                if (speaking) TextButton(onClick = { vm.stopTalking() }) { Text("Stop talking", fontWeight = FontWeight.Bold) }
                else TextButton(onClick = { vm.button(ButtonKind.REPEAT) }) { Text("Say again") }
            }
        }
    }

    // 5. Actions.
    if (state.phase == IncidentPhase.HANDED_OVER) {
        SectionLabel("Incident closed")
        Panel(Palette.GreenBg) {
            Text("Handover complete. The record is kept on this phone.", fontSize = 16.sp)
            VSpace(10)
            BigButton("Start a new incident", Palette.Grey) { vm.startIncident() }
        }
        return
    }

    SectionLabel("Get help")
    val next = vm.graph.policy.nextContact(state)
    val calling = state.activeCall != null
    BigButton(
        label = when {
            calling -> "Call in progress"
            state.helpStatus == HelpStatus.CONFIRMED -> "Call again"
            state.contactAttempts.isEmpty() -> "Call help now"
            else -> "Call the next contact now"
        },
        subtitle = when {
            calling -> "When it ends, tell me what happened above"
            state.helpStatus == HelpStatus.CONFIRMED -> "Help is already confirmed — only if needed"
            next != null -> "Will call: ${contactName(vm.graph.config, next.id)}"
            else -> "No contact available — check the test numbers in Settings"
        },
        color = Palette.Red, icon = Icons.Default.Call, enabled = !calling,
    ) { vm.button(ButtonKind.CALL_HELP) }
    if (state.retry != null && !state.retryCancelledByUser) {
        VSpace(8)
        BigOutlinedButton("Stop the automatic calls", Palette.Red, subtitle = "You can still press “Call help” yourself") { vm.button(ButtonKind.CANCEL) }
    }
    VSpace(8)
    BigButton("Something changed", Palette.Purple, subtitle = "The person got better or worse, or you had to move") { vm.button(ButtonKind.SOMETHING_CHANGED) }

    SectionLabel("Need more hands?")
    BigOutlinedButton("Get people nearby to help", Palette.Teal, subtitle = "Shows a code they scan — no internet needed") { onOpenHelpers() }

    SectionLabel("When the responders arrive")
    when (state.phase) {
        IncidentPhase.ACTIVE -> {
            BigOutlinedButton("Prepare the handover", Palette.Blue, subtitle = "I read out a summary you can give them") { vm.button(ButtonKind.PREPARE_HANDOVER) }
            VSpace(8)
            BigButton("The responder is here", Palette.Teal, subtitle = "I will read the handover to them now") { vm.button(ButtonKind.RESPONDER_ARRIVED) }
        }
        IncidentPhase.RESPONDER_ARRIVED -> {
            Panel(Palette.BlueBg) {
                Text("I am reading the handover.", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("You can say: “pause”, “continue”, “repeat”, “more detail”, or “correction: …”.", fontSize = 15.sp, lineHeight = 21.sp)
            }
            VSpace(8)
            BigButton("Handed over — I am done", Palette.Teal, subtitle = "Closes the incident. No more calls will be made.") { vm.button(ButtonKind.HANDED_OVER) }
        }
        IncidentPhase.HANDED_OVER -> Unit
    }
}

/** One outstanding question, with the answers as buttons where there is a fixed set. */
@Composable
private fun QuestionCard(vm: MainViewModel, state: IncidentState, kind: QuestionKind, text: String, options: List<String>) {
    Panel(Palette.BlueBg) {
        Text("I need an answer", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Palette.Blue, letterSpacing = 1.sp)
        VSpace(4)
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp)
        VSpace(10)
        when (kind) {
            QuestionKind.CALL_OUTCOME -> OutcomeButtons(vm)
            QuestionKind.PLACE_CLARIFY -> options.forEach { opt ->
                BigOutlinedButton(opt, Palette.Blue, Modifier.padding(bottom = 6.dp)) { vm.userSaid(opt) }
            }
            QuestionKind.LOCATION -> Hint("Use the microphone or the text box below. Example: “I'm at the main gate” or “next to Jafet library”.")
            QuestionKind.FREE_TEXT -> Hint(if (state.awaitingChangeDescription) "Describe the change below, e.g. “he stopped responding” or “she is awake now”." else "Answer below with the microphone or the text box.")
            QuestionKind.HANDOVER_CORRECTION -> Hint("Say what is wrong, e.g. “correction: she is seventy”.")
            QuestionKind.NONE -> Unit
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Muted)

/** After a call: four clear outcomes. ETA is optional and only used with “accepted”. */
@Composable
private fun OutcomeButtons(vm: MainViewModel) {
    var eta by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("Nobody answered", Palette.Grey, subtitle = "I will call the next contact in 30 seconds") { vm.callOutcome(AttemptResult.NO_ANSWER, null) }
        OutlinedTextField(
            eta, { eta = it.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Minutes until they arrive (if they told you)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        BigButton("They accepted — help is coming", Palette.Green, subtitle = if (eta.isBlank()) "Arrival time unknown" else "Arriving in about $eta min") {
            vm.callOutcome(AttemptResult.ACCEPTED, eta.toIntOrNull())
        }
        BigOutlinedButton("Someone answered, but did not confirm help", Palette.Amber) { vm.callOutcome(AttemptResult.REACHED_NOT_CONFIRMED, null) }
        BigOutlinedButton("I'm not sure what happened", Palette.Grey) { vm.callOutcome(AttemptResult.UNSURE, null) }
    }
}

/* ---------------- banners about set-up problems ---------------- */

@Composable
private fun SetupBanners(vm: MainViewModel, mode: AgentMode, modelPath: String, numbersConfigured: Boolean) {
    if (!numbersConfigured) {
        VSpace(8)
        Panel(Palette.RedBg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = Palette.Red)
                Spacer(Modifier.width(8.dp))
                Text("Test phone numbers are not set", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Red)
            }
            Text("“Call help” would dial placeholder numbers. Enter your own test phones in Settings first.", fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
    if (mode == AgentMode.LLM && !File(modelPath).exists()) {
        VSpace(8)
        Panel(Palette.AmberBg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = Palette.Amber)
                Spacer(Modifier.width(8.dp))
                Text("AI model not installed on this phone", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Amber)
            }
            Text("The assistant will only follow fixed rules until the model file is installed. Rule-based mode does the same job without it.", fontSize = 14.sp, lineHeight = 20.sp)
            VSpace(8)
            BigOutlinedButton("Switch to rule-based mode", Palette.Amber) { vm.setMode(AgentMode.BASELINE) }
        }
    }
}

/* ---------------- bottom talk bar ---------------- */

@Composable
private fun TalkBar(vm: MainViewModel, speech: SpeechInput.Status, state: IncidentState) {
    var typed by remember { mutableStateOf("") }
    val heard by vm.heard.collectAsState()
    val listening = speech is SpeechInput.Status.Listening
    val prompt = when {
        state.pendingQuestion?.kind == QuestionKind.LOCATION -> "Where are you? Name a nearby place"
        state.pendingQuestion?.kind == QuestionKind.FREE_TEXT -> "What changed?"
        state.phase == IncidentPhase.RESPONDER_ARRIVED -> "pause · repeat · more detail · correction: …"
        else -> "Tell me what you see, or answer my question"
    }
    Surface(color = Color.White, shadowElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                when (speech) {
                    is SpeechInput.Status.Listening -> if (heard.isBlank()) "Listening… speak now (English). It sends by itself when you stop talking."
                        else "Heard: “$heard” — sends when you stop, or tap ■ to send now"
                    is SpeechInput.Status.Unavailable -> "Voice input is not available offline on this phone — type instead"
                    is SpeechInput.Status.Error -> "I heard nothing. Tap the microphone, speak in English close to the phone, or type instead."
                    else -> prompt
                },
                fontSize = 13.sp, color = if (listening) Palette.Red else Palette.Muted,
            )
            VSpace(4)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(
                    onClick = { if (listening) vm.speech.stop() else vm.startListening() },
                    modifier = Modifier.size(60.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (listening) Palette.Red else Palette.Blue),
                ) { Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, if (listening) "Stop" else "Speak", Modifier.size(30.dp)) }
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    typed, { typed = it }, Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("…or type here") }, shape = RoundedCornerShape(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                FilledIconButton(
                    onClick = { if (typed.isNotBlank()) { vm.userSaid(typed); typed = "" } },
                    enabled = typed.isNotBlank(),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Red),
                ) { Icon(Icons.Default.Send, "Send") }
            }
        }
    }
}
