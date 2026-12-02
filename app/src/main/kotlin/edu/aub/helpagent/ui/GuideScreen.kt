package edu.aub.helpagent.ui

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.events.ButtonKind
import edu.aub.helpagent.core.guidance.GuideStep
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentPhase
import kotlinx.coroutines.delay

/**
 * One first-aid topic, one action at a time: an animated illustration, a short title, one
 * instruction read aloud, and big Back / Next buttons. Chest compressions get a beat to follow
 * and a counter; timed steps get a countdown. Calling for help is always one tap away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(vm: MainViewModel, topicId: String, onClose: () -> Unit) {
    val topic = vm.graph.config.cards.topic(topicId)
    if (topic == null || topic.steps.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val state by vm.state.collectAsState()
    var index by remember(topicId) { mutableIntStateOf(0) }
    val step = topic.steps[index.coerceIn(0, topic.steps.lastIndex)]
    val last = index == topic.steps.lastIndex

    // Each step is read out when it appears; leaving the guide stops the voice.
    LaunchedEffect(topicId, index) { vm.speakStep(step.title + ". " + step.text) }
    DisposableEffect(topicId) { onDispose { vm.stopTalking() } }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(topic.title, fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close the steps") } },
                    actions = { IconButton(onClick = { vm.speakStep(step.title + ". " + step.text) }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, "Say it again") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                )
                // one segment per step
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    topic.steps.indices.forEach { i ->
                        Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(if (i <= index) (if (topic.urgent) Palette.Red else Palette.Teal) else Palette.GreyBg))
                    }
                }
            }
        },
        bottomBar = {
            Surface(color = Color.White, shadowElevation = 10.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ if (index > 0) index-- }, Modifier.weight(1f).height(60.dp), enabled = index > 0, shape = RoundedCornerShape(16.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, null); Spacer(Modifier.width(6.dp)); Text("Back", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            { if (last) onClose() else index++ }, Modifier.weight(1.6f).height(60.dp), shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = if (topic.urgent) Palette.Red else Palette.Teal),
                        ) {
                            Text(if (last) "Finished" else "Next", fontSize = 19.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.width(6.dp))
                            Icon(if (last) Icons.Default.Check else Icons.AutoMirrored.Filled.ArrowForward, null)
                        }
                    }
                    // Help is always one tap away, unless it is already on its way or being called.
                    val calling = state.activeCall != null
                    if (state.phase == IncidentPhase.ACTIVE && state.helpStatus != HelpStatus.CONFIRMED) {
                        OutlinedButton({ vm.button(ButtonKind.CALL_HELP) }, Modifier.fillMaxWidth().height(48.dp), enabled = !calling, shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.Red)) {
                            Icon(Icons.Default.Call, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text(if (calling) "Calling for help…" else "Call help now", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (state.helpStatus == HelpStatus.CONFIRMED) {
                        Text("Help is on the way.", color = Palette.Green, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
                    }
                }
            }
        },
        containerColor = Color.White,
    ) { inner ->
        // Keyed by topic: a page that is still sliding out must never be drawn with another topic's steps.
        androidx.compose.runtime.key(topicId) { AnimatedContent(
            targetState = index, label = "step",
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInHorizontally { it * dir / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it * dir / 3 } + fadeOut())
            },
            modifier = Modifier.fillMaxSize().padding(inner),
        ) { i ->
            topic.steps.getOrNull(i)?.let { StepPage(vm, it, i, topic.steps.size, topic.urgent) }
        } }
    }
}

@Composable
private fun StepPage(vm: MainViewModel, step: GuideStep, index: Int, total: Int, urgent: Boolean) {
    val beatMs = step.bpm?.let { 60_000 / it }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        VSpace(12)
        Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(24.dp)).background(if (urgent) Palette.RedBg else Palette.GreyBg)) {
            GuideVisual(step.visual, Modifier.padding(8.dp), beatMs = beatMs, count = step.count)
            if (beatMs != null) Metronome(vm, beatMs, step.swapS, Modifier.align(Alignment.TopEnd).padding(12.dp))
            step.count?.let { HitCounter(it, Modifier.align(Alignment.TopEnd).padding(12.dp)) }
        }
        VSpace(16)
        Text("STEP ${index + 1} OF $total", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
        Text(step.title, fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
        VSpace(8)
        Text(step.text, fontSize = 20.sp, lineHeight = 29.sp)
        step.timerS?.let { VSpace(16); Countdown(it) }
        step.why?.let { why ->
            VSpace(14)
            Surface(color = Palette.GreyBg, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("WHY", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp)
                    Text(why, fontSize = 15.sp, lineHeight = 21.sp)
                }
            }
        }
        VSpace(16)
        Text(
            if (step.visual in CPR_AND_CHOKING) "Basic life support steps (American Heart Association). Not reviewed by a medical professional."
            else "Based on the 2024 American Heart Association and American Red Cross First Aid Guidelines. Not reviewed by a medical professional.",
            fontSize = 12.sp, color = Palette.Muted, lineHeight = 17.sp,
        )
        VSpace(16)
    }
}

/** A beep on every push and a running count, so the user can keep the rhythm without looking. */
@Composable
private fun Metronome(vm: MainViewModel, beatMs: Int, swapS: Int?, modifier: Modifier = Modifier) {
    var count by remember { mutableIntStateOf(0) }
    val tone = remember { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { runCatching { tone?.release() } } }
    LaunchedEffect(beatMs) {
        val start = System.currentTimeMillis()
        while (true) {
            runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 50) }
            count++
            // "Swap" is said at the interval, without stopping the beat.
            if (swapS != null && count > 1 && (count * beatMs / 1000) % swapS == 0 && ((count - 1) * beatMs / 1000) % swapS != 0) vm.speakStep("If someone is with you, swap now.")
            // Sleep to the next beat measured from the start, so the rhythm does not drift.
            delay((start + count.toLong() * beatMs - System.currentTimeMillis()).coerceAtLeast(1))
        }
    }
    Surface(modifier, color = Color.White, shape = RoundedCornerShape(16.dp), shadowElevation = 2.dp) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$count", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.Red)
            Text("pushes", fontSize = 12.sp, color = Palette.Muted)
        }
    }
}

