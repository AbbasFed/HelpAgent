package edu.aub.helpagent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.helpers.HelperAdvice
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.RedCrossCallStatus
import edu.aub.helpagent.core.tools.ToolCall
import edu.aub.helpagent.core.tools.ToolNames
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** The current question or help status is first. Other incident tools are available from More. */
@Composable
fun Dashboard(
    vm: MainViewModel,
    state: IncidentState,
    now: Long,
    onOpenHelpers: () -> Unit,
    onOpenChat: () -> Unit,
    onRedCrossOutcome: (ButtonKind) -> Unit,
) {
    val speaking by vm.speaking.collectAsState()
    val busy by vm.busy.collectAsState()
    val lastMessage = state.lastSpoken?.takeUnless { it == state.pendingQuestion?.text }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NowCard(vm, state, now, onRedCrossOutcome)
        if (lastMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenChat),
                color = Color.White,
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, null, tint = Palette.Grey)
                    Column(Modifier.weight(1f)) {
                        Text("Conversation", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(lastMessage, color = Palette.Muted, fontSize = 14.sp, lineHeight = 19.sp,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    if (speaking) TextButton(onClick = vm::stopTalking) { Text("Stop audio") }
                }
            }
        } else if (speaking) {
            TextButton(onClick = vm::stopTalking) { Text("Stop audio") }
        } else if (busy) {
            Text("Thinking…", color = Palette.Muted, fontSize = 14.sp)
        }

        val helperJob = HelperAdvice.waitingTask(state, vm.graph.config)
        if (helperJob != null && HelperAdvice.freeHelper(state) == null) {
            val scope = rememberCoroutineScope()
            Surface(color = Color.White, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(helperJob.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = {
                        scope.launch {
                            if (vm.graph.store.current.helperSession == null) {
                                vm.graph.executor.run(ToolCall(ToolNames.CREATE_HELPER_SESSION,
                                    buildJsonObject { put("n", JsonPrimitive(1)) }))
                            }
                            onOpenHelpers()
                        }
                    }) { Text("Show helper code") }
                }
            }
        }
    }
}

@Composable
private fun NowCard(
    vm: MainViewModel,
    state: IncidentState,
    now: Long,
    onRedCrossOutcome: (ButtonKind) -> Unit,
) {
    val status = helpStatusView(state, now, vm.graph.config)
    val call = state.redCrossCall
    val question = state.pendingQuestion?.takeUnless { state.phase.isClosed || call == RedCrossCallStatus.DIALER_OPENED }
    val (title, detail, color, background) = when {
        state.phase.isClosed -> PanelText(status.title, status.detail, status.color, Color.White)
        state.phase == IncidentPhase.RESPONDER_ARRIVED -> PanelText(
            "Responders are here", "Review the summary, then finish the handover.", Palette.Teal, Palette.GreenBg,
        )
        call == RedCrossCallStatus.DIALER_OPENED -> prompt("How did the call go?", "Choose what happened.")
        call == RedCrossCallStatus.INSTRUCTIONS -> prompt("Receiving instructions", "Open the animations to follow along with the dispatcher.")
        call == RedCrossCallStatus.NO_ANSWER || call == RedCrossCallStatus.NO_HELP ->
            prompt("Continue in chat", "Tell HelpAgent what happened.")
        question?.kind == QuestionKind.CALL_OUTCOME -> PanelText(
            if (state.activeCall?.answered == true) "Did they confirm help?" else "How did the call go?",
            "Choose the outcome when the call ends.", Palette.Ink, Palette.BlueBg,
        )
        question?.kind == QuestionKind.LOCATION -> prompt("Where are you?", "Say or type a landmark, street or building.")
        question?.kind == QuestionKind.PLACE_CLARIFY -> prompt(question.text)
        question?.kind == QuestionKind.FREE_TEXT -> prompt("What changed?")
        question?.kind == QuestionKind.TOPIC_CONFIRM -> prompt(question.text)
        question?.kind == QuestionKind.RESPONDER_CONFIRM -> prompt(question.text)
        question?.kind == QuestionKind.HANDOVER_CORRECTION -> prompt(question.text)
        !state.described -> prompt("What happened?", "Speak, type or choose a quick answer.")
        else -> prompt("Call the Red Cross", "Open your phone dialer, then report how the call went.")
    }
    Surface(Modifier.fillMaxWidth(), color = background, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, color = color)
            if (detail.isNotBlank()) Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Ink)
            if (state.phase == IncidentPhase.ACTIVE && call == RedCrossCallStatus.DIALER_OPENED) {
                BigOutlinedButton("Answered — show instructions", Palette.Teal) { onRedCrossOutcome(ButtonKind.RED_CROSS_INSTRUCTIONS) }
                BigOutlinedButton("Answered, but no help", Palette.Blue) { onRedCrossOutcome(ButtonKind.RED_CROSS_NO_HELP) }
                BigOutlinedButton("No answer", Palette.Blue) { onRedCrossOutcome(ButtonKind.RED_CROSS_NO_ANSWER) }
            } else if (call != RedCrossCallStatus.INSTRUCTIONS && call != RedCrossCallStatus.NO_ANSWER && call != RedCrossCallStatus.NO_HELP) {
                question?.let { QuickReplies(vm, state, it.kind, it.options) }
            }
            if (state.retry != null && !state.retryCancelledByUser && state.activeCall == null) {
                TextButton(onClick = { vm.button(ButtonKind.CANCEL) }) {
                    Text("Stop automatic calls", color = Palette.Red)
                }
            }
        }
    }
}

private data class PanelText(val title: String, val detail: String, val color: Color, val bg: Color)

private fun prompt(title: String, detail: String = "") = PanelText(title, detail, Palette.Ink, Palette.BlueBg)
