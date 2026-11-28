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
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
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
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.text.style.TextAlign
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
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.platform.SpeechInput
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Section 7: one main screen. Top: where we are in four plain steps and what is happening now.
 * Middle: the conversation. Bottom: the answer to the open question, two big buttons (Call help,
 * First aid), and the talk bar. Everything else is behind "More".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, onOpenSettings: () -> Unit, onOpenDebug: () -> Unit, onOpenHelpers: () -> Unit, onOpenGuide: (String) -> Unit) {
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
                            Surface(color = Palette.Red, shape = CircleShape, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Default.LocalHospital, null, tint = Color.White, modifier = Modifier.padding(7.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Text("Help Agent", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                        if (BuildConfig.DEBUG_DRAWER) IconButton(onClick = onOpenDebug) { Icon(Icons.Default.BugReport, "Debug") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                )
                if (started) StepHeader(vm, state, now)
                HorizontalDivider(color = Palette.GreyBg)
            }
        },
        bottomBar = { if (started) BottomArea(vm, state, onOpenHelpers, onOpenGuide) },
        containerColor = Color.White,
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            if (started) Conversation(vm, state, onOpenGuide)
            else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                HomeContent(vm, settings.agentMode, settings.modelPath, settings.chatModelPath, onOpenSettings)
                VSpace(24)
            }
        }
    }
}

/* ---------------- before START ---------------- */

@Composable
private fun HomeContent(vm: MainViewModel, mode: AgentMode, modelPath: String, chatModelPath: String, onOpenSettings: () -> Unit) {
    VSpace(24)
    Text("Someone needs help?", fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp)
    VSpace(8)
    Text("Press start. I will ask what happened, call for help, and stay with you until it arrives.", fontSize = 18.sp, lineHeight = 26.sp, color = Palette.Muted)
    VSpace(24)
    BigButton("START", Palette.Red, icon = Icons.Default.Call, subtitle = "Nobody is called until you tell me what happened") { vm.startIncident() }
    VSpace(24)
    HowStep("1", "Tell me what happened", "Speak or type, in your own words.")
    HowStep("2", "I call for help", "I try your contacts one by one and call again if nobody answers.")
    HowStep("3", "I guide you", "Tap First aid for clear steps while you wait.")
    HowStep("4", "I brief the responders", "When they arrive, I read them a summary.")

    // Things that would stop the app working when it matters; shown only when they apply.
    if (!vm.testNumbersConfigured()) {
        VSpace(16)
        Panel(Palette.RedBg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = Palette.Red); Spacer(Modifier.width(8.dp))
                Text("Set up who to call first", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Red)
            }
            Text("No phone numbers are set yet, so calls would not reach anyone.", fontSize = 14.sp, lineHeight = 20.sp)
            TextButton(onClick = onOpenSettings) { Text("Open Settings") }
        }
    }
    if (mode == AgentMode.LLM && !File(modelPath).exists() && !File(chatModelPath).exists()) {
        VSpace(12)
        Panel(Palette.GreyBg) {
            Text("The optional AI model is not installed. Everything still works; the app just won't suggest a topic for unusual sentences or look at photos.", fontSize = 13.sp, lineHeight = 19.sp, color = Palette.Muted)
        }
    }
    VSpace(16)
    Text("Demo for a university course. The first-aid steps are standard basic guidance but have not been reviewed by a medical professional.", fontSize = 12.sp, lineHeight = 17.sp, color = Palette.Muted)
}

@Composable
private fun HowStep(n: String, title: String, text: String) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Surface(color = Palette.GreyBg, shape = CircleShape, modifier = Modifier.size(36.dp)) {
            Box(contentAlignment = Alignment.Center) { Text(n, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Ink) }
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.Muted)
        }
    }
}

/* ---------------- header: four steps and what is happening now ---------------- */

