package edu.aub.helpagent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.location.AccuracyGrade
import edu.aub.helpagent.core.location.LocationCard

/**
 * "Where am I", ready to read to the dispatcher: street and area, the nearest landmarks, the Plus Code
 * and how far the GPS can be trusted. Shown before and during an incident. [card] null: still searching.
 */
@Composable
fun LocationCardView(card: LocationCard?, modifier: Modifier = Modifier, onOpenMap: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Location switched off in the phone's settings: no position will ever come, so say so.
    val locationOn by androidx.compose.runtime.produceState(true) {
        val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        while (true) { value = runCatching { androidx.core.location.LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(true); kotlinx.coroutines.delay(2_000) }
    }
    // Tapping the card opens the offline map (no incident is started and nobody is called).
    val tap = if (onOpenMap != null) Modifier.clickable(onClickLabel = "Open the map", onClick = onOpenMap) else Modifier
    Surface(modifier.fillMaxWidth().then(tap), shape = RoundedCornerShape(16.dp), color = Color.White) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.LocationOn, null, tint = Palette.Red)
                Text("Your location", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Palette.Muted, modifier = Modifier.weight(1f))
                if (onOpenMap != null) Text("Open map ›", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Palette.Blue)
            }
            if (!locationOn && card == null) {
                Text("Location is turned off on this phone. Pull down the quick settings and turn on Location so I can tell responders where you are.",
                    fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Amber, fontWeight = FontWeight.SemiBold)
                return@Column
            }
            if (card == null) {
                Text("Finding your position… Going outside or near a window helps.", fontSize = 15.sp, lineHeight = 21.sp)
                return@Column
            }
            card.address()?.let { Text(it, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, color = Palette.Ink) }
            card.landmarksText()?.let { Text("Near $it", fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Ink) }
            if (card.grade >= AccuracyGrade.STREET && card.otherStreets.isNotEmpty()) {
                Text("Could also be ${card.otherStreets.joinToString(" or ")}", fontSize = 14.sp, color = Palette.Muted)
            }
            Text("Plus Code  ${card.shortCode}", fontSize = 17.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, color = Palette.Ink)
            val gradeColor = when (card.grade) { AccuracyGrade.EXACT -> Palette.Teal; AccuracyGrade.STREET -> Palette.Ink; else -> Palette.Amber }
            Text("GPS accurate to about ${card.rounded()} m — ${card.grade.words}", fontSize = 14.sp, color = gradeColor)
        }
    }
}
