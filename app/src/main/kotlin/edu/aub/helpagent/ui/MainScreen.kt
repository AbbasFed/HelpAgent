package edu.aub.helpagent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import edu.aub.helpagent.core.agent.StatusAnswers
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.platform.SpeechInput
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

private enum class IncidentSheet { FIRST_AID, ACTIONS, DETAILS, HANDOVER }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    vm: MainViewModel,
    onOpenSettings: () -> Unit,
    onOpenHelpers: () -> Unit,
    onOpenGuide: (String) -> Unit,
    onOpenChat: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenAnimations: (fromIncident: Boolean) -> Unit,
) {
    val state by vm.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val now by vm.now.collectAsState()
    val hasContacts = remember(settings) { vm.testNumbersConfigured() }
    val capturePhoto = rememberPhotoAction(vm)
    val openIncident = state.hasStarted && !state.phase.isClosed
    var sheet by rememberSaveable { mutableStateOf<IncidentSheet?>(null) }
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    var confirmNew by rememberSaveable { mutableStateOf(false) }

    if (confirmEnd && openIncident) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            title = { Text("End this incident?") },
            text = { Text("This stops retries and timers. You can still review the incident record.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    vm.button(ButtonKind.END_INCIDENT)
                }) { Text("End incident", color = Palette.Red) }
            },
            dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text("Keep open") } },
        )
    }
    if (confirmNew && state.phase.isClosed) {
        AlertDialog(
            onDismissRequest = { confirmNew = false },
            title = { Text("Start a new incident?") },
            text = { Text("A new incident replaces the saved record for this one.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmNew = false
                    vm.startIncident()
                }) { Text("Start new incident") }
            },
            dismissButton = { TextButton(onClick = { confirmNew = false }) { Text("Keep record") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(color = Palette.Red, shape = CircleShape, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.LocalHospital, null, tint = Color.White, modifier = Modifier.padding(5.dp))
                        }
                        Text("Help Agent", fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 1)
                    }
                },
                actions = {
                    if (state.hasStarted) {
                        TextButton(onClick = { sheet = IncidentSheet.ACTIONS }) { Text("More", color = Palette.Ink) }
                        if (openIncident) {
                            TextButton(onClick = { confirmEnd = true }) { Text("End incident", color = Palette.Red) }
                        }
                    }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
            )
        },
        bottomBar = {
            if (state.hasStarted) {
                IncidentControls(vm, state, onFirstAid = { sheet = IncidentSheet.FIRST_AID }, onStartNew = { confirmNew = true })
            }
        },
        containerColor = Palette.GreyBg,
    ) { insets ->
        Surface(Modifier.fillMaxSize().padding(insets), color = Palette.GreyBg) {
            if (state.hasStarted) {
                Dashboard(vm, state, now, onOpenHelpers, onOpenChat)
            } else {
                HomeContent(vm, hasContacts, onOpenSettings, onOpenMap) { sheet = IncidentSheet.FIRST_AID }
            }
        }
    }

    val currentSheet = sheet
    if (currentSheet != null) {
        ModalBottomSheet(
            onDismissRequest = { sheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color.White,
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp),
            ) {
                when (currentSheet) {
                    IncidentSheet.FIRST_AID -> {
                        SheetTitle("First aid")
                        SheetAction("Browse animations") { sheet = null; onOpenAnimations(openIncident) }
                        vm.graph.config.cards.guidance.sortedByDescending { it.urgent }.forEach { topic ->
                            SheetAction(topic.title) { sheet = null; onOpenGuide(topic.id) }
                        }
                    }
                    IncidentSheet.ACTIONS -> {
                        SheetTitle("Incident actions")
                        if (openIncident) {
                            SheetAction("Something changed") { sheet = null; vm.button(ButtonKind.SOMETHING_CHANGED) }
                            if (state.phase == IncidentPhase.ACTIVE && state.helpStatus != HelpStatus.CONFIRMED) {
                                SheetAction("Responders are here") { sheet = null; vm.button(ButtonKind.RESPONDER_ARRIVED) }
                            }
                            SheetAction("Get someone nearby to help") { sheet = null; onOpenHelpers() }
                            SheetAction("Repeat the last message") { sheet = null; vm.button(ButtonKind.REPEAT) }
                            if (vm.canSendPhotos) SheetAction("Take a photo") { sheet = null; capturePhoto() }
                        }
                        SheetAction("Handover summary") { sheet = IncidentSheet.HANDOVER }
                        if (state.phase.isClosed) SheetAction("First aid") { sheet = IncidentSheet.FIRST_AID }
                        SheetAction("Conversation") { sheet = null; onOpenChat() }
                        SheetAction("Call history and timers") { sheet = IncidentSheet.DETAILS }
                        SheetAction("Open location map") { sheet = null; onOpenMap() }
                    }
                    IncidentSheet.HANDOVER -> {
                        SheetTitle("Handover summary")
                        val config = vm.graph.config
                        val report = remember(state, config, now) { HandoverBuilder(config).build(state, now) }
                        if (openIncident) {
                            TextButton(onClick = { vm.button(ButtonKind.PREPARE_HANDOVER) }) { Text("Read aloud") }
                            TextButton(onClick = vm::stopTalking) { Text("Stop audio") }
                        }
                        report.sections.forEach { section ->
                            Text(
                                section.title,
                                Modifier.padding(top = 12.dp, bottom = 4.dp),
                                fontWeight = FontWeight.SemiBold,
                            )
                            section.lines.forEach { line ->
                                Text(line, Modifier.padding(bottom = 4.dp), lineHeight = 22.sp)
                            }
                        }
                        TextButton(onClick = { sheet = IncidentSheet.ACTIONS }) { Text("Back to actions") }
                    }
                    IncidentSheet.DETAILS -> {
                        SheetTitle("Call history and timers")
                        IncidentDetails(vm, state, now)
                        TextButton(onClick = { sheet = IncidentSheet.ACTIONS }) { Text("Back to actions") }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeContent(vm: MainViewModel, hasContacts: Boolean, onOpenSettings: () -> Unit, onOpenMap: () -> Unit, onOpenFirstAid: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Someone needs help?", color = Palette.Ink, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
        Text("Help Agent calls for help at once, then asks what happened. Your location is ready to read to them.", color = Palette.Muted, fontSize = 16.sp, lineHeight = 22.sp)
        // Call-first workflow: calling is the default; finding the place is the second choice.
        BigButton("Call for help now", Palette.Red, icon = Icons.Default.Call) { vm.startIncident() }
        OutlinedButton(
            onClick = { vm.startIncident(findLocation = true); onOpenMap() },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text("Help me find where I am", color = Palette.Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        val here by vm.graph.here.collectAsState()
        LocationCardView(here)
        OutlinedButton(
            onClick = onOpenFirstAid,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text("Browse first aid", color = Palette.Teal, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }

        if (!hasContacts) {
            Surface(shape = RoundedCornerShape(14.dp), color = Color.White) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Text("Set a test contact before calling.", color = Palette.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 10.dp))
                    TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Text("Add a test contact")
                    }
                }
            }
        }

        Text("University course demo. The first-aid guidance has not been medically reviewed.",
            fontSize = 12.sp, lineHeight = 17.sp, color = Palette.Muted)
    }
}

@Composable
private fun SheetTitle(title: String) {
    Text(title, color = Palette.Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
private fun SheetAction(label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp, color = Palette.Ink)
        Icon(Icons.Default.ChevronRight, null, tint = Palette.Muted)
    }
    HorizontalDivider(color = Palette.GreyBg)
}

@Composable
private fun IncidentDetails(vm: MainViewModel, state: IncidentState, now: Long) {
    val config = vm.graph.config
    val formatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(locationText(state), fontSize = 14.sp, color = Palette.Muted)
        Text("Calls · ${state.contactAttempts.size}", fontWeight = FontWeight.SemiBold)
        if (state.contactAttempts.isEmpty()) Text("No calls yet.", fontSize = 14.sp)
        state.contactAttempts.forEach { attempt ->
            Text("${formatter.format(attempt.startedAt)}  ${StatusAnswers.describe(attempt, config)}", fontSize = 14.sp, lineHeight = 20.sp)
        }
        val timers = state.timers.filterNot { it.finished }
        if (timers.isNotEmpty()) Text("Active timers", fontWeight = FontWeight.SemiBold)
        timers.forEach { timer ->
            Text("${timer.label} · ${fmtCountdown(secondsLeft(timer.endsAt, now))}", fontSize = 14.sp)
        }
    }
}

@Composable
private fun IncidentControls(vm: MainViewModel, state: IncidentState, onFirstAid: () -> Unit, onStartNew: () -> Unit) {
    Surface(color = Color.White) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
            HorizontalDivider(color = Palette.GreyBg)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.phase.isClosed) {
                    BigButton("Start a new incident", Palette.Red, onClick = onStartNew)
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            state.phase == IncidentPhase.RESPONDER_ARRIVED -> BigButton(
                                "Finish handover", Palette.Teal, modifier = Modifier.weight(1.7f),
                            ) { vm.button(ButtonKind.HANDED_OVER) }
                            state.helpStatus == HelpStatus.CONFIRMED -> BigButton(
                                "Responders are here", Palette.Teal, modifier = Modifier.weight(1.7f),
                            ) { vm.button(ButtonKind.RESPONDER_ARRIVED) }
                            else -> {
                                val calling = state.activeCall != null
                                val limit = vm.graph.policy.limitReached(state)
                                val label = when {
                                    calling -> "Call in progress"
                                    limit -> "Call limit reached"
                                    else -> "Call help now"
                                }
                                BigButton(label, Palette.Red, modifier = Modifier.weight(1.7f),
                                    enabled = !calling && !limit) { vm.button(ButtonKind.CALL_HELP) }
                            }
                        }
                        OutlinedButton(
                            onClick = onFirstAid,
                            modifier = Modifier.weight(1f).heightIn(min = 60.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) { Text("First aid", color = Palette.Teal, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                    }
                    TalkBar(vm, state)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickReplies(vm: MainViewModel, state: IncidentState, kind: QuestionKind, options: List<String>) {
    @Composable
    fun choices(items: List<Pair<String, () -> Unit>>) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items.forEach { (label, press) -> SmallButton(label, Palette.Blue, filled = false, onClick = press) }
        }
    }

    when (kind) {
        QuestionKind.DESCRIBE -> {
            val answers = listOf(
                "Not breathing" to "Someone is not breathing",
                "Choking" to "Someone is choking",
                "Bleeding" to "Someone is bleeding",
                "Collapsed" to "Someone collapsed",
                "Fell" to "Someone fell",
                "Burned" to "Someone got burned",
            )
            answers.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { (label, answer) ->
                        OutlinedButton(
                            onClick = { vm.userSaid(answer) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                        ) {
                            Text(label, textAlign = TextAlign.Center, color = Palette.Blue, fontSize = 13.sp, lineHeight = 17.sp)
                        }
                    }
                }
            }
        }
        QuestionKind.PLACE_CLARIFY -> choices(options.map { it to { vm.userSaid(it) } })
        QuestionKind.TOPIC_CONFIRM -> choices(listOf("Yes" to { vm.userSaid("yes") }, "No" to { vm.userSaid("no") }))
        // Guided checks: the buttons say exactly what the fixed reader understands.
        QuestionKind.CHECK -> if (options.isNotEmpty()) choices(listOf("Yes" to { vm.userSaid("yes") }, "No" to { vm.userSaid("no") }, "Not sure" to { vm.userSaid("not sure") }))
        QuestionKind.DISPATCH_INSTRUCTIONS -> choices(
            (if ("Yes" in options) listOf("Yes" to { vm.userSaid("yes") }) else emptyList()) + listOf("No instructions" to { vm.userSaid("no") }),
        )
        QuestionKind.RESPONDER_CONFIRM -> choices(listOf("Yes, they’re here" to { vm.userSaid("yes") }, "Not yet" to { vm.userSaid("no") }))
        QuestionKind.CALL_OUTCOME -> {
            var eta by rememberSaveable(state.activeCall?.id) { mutableStateOf("") }
            var enterEta by rememberSaveable(state.activeCall?.id) { mutableStateOf(false) }
            if (enterEta) OutlinedTextField(
                value = eta,
                onValueChange = { eta = it.filter(Char::isDigit).take(3) },
                label = { Text("Minutes until arrival") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            choices(buildList {
                if (state.activeCall?.answered != true) add("Nobody answered" to { vm.callOutcome(AttemptResult.NO_ANSWER, null) })
                add("Help is coming" to { vm.callOutcome(AttemptResult.ACCEPTED, eta.toIntOrNull()) })
                add("Answered, no help promised" to { vm.callOutcome(AttemptResult.REACHED_NOT_CONFIRMED, null) })
                add("Not sure" to { vm.callOutcome(AttemptResult.UNSURE, null) })
            })
            if (!enterEta) TextButton(onClick = { enterEta = true }) { Text("Add an arrival time") }
        }
        else -> Unit
    }
}

@Composable
private fun rememberPhotoAction(vm: MainViewModel): () -> Unit {
    val context = LocalContext.current
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) pendingPath?.let { vm.sendPhoto(File(it)) }
        pendingPath = null
    }
    return {
        val file = vm.newPhotoFile()
        pendingPath = file.absolutePath
        runCatching {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
        }.onFailure { pendingPath = null }
    }
}

