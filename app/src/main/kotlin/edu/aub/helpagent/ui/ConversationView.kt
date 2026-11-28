package edu.aub.helpagent.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.platform.SpeechInput
import java.text.SimpleDateFormat
import java.util.Locale

/** The transcript: what the user said, what the assistant said, and what the phone did, in order. */
@Composable
fun Conversation(vm: MainViewModel, state: IncidentState, onOpenGuide: (String) -> Unit) {
    val speaking by vm.speaking.collectAsState()
    val busy by vm.busy.collectAsState()
    val heard by vm.heard.collectAsState()
    val draft by vm.draft.collectAsState()
    val speech by vm.speechStatus.collectAsState()
    val listening = speech is SpeechInput.Status.Listening
    val items = remember(state.journal.size, state.incidentId) { Chat.build(state.journal, vm.graph.config) }
    val listState = rememberLazyListState()
    val extra = (if (listening) 1 else 0) + (if (busy && !listening) 1 else 0) + (if (speaking) 1 else 0)
    // Always keep the newest message in view, like a messaging app.
    LaunchedEffect(items.size, extra, heard, draft.length / 20) { if (items.isNotEmpty()) listState.animateScrollToItem(items.size + extra) }
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.US) }

    LazyColumn(
        Modifier.fillMaxSize(), state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items) { item ->
            when (item) {
                is ChatItem.Assistant -> AssistantBubble(item.text, fmt.format(item.ts))
                is ChatItem.User -> UserBubble(item.text, fmt.format(item.ts))
                is ChatItem.UserAction -> UserBubble(item.label, fmt.format(item.ts), tapped = true)
                is ChatItem.Step -> {
                    // Only the step that is current can be confirmed, and only by the user.
                    val task = state.activeTask
                    val open = item === items.lastOrNull { it is ChatItem.Step } && item.card.id == state.activeCardId && task != null && task.status != edu.aub.helpagent.core.model.TaskStatus.DONE
                    StepBubble(item, fmt.format(item.ts), if (open) ({ vm.button(edu.aub.helpagent.core.events.ButtonKind.DONE) }) else null)
                }
                is ChatItem.Note -> NoteRow(item, fmt.format(item.ts))
                is ChatItem.Photo -> PhotoBubble(item.path, fmt.format(item.ts))
                is ChatItem.GuideLink -> Row(Modifier.padding(start = 36.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.topics.forEach { (id, title) -> SmallButton("Show me: $title", Palette.Teal, filled = true) { onOpenGuide(id) } }
                }
            }
        }
        if (speaking) item { SpeakingRow { vm.stopTalking() } }
        // While the model writes, its words appear as they come; before the first word, "Thinking".
        if (draft.isNotBlank()) item { AssistantBubble(draft, "writing…") }
        else if (busy && !listening) item { TypingBubble("Thinking") }
        if (listening) item { UserBubble(if (heard.isBlank()) "Listening…" else heard, "", live = true) }
        item { Spacer(Modifier.size(1.dp)) }
    }
}

@Composable
fun SmallButton(label: String, color: Color, filled: Boolean, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val pad = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    val content: @Composable () -> Unit = {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
    if (filled) Button(onClick, enabled = enabled, shape = RoundedCornerShape(50), contentPadding = pad, colors = ButtonDefaults.buttonColors(containerColor = color)) { content() }
    else OutlinedButton(onClick, enabled = enabled, shape = RoundedCornerShape(50), contentPadding = pad, colors = ButtonDefaults.outlinedButtonColors(contentColor = color)) { content() }
}

@Composable
private fun Avatar() {
    Surface(color = Palette.Red, shape = CircleShape, modifier = Modifier.size(28.dp)) {
        Icon(Icons.Default.LocalHospital, null, tint = Color.White, modifier = Modifier.padding(5.dp))
    }
}

@Composable
private fun AssistantBubble(text: String, time: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Avatar(); Spacer(Modifier.width(8.dp))
        Column {
            Surface(color = Palette.GreyBg, shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                Text(text, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
            }
            Text(time, fontSize = 11.sp, color = Palette.Muted, modifier = Modifier.padding(start = 6.dp, top = 2.dp))
        }
    }
}

/** Blue = said or typed. White with a blue outline = a button the user tapped. Faded = still being heard. */
@Composable
private fun UserBubble(text: String, time: String, tapped: Boolean = false, live: Boolean = false) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(
            color = if (tapped) Color.White else Palette.Blue,
            border = if (tapped) BorderStroke(1.5.dp, Palette.Blue) else null,
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
            modifier = Modifier.widthIn(max = 300.dp).alpha(if (live) 0.7f else 1f),
        ) {
            Text(text, fontSize = 16.sp, lineHeight = 22.sp, color = if (tapped) Palette.Blue else Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        }
        if (time.isNotEmpty()) Text(if (tapped) "$time · tapped" else time, fontSize = 11.sp, color = Palette.Muted, modifier = Modifier.padding(end = 6.dp, top = 2.dp))
    }
}

@Composable
private fun PhotoBubble(path: String, time: String) {
    val bitmap = remember(path) {
        runCatching { android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull()
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap.asImageBitmap(), "Photo you sent",
                Modifier.widthIn(max = 220.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)),
            )
        } else UserBubble("Photo", "")
        Text("$time · photo", fontSize = 11.sp, color = Palette.Muted, modifier = Modifier.padding(end = 6.dp, top = 2.dp))
    }
}

@Composable
private fun StepBubble(item: ChatItem.Step, time: String, onDone: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Avatar(); Spacer(Modifier.width(8.dp))
        Column {
            Surface(color = Palette.AmberBg, shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp), modifier = Modifier.widthIn(max = 310.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text("NEXT STEP", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Amber, letterSpacing = 1.sp)
                    Text(item.card.title, fontSize = 19.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
                    VSpace(4)
                    Text(item.card.spoken, fontSize = 16.sp, lineHeight = 23.sp)
                    if (onDone != null) { VSpace(8); SmallButton("I've done this", Palette.Green, filled = true) { onDone() } }
                }
            }
            Text(time, fontSize = 11.sp, color = Palette.Muted, modifier = Modifier.padding(start = 6.dp, top = 2.dp))
        }
    }
}

@Composable
private fun NoteRow(item: ChatItem.Note, time: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(item.icon, null, Modifier.size(14.dp), tint = Palette.Muted)
        Spacer(Modifier.width(6.dp))
        Text("${item.text}  ·  $time", fontSize = 12.sp, color = Palette.Muted, lineHeight = 16.sp)
    }
}

@Composable
private fun pulse(delayMs: Int): Float {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600, delayMillis = delayMs), RepeatMode.Reverse), label = "a")
    return a
}

@Composable
private fun TypingBubble(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(); Spacer(Modifier.width(8.dp))
        Surface(color = Palette.GreyBg, shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 14.sp, color = Palette.Muted)
                Spacer(Modifier.width(6.dp))
                listOf(0, 200, 400).forEach { d -> Box(Modifier.padding(horizontal = 2.dp).size(7.dp).alpha(pulse(d)).background(Palette.Muted, CircleShape)) }
            }
        }
    }
}

@Composable
private fun SpeakingRow(onStop: () -> Unit) {
    Row(Modifier.padding(start = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(18.dp).alpha(pulse(0)), tint = Palette.Blue)
        Spacer(Modifier.width(6.dp))
        Text("Speaking…", fontSize = 13.sp, color = Palette.Blue)
        Spacer(Modifier.width(8.dp))
        SmallButton("Stop", Palette.Blue, filled = false, icon = Icons.Default.Stop) { onStop() }
    }
}