private fun currentStep(s: IncidentState): Int = when {
    s.phase == IncidentPhase.HANDED_OVER -> 5
    !s.described -> 1
    s.location.status == LocationStatus.UNKNOWN || s.location.status == LocationStatus.AMBIGUOUS -> if (s.contactAttempts.isEmpty()) 2 else 3
    s.helpStatus != HelpStatus.CONFIRMED -> 3
    else -> 4
}

@Composable
private fun StepHeader(vm: MainViewModel, state: IncidentState, now: Long) {
    val config = vm.graph.config
    val step = currentStep(state)
    var expanded by remember { mutableStateOf(false) }
    val sv = helpStatusView(state, now, config)
    Column(Modifier.fillMaxWidth().background(Color.White).clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf("Explain", "Location", "Call", "Help coming").forEachIndexed { i, label ->
                val n = i + 1
                val done = step > n
                val active = step == n
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(color = if (done) Palette.Green else if (active) Palette.Red else Palette.GreyBg, shape = CircleShape, modifier = Modifier.size(26.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            if (done) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            else Text("$n", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (active) Color.White else Palette.Muted)
                        }
                    }
                    Text(label, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, color = if (active) Palette.Ink else Palette.Muted, textAlign = TextAlign.Center)
                }
            }
        }
        VSpace(8)
        // One plain sentence: what is happening right now.
        val (title, color) = when {
            state.phase == IncidentPhase.HANDED_OVER -> "Handed over to the responders" to Palette.Grey
            !state.described -> "Tell me what happened. I'll call as soon as you do." to Palette.Ink
            else -> sv.title to sv.color
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = color, lineHeight = 21.sp, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Details", tint = Palette.Muted)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 6.dp)) {
                if (state.described) Text(sv.detail, fontSize = 14.sp, lineHeight = 20.sp)
                VSpace(6)
                InfoPill(Icons.Default.LocationOn, locationText(state), Palette.Blue)
                state.timers.filter { !it.finished }.forEach { t -> VSpace(4); InfoPill(Icons.Default.Timer, "${t.label}: ${fmtCountdown(secondsLeft(t.endsAt, now))}", Palette.Blue) }
                VSpace(8)
                Text("CALLS (${state.contactAttempts.size} of ${config.policy.retry.maxAttemptsTotal})", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
                if (state.contactAttempts.isEmpty()) Text("None yet.", fontSize = 14.sp)
                val fmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
                state.contactAttempts.forEach { a -> Text("${fmt.format(a.startedAt)}  ${StatusAnswers.describe(a, config)}", fontSize = 14.sp, lineHeight = 20.sp) }
            }
        }
    }
}

