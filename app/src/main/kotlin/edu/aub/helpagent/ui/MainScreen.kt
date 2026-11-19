package edu.aub.helpagent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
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
import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.data.AgentMode
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.platform.SpeechInput
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Section 7: one main screen, laid out as a conversation. Top: what is happening with the request
 * for help and the current step. Middle: the transcript. Bottom: answers to the open question,
 * the main actions, and the talk bar (mic + typed fallback).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, onOpenSettings: () -> Unit, onOpenDebug: () -> Unit, onOpenHelpers: () -> Unit) {
    val state by vm.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val now by vm.now.collectAsState()
    val started = state.journal.isNotEmpty()

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(color = Palette.Red, shape = CircleShape, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.LocalHospital, null, tint = Color.White, modifier = Modifier.padding(7.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Help Agent", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                                Text(if (settings.agentMode == AgentMode.LLM) "AI assistant · works offline" else "Rule-based · works offline", fontSize = 12.sp, color = Palette.Muted)
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                        if (BuildConfig.DEBUG_DRAWER) IconButton(onClick = onOpenDebug) { Icon(Icons.Default.BugReport, "Debug") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                )
                if (started) StatusHeader(vm, state, now)
                HorizontalDivider(color = Palette.GreyBg)
            }
        },
        bottomBar = { if (started) BottomArea(vm, state, onOpenHelpers) },
        containerColor = Color.White,
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            if (started) Conversation(vm, state)
            else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                SetupBanners(vm, settings.agentMode, settings.modelPath, vm.testNumbersConfigured(), onOpenSettings)
                HomeContent(vm)
                VSpace(24)
            }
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
        "Talk to me like in a chat. I guide you step by step, call for help, keep trying until someone confirms, " +
            "and keep a record you can hand to the responders. Everything works without internet.",
        fontSize = 17.sp, lineHeight = 24.sp,
    )
    VSpace(20)
    BigButton("START — get help for this person", Palette.Red, icon = Icons.Default.Call, subtitle = "I start calling your test contacts as soon as I know where you are") { vm.startIncident() }
    SectionLabel("Things you can say")
    Panel(Palette.GreyBg) {
        listOf("“We are at Jafet library”", "“He is breathing but not responding”", "“Did anyone answer?”", "“How long will it take?”").forEach {
            Text(it, fontSize = 16.sp, lineHeight = 26.sp)
        }
    }
}

@Composable
private fun SetupBanners(vm: MainViewModel, mode: AgentMode, modelPath: String, numbersConfigured: Boolean, onOpenSettings: () -> Unit) {
    if (!numbersConfigured) {
        VSpace(8)
        Panel(Palette.RedBg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = Palette.Red); Spacer(Modifier.width(8.dp))
                Text("Test phone numbers are not set", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Red)
            }
            Text("“Call help” would dial placeholder numbers. Enter your own test phones first.", fontSize = 14.sp, lineHeight = 20.sp)
            TextButton(onClick = onOpenSettings) { Text("Open Settings") }
        }
    }
    if (mode == AgentMode.LLM && !File(modelPath).exists()) {
        VSpace(8)
        Panel(Palette.AmberBg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = Palette.Amber); Spacer(Modifier.width(8.dp))
                Text("AI model not installed on this phone", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Amber)
            }
            Text("Rule-based mode does the same job without it.", fontSize = 14.sp, lineHeight = 20.sp)
            TextButton(onClick = { vm.setMode(AgentMode.BASELINE) }) { Text("Switch to rule-based mode") }
        }
    }
}

/* ---------------- pinned status ---------------- */

