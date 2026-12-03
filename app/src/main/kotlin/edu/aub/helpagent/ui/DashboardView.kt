package edu.aub.helpagent.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChangeCircle
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.guidance.GuidanceTopic
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.QuestionKind

/**
 * The incident screen. Not a chat: a "now" card that says what is happening and offers the
 * buttons for this moment, an illustrated first-aid grid, and the other actions as tiles. The
 * conversation is one tap away; only the assistant's latest words are shown here.
 */
@Composable
fun Dashboard(
    vm: MainViewModel,
    state: IncidentState,
    now: Long,
    onOpenGuide: (String) -> Unit,
    onOpenHelpers: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenAnimations: () -> Unit,
) {
    val speaking by vm.speaking.collectAsState()
    val busy by vm.busy.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        VSpace(12)
        NowCard(vm, state, now)
        if (state.phase == IncidentPhase.ACTIVE) {
            VSpace(12)
            BigOutlinedButton(
                "I’m receiving instructions", Palette.Teal,
                subtitle = "Browse animations",
                onClick = onOpenAnimations,
            )
        }

        // What the assistant last said, with the way into the full conversation.
        state.lastSpoken?.let { said ->
            VSpace(10)
            Surface(Modifier.fillMaxWidth().clickable { onOpenChat() }, color = Palette.GreyBg, shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = if (speaking) Palette.Blue else Palette.Grey)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (busy) "Thinking…" else if (speaking) "Speaking…" else "I said", fontSize = 12.sp, color = Palette.Muted)
                        Text(said, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    if (speaking) SmallButton("Stop", Palette.Blue, filled = false) { vm.stopTalking() }
                    else Icon(Icons.AutoMirrored.Filled.Chat, "Open the conversation", tint = Palette.Grey)
                }
            }
        }

        // Where you are, in one line; the map is one tap away.
        state.location.lat?.let { la ->
            val lo = state.location.lng ?: return@let
            val nearest = vm.graph.config.directory.contacts.filter { it.type == edu.aub.helpagent.core.data.ContactType.HOSPITAL }
                .map { h -> h to edu.aub.helpagent.core.location.PlaceTalk.distanceAndDirection(la, lo, h.lat, h.lng) }.minByOrNull { it.second.first }
            VSpace(10)
            Surface(Modifier.fillMaxWidth().clickable { onOpenMap() }, color = Palette.BlueBg, shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Map, null, tint = Palette.Blue)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Your position: ±${state.location.accuracyM?.toInt() ?: "?"} m" + (state.location.userNote?.let { " · $it" } ?: ""), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        nearest?.let { (h, dd) -> Text("Nearest hospital: ${edu.aub.helpagent.core.location.PlaceTalk.friendlyDistance(dd.first)} ${dd.second} (${h.name.removeSuffix(" (demo)")})", fontSize = 13.sp, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    Text("Map", color = Palette.Blue, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }

        // The agent noticed a job for a bystander and nobody free to take it: one tap brings the code up.
        val helperJob = edu.aub.helpagent.core.helpers.HelperAdvice.waitingTask(state, vm.graph.config)
        if (helperJob != null && edu.aub.helpagent.core.helpers.HelperAdvice.freeHelper(state) == null) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            VSpace(10)
            Surface(Modifier.fillMaxWidth(), color = Palette.GreenBg, shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Someone nearby can help", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Palette.Teal)
                    Text("Job for them: ${helperJob.title}. Let them scan the code and I'll text it to them.", fontSize = 15.sp, lineHeight = 21.sp)
                    VSpace(8)
                    SmallButton(if (state.helperSession == null) "Show the code" else "Open the code", Palette.Teal, filled = true) {
                        scope.launch {
                            if (vm.graph.store.current.helperSession == null) {
                                vm.graph.executor.run(edu.aub.helpagent.core.tools.ToolCall(edu.aub.helpagent.core.tools.ToolNames.CREATE_HELPER_SESSION,
                                    kotlinx.serialization.json.buildJsonObject { put("n", kotlinx.serialization.json.JsonPrimitive(1)) }))
                            }
                        }
                        onOpenHelpers()
                    }
                }
            }
        }

        if (state.phase != IncidentPhase.HANDED_OVER) {
            SectionLabel("First aid — tap for step-by-step help")
            FirstAidGrid(vm.graph.config.cards.guidance, onOpenGuide)

            SectionLabel("More")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile("Something changed", Icons.Default.ChangeCircle, Palette.Purple, Modifier.weight(1f)) { vm.button(ButtonKind.SOMETHING_CHANGED) }
                if (state.phase == IncidentPhase.ACTIVE) ActionTile("Responders are here", Icons.Default.LocalHospital, Palette.Teal, Modifier.weight(1f)) { vm.button(ButtonKind.RESPONDER_ARRIVED) }
                else ActionTile("Handed over, finish", Icons.Default.CheckCircle, Palette.Teal, Modifier.weight(1f)) { vm.button(ButtonKind.HANDED_OVER) }
            }
            VSpace(8)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile("Hear the summary", Icons.Default.Summarize, Palette.Blue, Modifier.weight(1f)) { vm.button(ButtonKind.PREPARE_HANDOVER) }
                ActionTile("Get people to help", Icons.Default.Groups, Palette.Grey, Modifier.weight(1f)) { onOpenHelpers() }
            }
            VSpace(8)
            ActionTile("Map & nearby help", Icons.Default.Map, Palette.Blue, Modifier.fillMaxWidth()) { onOpenMap() }
            VSpace(8)
            ActionTile("See the whole conversation", Icons.AutoMirrored.Filled.Chat, Palette.Grey, Modifier.fillMaxWidth()) { onOpenChat() }
        }
        VSpace(20)
    }
}

