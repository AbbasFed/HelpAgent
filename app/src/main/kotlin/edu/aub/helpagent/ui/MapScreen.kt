package edu.aub.helpagent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.data.ContactType
import edu.aub.helpagent.core.location.PlaceTalk
import edu.aub.helpagent.core.model.LocationStatus
import kotlin.math.cos

/**
 * Where the person is, drawn offline: their position and GPS accuracy at the centre, the app's offline
 * landmarks and the help directory around it at their real distance and direction. There are no
 * streets: drawing them would need map data downloaded into the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsState()
    val config = vm.graph.config
    val loc = state.location
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Where you are", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        containerColor = Color.White,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val lat = loc.lat; val lng = loc.lng
            Surface(color = Palette.BlueBg, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        when {
                            lat == null || lng == null -> "No position yet"
                            loc.status == LocationStatus.GPS_FIX -> "Phone position (GPS, Wi-Fi, cell), accurate to about ${loc.accuracyM?.toInt() ?: "?"} m"
                            else -> "Position from the place you named: ${loc.label ?: ""}"
                        },
                        fontWeight = FontWeight.Bold, fontSize = 17.sp,
                    )
                    if (lat != null && lng != null) Text("%.5f, %.5f".format(lat, lng), fontSize = 14.sp, color = Palette.Muted)
                    loc.userNote?.let { Text("You said: $it", fontSize = 15.sp, lineHeight = 21.sp) }
                    if (lat == null || (loc.accuracyM ?: 0.0) > 50) {
                        Text("Go near a window or outside for a better GPS fix, and tell me a shop, building or street nearby.", fontSize = 13.sp, color = Palette.Muted, lineHeight = 18.sp)
                    }
                }
            }
            if (lat == null || lng == null) return@Column

            val help = config.directory.contacts.filter { it.type == ContactType.HOSPITAL || it.type == ContactType.AMBULANCE_SERVICE }
                .map { c -> Triple(c, PlaceTalk.distanceAndDirection(lat, lng, c.lat, c.lng).first, PlaceTalk.distanceAndDirection(lat, lng, c.lat, c.lng).second) }
                .sortedBy { it.second }
            val places = config.landmarks.landmarks
                .map { l -> Triple(l, PlaceTalk.distanceAndDirection(lat, lng, l.lat, l.lng).first, PlaceTalk.distanceAndDirection(lat, lng, l.lat, l.lng).second) }
                .sortedBy { it.second }
            // Scale: the two nearest help points and the nearest places fit, between 300 m and 5 km across.
            val radiusM = (listOfNotNull(help.getOrNull(1)?.second, places.getOrNull(3)?.second).maxOrNull() ?: 1000).times(1.2).coerceIn(300.0, 5000.0)

            VSpace(12)
            val measurer = rememberTextMeasurer()
            val context = androidx.compose.ui.platform.LocalContext.current
            val streets = androidx.compose.runtime.remember { StreetMapData.available(context) }
            if (streets) {
                // The real street map (OpenStreetMap, on the phone). Pinch to zoom, drag to move.
                var recenter by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
                StreetMap(lat, lng, loc.accuracyM, help.map { it.first }, Modifier.fillMaxWidth().aspectRatio(0.8f).clip(RoundedCornerShape(16.dp)), recenter) {
                    Text("Opening the map…", fontSize = 15.sp, color = Palette.Muted, modifier = Modifier.padding(24.dp))
                }
                VSpace(6)
                SmallButton("Back to me", Palette.Blue, filled = true) { recenter++ }
                Text("Map data © OpenStreetMap contributors. Blue: you. Red: help points from the app's list.", fontSize = 11.sp, color = Palette.Muted, lineHeight = 15.sp, modifier = Modifier.padding(top = 4.dp))
            } else Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val c = Offset(size.width / 2, size.height / 2)
                val px = (size.minDimension / 2) / radiusM.toFloat()
                fun at(la: Double, ln: Double) = Offset(
                    c.x + ((ln - lng) * 111_320.0 * cos(Math.toRadians(lat)) * px).toFloat(),
                    c.y - ((la - lat) * 110_540.0 * px).toFloat(),
                )
                // Labels never overlap: one that would cover another is tried on the other side, else left out
                // (its dot is still drawn). Help points are labelled first, then the nearest places.
                val taken = mutableListOf<androidx.compose.ui.geometry.Rect>()
                fun label(text: String, p: Offset, color: Color, bold: Boolean = false) {
                    val layout = measurer.measure(text, TextStyle(fontSize = 11.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
                    val w = layout.size.width.toFloat(); val h = layout.size.height.toFloat()
                    val y = (p.y - h / 2).coerceIn(0f, size.height - h)
                    for (x in listOf(p.x + 10, p.x - 10 - w)) {
                        val r = androidx.compose.ui.geometry.Rect(x.coerceIn(0f, size.width - w), y, x.coerceIn(0f, size.width - w) + w, y + h)
                        if (taken.none { it.overlaps(r) }) { taken += r; drawText(layout, topLeft = r.topLeft); return }
                    }
                }
                drawRect(Color(0xFFF5F7F8))
                // distance rings (labelled last, where there is room)
                for (k in 1..3) drawCircle(Color(0xFFCFD8DC), size.minDimension / 2 * k / 3, c, style = Stroke(2f))
                // north
                drawLine(Palette.Ink, Offset(size.width - 30, 70f), Offset(size.width - 30, 20f), strokeWidth = 5f)
                label("N", Offset(size.width - 44, 85f), Palette.Ink, bold = true)
                val shownPlaces = places.filter { it.second <= radiusM }.take(10)
                val shownHelp = help.filter { it.second <= radiusM }
                shownPlaces.forEach { (l, _, _) -> drawCircle(Color(0xFF90A4AE), 9f, at(l.lat, l.lng)) }
                shownHelp.forEach { (h, _, _) ->
                    val p = at(h.lat, h.lng)
                    drawRect(Palette.Red, Offset(p.x - 14, p.y - 14), androidx.compose.ui.geometry.Size(28f, 28f))
                    drawLine(Color.White, Offset(p.x - 8, p.y), Offset(p.x + 8, p.y), strokeWidth = 5f)
                    drawLine(Color.White, Offset(p.x, p.y - 8), Offset(p.x, p.y + 8), strokeWidth = 5f)
                }
                taken += androidx.compose.ui.geometry.Rect(c.x - 18, c.y - 18, c.x + 18, c.y + 18) // the person
                shownHelp.forEach { (h, _, _) -> label(h.name.removeSuffix(" (demo)"), at(h.lat, h.lng) + Offset(8f, 0f), Palette.Red, bold = true) }
                shownPlaces.forEach { (l, _, _) -> label(l.name, at(l.lat, l.lng), Color(0xFF546E7A)) }
                for (k in 1..3) label(PlaceTalk.friendlyDistance((radiusM * k / 3).toInt()), Offset(c.x + 2, c.y - size.minDimension / 2 * k / 3 + 12), Palette.Muted)
                // the person, with how far off the GPS may be
                loc.accuracyM?.let { a -> drawCircle(Palette.Blue.copy(alpha = 0.15f), (a * px).toFloat().coerceAtLeast(14f), c) }
                drawCircle(Color.White, 16f, c); drawCircle(Palette.Blue, 11f, c)
            }

            VSpace(14)
            Text("Nearest help", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            help.take(4).forEach { (h, d, dir) ->
                Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = Palette.Red, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(14.dp)) {}
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(h.name.removeSuffix(" (demo)"), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("${PlaceTalk.friendlyDistance(d)} $dir, ${h.area}", fontSize = 13.sp, color = Palette.Muted)
                    }
                }
            }
            VSpace(8)
            Text("Places nearby", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            places.take(5).forEach { (l, d, dir) -> Text("${l.name} (${l.area}): ${PlaceTalk.friendlyDistance(d)} $dir", fontSize = 14.sp, modifier = Modifier.padding(vertical = 3.dp)) }
            VSpace(10)
            Text(
                "Works offline: the map is stored on the phone. Help points and places come from the app's own list " +
                    "(demo data for this course project); distances are straight-line.",
                fontSize = 12.sp, color = Palette.Muted, lineHeight = 17.sp,
            )
            VSpace(20)
        }
    }
}