/** Coloured strip under the title: help status (tap for call details) and the current step. */
@Composable
private fun StatusHeader(vm: MainViewModel, state: IncidentState, now: Long) {
    val config = vm.graph.config
    val sv = helpStatusView(state, now, config)
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(sv.bg).clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(sv.icon, null, Modifier.size(24.dp), tint = sv.color)
            Spacer(Modifier.width(10.dp))
            Text(sv.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = sv.color, lineHeight = 21.sp, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details", tint = sv.color)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 8.dp)) {
                Text(sv.detail, fontSize = 14.sp, lineHeight = 20.sp)
                VSpace(8)
                InfoPill(Icons.Default.LocationOn, locationText(state), Palette.Blue)
                state.timers.filter { !it.finished }.forEach { t -> VSpace(4); InfoPill(Icons.Default.Timer, "${t.label}: ${fmtCountdown(secondsLeft(t.endsAt, now))}", Palette.Blue) }
                VSpace(8)
                Text("CALLS (${state.contactAttempts.size} of ${config.policy.retry.maxAttemptsTotal})", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
                if (state.contactAttempts.isEmpty()) Text("None yet.", fontSize = 14.sp)
                val fmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
                state.contactAttempts.forEach { a -> Text("${fmt.format(a.startedAt)}  ${StatusAnswers.describe(a, config)}", fontSize = 14.sp, lineHeight = 20.sp) }
            }
        }
        // The current step and its confirmation stay in reach even when the card has scrolled away.
        val task = state.activeTask
        val card = config.cards.card(state.activeCardId ?: "")
        if (card != null && task != null && state.phase != IncidentPhase.HANDED_OVER) {
            VSpace(8)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("NOW", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
                    Text(card.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                if (task.status == TaskStatus.DONE) Text("✓ Done", color = Palette.Green, fontWeight = FontWeight.Bold)
                else {
                    SmallButton("Done", Palette.Green, filled = true) { vm.button(ButtonKind.DONE) }
                    Spacer(Modifier.width(6.dp))
                    SmallButton("Not yet", Palette.Grey, filled = false) { vm.button(ButtonKind.NOT_DONE) }
                }
            }
        }
    }
}

/* ---------------- bottom: answers, actions, talk bar ---------------- */

@Composable
private fun BottomArea(vm: MainViewModel, state: IncidentState, onOpenHelpers: () -> Unit) {
    Surface(color = Color.White, shadowElevation = 10.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
            if (state.phase == IncidentPhase.HANDED_OVER) {
                Column(Modifier.padding(12.dp)) {
                    Text("Incident closed. The record is kept on this phone.", fontSize = 14.sp, color = Palette.Muted)
                    VSpace(8)
                    BigButton("Start a new incident", Palette.Red) { vm.startIncident() }
                }
            } else {
                state.pendingQuestion?.let { q -> QuickReplies(vm, state, q.kind, q.options) }
                ActionRow(vm, state, onOpenHelpers)
                TalkBar(vm, state)
            }
        }
    }
}

/** Answers to the open question as buttons, so nothing has to be typed after a call. */
@Composable
private fun QuickReplies(vm: MainViewModel, state: IncidentState, kind: QuestionKind, options: List<String>) {
    when (kind) {
        QuestionKind.CALL_OUTCOME -> {
            var eta by remember { mutableStateOf("") }
            // The phone already knows the call was answered: "nobody answered" is no longer an option.
            val answeredKnown = state.activeCall?.answered == true
            Column(Modifier.fillMaxWidth().background(Palette.BlueBg).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (answeredKnown) "Did they confirm help is coming?" else "How did the call go?", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.Blue)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        eta, { eta = it.filter(Char::isDigit).take(3) }, Modifier.width(110.dp), singleLine = true,
                        label = { Text("Minutes", fontSize = 12.sp) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button({ vm.callOutcome(AttemptResult.ACCEPTED, eta.toIntOrNull()) }, Modifier.weight(1f), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Green)) {
                        Text("Accepted — help is coming", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!answeredKnown) SmallButton("Nobody answered", Palette.Grey, filled = true) { vm.callOutcome(AttemptResult.NO_ANSWER, null) }
                    SmallButton("Answered, not confirmed", Palette.Amber, filled = false) { vm.callOutcome(AttemptResult.REACHED_NOT_CONFIRMED, null) }
                    SmallButton("Not sure", Palette.Grey, filled = false) { vm.callOutcome(AttemptResult.UNSURE, null) }
                }
            }
        }
        QuestionKind.PLACE_CLARIFY -> Row(
            Modifier.fillMaxWidth().background(Palette.BlueBg).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { options.forEach { opt -> SmallButton(opt, Palette.Blue, filled = false) { vm.userSaid(opt) } } }
        else -> Unit
    }
}