/** Counts 1..n in time with the illustration (one hit every 0.8 s). */
@Composable
private fun HitCounter(n: Int, modifier: Modifier = Modifier) {
    var hit by remember { mutableIntStateOf(1) }
    LaunchedEffect(n) { while (true) { delay(800); hit = hit % n + 1 } }
    Surface(modifier, color = Color.White, shape = CircleShape, shadowElevation = 2.dp) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) { Text("$hit", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Palette.Red) }
    }
}

@Composable
private fun Countdown(seconds: Int) {
    var left by remember(seconds) { mutableIntStateOf(seconds) }
    var running by remember(seconds) { mutableStateOf(false) }
    LaunchedEffect(running, seconds) { while (running && left > 0) { delay(1000); left-- }; if (left == 0) running = false }
    Panel(Palette.BlueBg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (left == 0) "Time is up" else "%d:%02d".format(left / 60, left % 60), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Palette.Blue)
                Text(if (running) "Keep going" else if (left == seconds) "Start the timer when you begin" else if (left == 0) "You can move to the next step" else "Paused", fontSize = 14.sp, color = Palette.Muted)
            }
            Button({ if (left == 0) { left = seconds } else running = !running }, shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue)) {
                Text(if (left == 0) "Restart" else if (running) "Pause" else "Start", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
        VSpace(8)
        LinearProgressIndicator(progress = { 1f - left.toFloat() / seconds }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = Palette.Blue, trackColor = Color.White)
    }
}

/** Steps whose source is basic life support (CPR, choking), not the 2024 first-aid guideline. */
private val CPR_AND_CHOKING = setOf("tap_shout", "kneel_beside", "hands_on_chest", "compressions", "cough", "back_blows", "abdominal_thrusts")
