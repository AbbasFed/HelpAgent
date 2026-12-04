package edu.aub.helpagent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnimationLibraryScreen(fromIncident: Boolean, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var lastListQuery by rememberSaveable { mutableStateOf("") }
    var openVisual by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = remember(openVisual) { AnimationLibrary.clips.firstOrNull { it.visual == openVisual } }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current

    BackHandler(enabled = selected != null) { openVisual = null }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(if (selected == null) if (fromIncident) "Receiving instructions" else "Browse animations" else "Animation preview") },
                navigationIcon = {
                    IconButton(onClick = { if (selected != null) openVisual = null else onClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, if (selected != null) "Back to animations" else "Close animations")
                    }
                },
            )
        },
    ) { inner ->
        val body = Modifier.fillMaxSize().padding(inner)
        if (selected != null) {
            Column(
                body.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(selected.group.title, fontSize = 15.sp, color = Palette.Muted)
                Text(selected.title, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(20.dp)).background(Palette.GreyBg)) {
                    GuideVisual(selected.visual, Modifier.padding(10.dp), beatMs = selected.beatMs, count = selected.count)
                }
                Text(if (fromIncident) "Follow the dispatcher's instructions. This is a visual reference." else "Training preview.", color = Palette.Muted)
                OutlinedButton(
                    onClick = { openVisual = null },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text("Back to animations") }
            }
        } else {
            val groups = remember(query) { AnimationLibrary.browse(query).groupBy { it.group } }
            Column(body) {
                Text(
                    if (fromIncident) "Follow the dispatcher. Open the animation you need." else "Choose a clip to preview.",
                    modifier = Modifier.padding(horizontal = 20.dp),
                    color = Palette.Muted,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(80) },
                    label = { Text("Filter by title or topic") },
                    placeholder = { Text("For example: choking") },
                    singleLine = true,
                    trailingIcon = if (query.isNotEmpty()) {
                        { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear filter") } }
                    } else null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                )
                // Keep the list position when returning from a clip; reset it on a filter edit.
                LaunchedEffect(query) {
                    if (lastListQuery != query) {
                        listState.scrollToItem(0)
                        lastListQuery = query
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (groups.isEmpty()) {
                        item {
                            Text("No titles found. Try a shorter term or clear the filter.", color = Palette.Muted)
                        }
                        item {
                            OutlinedButton(onClick = { query = "" }) { Text("Show all animations") }
                        }
                    }
                    for ((group, clips) in groups) {
                        item(key = "group-${group.name}") {
                            Text(group.title, modifier = Modifier.padding(top = 8.dp), fontWeight = FontWeight.Bold)
                        }
                        items(clips, key = { it.visual }) { clip ->
                            OutlinedButton(
                                onClick = { focus.clearFocus(); openVisual = clip.visual },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            ) { Text(clip.title) }
                        }
                    }
                }
            }
        }
    }
}