@Composable
private fun TalkBar(vm: MainViewModel, state: IncidentState, onPhoto: (() -> Unit)? = null) {
    val speech by vm.speechStatus.collectAsState()
    var typed by rememberSaveable { mutableStateOf("") }
    val listening = speech is SpeechInput.Status.Listening
    val hint = when {
        listening -> "Listening…"
        speech is SpeechInput.Status.Unavailable -> "Type a message"
        speech is SpeechInput.Status.Error -> "Try speaking again or type"
        state.pendingQuestion?.kind == QuestionKind.DESCRIBE -> "Type what happened"
        state.pendingQuestion?.kind == QuestionKind.LOCATION -> "Type a place"
        else -> "Type a message"
    }
    // The decision model was trained on short descriptions: past MAX_WORDS it is less reliable, and a shorter message
    // is realistic to ask for (GUIDE.md, "How to describe what happened"). Typing stops at the limit; a note says why.
    val maxWords = edu.aub.helpagent.core.guidance.ModelMatcher.MAX_WORDS
    val words = typed.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth()) {
    if (words >= maxWords - 15) Text(
        "$words/$maxWords words. Keep it short: who is hurt, and what you see now (awake? breathing? bleeding?).",
        fontSize = 12.sp, color = if (words >= maxWords) Palette.Red else Palette.Grey, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onPhoto != null) IconButton(onClick = onPhoto) { Icon(Icons.Default.PhotoCamera, "Take a photo", tint = Palette.Grey) }
        OutlinedTextField(
            value = typed,
            onValueChange = { new ->
                val n = new.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                typed = if (n <= maxWords) new else new.trim().split(Regex("\\s+")).take(maxWords).joinToString(" ")
            },
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = { Text(hint, fontSize = 15.sp, maxLines = 1) },
            shape = RoundedCornerShape(16.dp),
        )
        val canSend = typed.isNotBlank()
        FilledIconButton(
            onClick = {
                when {
                    canSend -> { vm.userSaid(typed); typed = "" }
                    listening -> vm.speech.stop()
                    else -> vm.startListening()
                }
            },
            modifier = Modifier.size(52.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (listening) Palette.Red else Palette.Blue,
                contentColor = Color.White,
            ),
        ) {
            val icon = when {
                canSend -> Icons.AutoMirrored.Filled.Send
                listening -> Icons.Default.Stop
                else -> Icons.Default.Mic
            }
            Icon(icon, when { canSend -> "Send"; listening -> "Stop listening"; else -> "Speak" })
        }
    }
    }
}

/** The full transcript, which can also be reviewed after an incident ends. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenGuide: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by vm.state.collectAsState()
    val photo = rememberPhotoAction(vm)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Conversation", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
            )
        },
        bottomBar = {
            if (!state.phase.isClosed) {
                Surface(color = Color.White) {
                    Column(Modifier.navigationBarsPadding().imePadding().padding(12.dp)) {
                        TalkBar(vm, state, photo.takeIf { vm.canSendPhotos })
                    }
                }
            }
        },
        containerColor = Color.White,
    ) { inner ->
        Surface(Modifier.fillMaxSize().padding(inner), color = Color.White) { Conversation(vm, state, onOpenGuide) }
    }
}