/* ---------------- the "now" card ---------------- */

/** What is happening this second, in big letters, with the buttons that answer it. */
@Composable
private fun NowCard(vm: MainViewModel, state: IncidentState, now: Long) {
    val config = vm.graph.config
    val sv = helpStatusView(state, now, config)
    val q = state.pendingQuestion
    val calling = state.activeCall != null
    val (title, detail, color, bg) = when {
        state.phase == IncidentPhase.HANDED_OVER -> Quad("Handed over", "The responders have taken over. The record is kept on this phone.", Palette.Grey, Palette.GreyBg)
        state.phase == IncidentPhase.RESPONDER_ARRIVED -> Quad("The responders are here", "I'm reading them the summary. You can say “pause”, “repeat” or “more detail”.", Palette.Teal, Palette.GreenBg)
        !state.described -> Quad("What happened?", "Tell me in your own words, or tap one. I'll call for help as soon as you do.", Palette.Ink, Palette.BlueBg)
        q?.kind == QuestionKind.LOCATION -> Quad("Where are you?", "Say or type a place nearby, like a building, a street or a landmark.", Palette.Ink, Palette.BlueBg)
        q?.kind == QuestionKind.PLACE_CLARIFY -> Quad("Which one?", q.text, Palette.Ink, Palette.BlueBg)
        q?.kind == QuestionKind.FREE_TEXT -> Quad("What changed?", "Say or type it. I'll add it for the responders.", Palette.Ink, Palette.BlueBg)
        q?.kind == QuestionKind.TOPIC_CONFIRM -> Quad("Is this what you need?", q.text, Palette.Ink, Palette.BlueBg)
        q?.kind == QuestionKind.RESPONDER_CONFIRM -> Quad("Are the responders here?", "If they are, I'll read them the summary.", Palette.Teal, Palette.GreenBg)
        else -> Quad(sv.title, sv.detail, sv.color, sv.bg)
    }
    Surface(Modifier.fillMaxWidth(), color = bg, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (calling) { CallingPulse(Modifier.size(56.dp)); Spacer(Modifier.width(12.dp)) }
                else if (state.helpStatus == HelpStatus.CONFIRMED && state.phase == IncidentPhase.ACTIVE) { EtaBadge(state, now); Spacer(Modifier.width(12.dp)) }
                Column(Modifier.weight(1f)) {
                    Text("NOW", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
                    Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = color, lineHeight = 29.sp)
                }
            }
            VSpace(6)
            Text(detail, fontSize = 16.sp, lineHeight = 23.sp)
            // The answers to the open question, as buttons.
            q?.takeIf { it.kind !in setOf(QuestionKind.LOCATION, QuestionKind.FREE_TEXT) }?.let { VSpace(12); QuickReplies(vm, state, it.kind, it.options) }
            if (state.retry != null && !state.retryCancelledByUser && !calling) {
                VSpace(10); SmallButton("Stop calling automatically", Palette.Red, filled = false) { vm.button(ButtonKind.CANCEL) }
            }
        }
    }
}

private data class Quad(val title: String, val detail: String, val color: Color, val bg: Color)

/** A phone with rings going out: a call is in progress. */
@Composable
private fun CallingPulse(modifier: Modifier = Modifier) {
    val t by rememberInfiniteTransition(label = "calling").animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "t")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            for (i in 0..1) { val k = (t + i * 0.5f) % 1f; drawCircle(Palette.Amber.copy(alpha = 1f - k), size.minDimension * (0.25f + k * 0.25f), c, style = Stroke(size.minDimension * 0.06f)) }
            drawCircle(Palette.Amber, size.minDimension * 0.27f, c)
        }
        Icon(Icons.Default.Call, null, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** Minutes left until the promised arrival, counted down from when help was confirmed. */
@Composable
private fun EtaBadge(state: IncidentState, now: Long) {
    val eta = state.etaMin
    val confirmedAt = state.contactAttempts.lastOrNull { it.result == AttemptResult.ACCEPTED }?.endedAt
    val left = if (eta != null && confirmedAt != null) (eta - ((now - confirmedAt) / 60_000).toInt()).coerceAtLeast(0) else null
    Surface(color = Palette.Green, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(left?.toString() ?: "✓", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
            if (left != null) Text("min", fontSize = 11.sp, color = Color.White)
        }
    }
}

/* ---------------- first-aid grid and action tiles ---------------- */

/** Every topic as a tile with its own moving picture; the most urgent ones first and in red. */
@Composable
fun FirstAidGrid(topics: List<GuidanceTopic>, onOpenGuide: (String) -> Unit) {
    topics.sortedByDescending { it.urgent }.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { t ->
                Surface(Modifier.weight(1f).clickable { onOpenGuide(t.id) }, color = if (t.urgent) Palette.RedBg else Palette.GreyBg, shape = RoundedCornerShape(18.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // The picture that best says what the topic is: its most active step.
                        val step = t.steps.firstOrNull { it.bpm != null || it.count != null } ?: t.steps.firstOrNull()
                        Box(Modifier.fillMaxWidth().height(96.dp).padding(6.dp)) {
                            if (step != null) GuideVisual(step.visual, beatMs = step.bpm?.let { 60_000 / it }, count = step.count)
                        }
                        Text(t.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, lineHeight = 19.sp,
                            color = if (t.urgent) Palette.Red else Palette.Ink, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp))
                    }
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ActionTile(label: String, icon: ImageVector, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(modifier.clickable { onClick() }, color = Color.White, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.5.dp, color.copy(alpha = 0.5f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color, lineHeight = 19.sp)
        }
    }
}