@Composable
private fun ActionRow(vm: MainViewModel, state: IncidentState, onOpenHelpers: () -> Unit) {
    val calling = state.activeCall != null
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallButton(
            when { calling -> "Calling…"; state.helpStatus == HelpStatus.CONFIRMED -> "Call again"; else -> "Call help" },
            Palette.Red, filled = true, icon = Icons.Default.Call, enabled = !calling,
        ) { vm.button(ButtonKind.CALL_HELP) }
        if (state.retry != null && !state.retryCancelledByUser) SmallButton("Stop auto-calls", Palette.Red, filled = false) { vm.button(ButtonKind.CANCEL) }
        SmallButton("Something changed", Palette.Purple, filled = false) { vm.button(ButtonKind.SOMETHING_CHANGED) }
        when (state.phase) {
            IncidentPhase.ACTIVE -> {
                SmallButton("Responder is here", Palette.Teal, filled = false) { vm.button(ButtonKind.RESPONDER_ARRIVED) }
                SmallButton("Read handover", Palette.Blue, filled = false) { vm.button(ButtonKind.PREPARE_HANDOVER) }
            }
            IncidentPhase.RESPONDER_ARRIVED -> SmallButton("Handed over — done", Palette.Teal, filled = true) { vm.button(ButtonKind.HANDED_OVER) }
            IncidentPhase.HANDED_OVER -> Unit
        }
        SmallButton("Get helpers", Palette.Grey, filled = false) { onOpenHelpers() }
    }
}

@Composable
private fun TalkBar(vm: MainViewModel, state: IncidentState) {
    val speech by vm.speechStatus.collectAsState()
    var typed by remember { mutableStateOf("") }
    val listening = speech is SpeechInput.Status.Listening
    var photoFile by remember { mutableStateOf<File?>(null) }
    val camera = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { taken ->
        if (taken) photoFile?.let(vm::sendPhoto)
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val hint = when {
        listening -> "Listening — it sends when you stop talking"
        speech is SpeechInput.Status.Unavailable -> "Voice not available offline — type instead"
        speech is SpeechInput.Status.Error -> "Heard nothing. Speak English, close to the phone"
        state.pendingQuestion?.kind == QuestionKind.LOCATION -> "Where are you? Name a nearby place"
        state.pendingQuestion?.kind == QuestionKind.FREE_TEXT -> "What changed?"
        state.phase == IncidentPhase.RESPONDER_ARRIVED -> "pause · repeat · more detail · correction: …"
        else -> "Message"
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // Photos need the larger model; the button is hidden when only the small one is installed.
        if (vm.canSendPhotos) {
            IconButton({
                val f = vm.newPhotoFile(); photoFile = f
                runCatching { camera.launch(androidx.core.content.FileProvider.getUriForFile(context, "edu.aub.helpagent.files", f)) }
            }, Modifier.size(48.dp)) { Icon(Icons.Default.PhotoCamera, "Send a photo", Modifier.size(28.dp), tint = Palette.Blue) }
            Spacer(Modifier.width(4.dp))
        }
        OutlinedTextField(
            typed, { typed = it }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text(hint, fontSize = 14.sp, maxLines = 1, color = if (listening) Palette.Red else Palette.Muted) }, shape = RoundedCornerShape(26.dp),
        )
        Spacer(Modifier.width(8.dp))
        if (typed.isNotBlank()) {
            FilledIconButton({ vm.userSaid(typed); typed = "" }, Modifier.size(54.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Blue)) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send", Modifier.size(26.dp))
            }
        } else {
            FilledIconButton(
                { if (listening) vm.speech.stop() else vm.startListening() }, Modifier.size(54.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (listening) Palette.Red else Palette.Blue),
            ) { Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, if (listening) "Stop" else "Speak", Modifier.size(28.dp)) }
        }
    }
}