/* ---------------- bottom: the open question, two big buttons, the talk bar ---------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BottomArea(vm: MainViewModel, state: IncidentState, onOpenHelpers: () -> Unit, onOpenGuide: (String) -> Unit) {
    var showFirstAid by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    Surface(color = Color.White, shadowElevation = 10.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
            if (state.phase == IncidentPhase.HANDED_OVER) {
                Column(Modifier.padding(12.dp)) {
                    Text("This incident is closed. The record is kept on this phone.", fontSize = 14.sp, color = Palette.Muted)
                    VSpace(8)
                    BigButton("Start a new incident", Palette.Red) { vm.startIncident() }
                }
            } else {
                state.pendingQuestion?.let { q -> QuickReplies(vm, state, q.kind, q.options) }
                val calling = state.activeCall != null
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        { vm.button(ButtonKind.CALL_HELP) }, Modifier.weight(1.25f).height(58.dp), enabled = !calling, shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Red, disabledContainerColor = Palette.Red.copy(alpha = 0.4f)),
                    ) {
                        Icon(Icons.Default.Call, null, Modifier.size(22.dp)); Spacer(Modifier.width(8.dp))
                        Text(when { calling -> "Calling…"; state.helpStatus == HelpStatus.CONFIRMED -> "Call again"; else -> "Call help now" }, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Button({ showFirstAid = true }, Modifier.weight(1f).height(58.dp), shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Teal)) {
                        Icon(Icons.Default.MedicalServices, null, Modifier.size(22.dp)); Spacer(Modifier.width(8.dp))
                        Text("First aid", fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
                TalkBar(vm, state) { showMore = true }
            }
        }
    }
    if (showFirstAid) ModalBottomSheet(onDismissRequest = { showFirstAid = false }, containerColor = Color.White) {
        FirstAidSheet(vm, onOpenGuide) { showFirstAid = false }
    }
    if (showMore) ModalBottomSheet(onDismissRequest = { showMore = false }, containerColor = Color.White) {
        MoreSheet(vm, state, onOpenHelpers) { showMore = false }
    }
}

/** Every fixed guidance topic as one big button. Tapping one opens its illustrated steps. */
@Composable
private fun FirstAidSheet(vm: MainViewModel, onOpenGuide: (String) -> Unit, close: () -> Unit) {
    val topics = vm.graph.config.cards.guidance
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        Text("What do you need help with?", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Tap one and I'll show you what to do, step by step.", fontSize = 15.sp, color = Palette.Muted)
        VSpace(12)
        topics.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { t ->
                    Button(
                        { close(); onOpenGuide(t.id) }, Modifier.weight(1f).height(64.dp), shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (t.urgent) Palette.Red else Palette.GreyBg, contentColor = if (t.urgent) Color.White else Palette.Ink),
                    ) { Text(t.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, lineHeight = 19.sp) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Text("Standard basic first-aid steps. Not reviewed by a medical professional.", fontSize = 12.sp, color = Palette.Muted, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Less frequent actions, each with a line saying what it does. */
@Composable
private fun MoreSheet(vm: MainViewModel, state: IncidentState, onOpenHelpers: () -> Unit, close: () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("More", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        BigOutlinedButton("Something changed", Palette.Purple, subtitle = "The person got better or worse, or you had to move") { vm.button(ButtonKind.SOMETHING_CHANGED); close() }
        when (state.phase) {
            IncidentPhase.ACTIVE -> {
                BigOutlinedButton("The responders are here", Palette.Teal, subtitle = "I read them a summary of everything") { vm.button(ButtonKind.RESPONDER_ARRIVED); close() }
                BigOutlinedButton("Read me the summary", Palette.Blue, subtitle = "Hear what I will tell the responders") { vm.button(ButtonKind.PREPARE_HANDOVER); close() }
            }
            IncidentPhase.RESPONDER_ARRIVED -> BigButton("Handed over — finish", Palette.Teal, subtitle = "Closes the incident. No more calls are made.") { vm.button(ButtonKind.HANDED_OVER); close() }
            IncidentPhase.HANDED_OVER -> Unit
        }
        BigOutlinedButton("Get people nearby to help", Palette.Grey, subtitle = "They scan a code and I text each one a task") { onOpenHelpers(); close() }
        if (state.retry != null && !state.retryCancelledByUser) BigOutlinedButton("Stop calling automatically", Palette.Red, subtitle = "You can still press Call help yourself") { vm.button(ButtonKind.CANCEL); close() }
        BigOutlinedButton("Say that again", Palette.Grey, subtitle = "Repeats the last thing I said") { vm.button(ButtonKind.REPEAT); close() }
    }
}

/** Answers to the open question as buttons, so the user never has to work out what to type. */
@Composable
private fun QuickReplies(vm: MainViewModel, state: IncidentState, kind: QuestionKind, options: List<String>) {
    @Composable fun strip(label: String, content: @Composable () -> Unit) {
        Column(Modifier.fillMaxWidth().background(Palette.BlueBg).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.Blue)
            content()
        }
    }
    @Composable fun chips(items: List<Pair<String, () -> Unit>>) = Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (label, action) -> SmallButton(label, Palette.Blue, filled = false) { action() } }
    }
    when (kind) {
        QuestionKind.DESCRIBE -> strip("Tell me what happened — speak, type, or tap one") {
            chips(listOf("Someone collapsed", "Someone is bleeding", "Someone is not breathing", "Someone fell", "Someone is choking", "Someone got burned").map { it to { vm.userSaid(it) } })
        }
        QuestionKind.LOCATION -> strip("Where are you? Say or type a place nearby") {}
        QuestionKind.PLACE_CLARIFY -> strip("Which one?") { chips(options.map { it to { vm.userSaid(it) } }) }
        QuestionKind.TOPIC_CONFIRM -> strip("Is that what you need?") { chips(listOf("Yes" to { vm.userSaid("yes") }, "No" to { vm.userSaid("no") })) }
        QuestionKind.FREE_TEXT -> strip("What changed? Say or type it") {}
        QuestionKind.CALL_OUTCOME -> {
            var eta by remember { mutableStateOf("") }
            // The phone already knows the call was answered: "nobody answered" is no longer an option.
            val answeredKnown = state.activeCall?.answered == true
            strip(if (answeredKnown) "Did they say help is coming?" else "What happened on the call?") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        eta, { eta = it.filter(Char::isDigit).take(3) }, Modifier.width(118.dp), singleLine = true,
                        label = { Text("In minutes", fontSize = 12.sp) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button({ vm.callOutcome(AttemptResult.ACCEPTED, eta.toIntOrNull()) }, Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Green)) {
                        Text("Yes, help is coming", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
                chips(buildList {
                    if (!answeredKnown) add("Nobody answered" to { vm.callOutcome(AttemptResult.NO_ANSWER, null) })
                    add("They answered, but no help promised" to { vm.callOutcome(AttemptResult.REACHED_NOT_CONFIRMED, null) })
                    add("I'm not sure" to { vm.callOutcome(AttemptResult.UNSURE, null) })
                })
            }
        }
        else -> Unit
    }
}

@Composable
private fun TalkBar(vm: MainViewModel, state: IncidentState, onMore: () -> Unit) {
    val speech by vm.speechStatus.collectAsState()
    var typed by remember { mutableStateOf("") }
    val listening = speech is SpeechInput.Status.Listening
    var photoFile by remember { mutableStateOf<File?>(null) }
    val camera = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { taken ->
        if (taken) photoFile?.let(vm::sendPhoto)
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val hint = when {
        listening -> "Listening… it sends when you stop"
        speech is SpeechInput.Status.Unavailable -> "Voice not available — type here"
        speech is SpeechInput.Status.Error -> "Didn't hear you — try again or type"
        state.pendingQuestion?.kind == QuestionKind.DESCRIBE -> "What happened?"
        state.pendingQuestion?.kind == QuestionKind.LOCATION -> "Where are you?"
        state.pendingQuestion?.kind == QuestionKind.FREE_TEXT -> "What changed?"
        else -> "Type a message"
    }
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onMore, Modifier.size(44.dp)) { Icon(Icons.Default.MoreHoriz, "More actions", Modifier.size(28.dp), tint = Palette.Grey) }
        // Photos need the larger model; the button is hidden when it is not installed.
        if (vm.canSendPhotos) IconButton({
            val f = vm.newPhotoFile(); photoFile = f
            runCatching { camera.launch(androidx.core.content.FileProvider.getUriForFile(context, "edu.aub.helpagent.files", f)) }
        }, Modifier.size(44.dp)) { Icon(Icons.Default.PhotoCamera, "Send a photo", Modifier.size(26.dp), tint = Palette.Grey) }
        OutlinedTextField(
            typed, { typed = it }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text(hint, fontSize = 15.sp, maxLines = 1, color = if (listening) Palette.Red else Palette.Muted) }, shape = RoundedCornerShape(26.dp),
        )
        Spacer(Modifier.width(8.dp))
        if (typed.isNotBlank()) {
            FilledIconButton({ vm.userSaid(typed); typed = "" }, Modifier.size(56.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Blue)) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send", Modifier.size(26.dp))
            }
        } else {
            FilledIconButton(
                { if (listening) vm.speech.stop() else vm.startListening() }, Modifier.size(56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (listening) Palette.Red else Palette.Blue),
            ) { Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, if (listening) "Stop" else "Speak", Modifier.size(30.dp)) }
        }
    }
}
