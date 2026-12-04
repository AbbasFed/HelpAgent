package edu.aub.helpagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.LocationStatus

/** Colours used across screens. */
object Palette {
    val Red = Color(0xFFC62828)
    val RedBg = Color(0xFFFFEBEE)
    val Green = Color(0xFF2E7D32)
    val GreenBg = Color(0xFFE8F5E9)
    val Amber = Color(0xFFEF6C00)
    val AmberBg = Color(0xFFFFF3E0)
    val Blue = Color(0xFF1565C0)
    val BlueBg = Color(0xFFE3F2FD)
    val Purple = Color(0xFF6A1B9A)
    val Teal = Color(0xFF00695C)
    val Grey = Color(0xFF546E7A)
    val GreyBg = Color(0xFFF1F3F4)
    val Ink = Color(0xFF1F2328)
    val Muted = Color(0xFF5F6368)
}

/** A big, high-contrast button with an optional second line explaining what it does. */
@Composable
fun BigButton(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 60.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, disabledContainerColor = color.copy(alpha = 0.35f)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(26.dp)); Spacer(Modifier.width(10.dp)) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 22.sp)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 16.sp, color = Color.White.copy(alpha = 0.9f))
        }
    }
}

/** Secondary (outlined) action of the same size. */
@Composable
fun BigOutlinedButton(label: String, color: Color, modifier: Modifier = Modifier, subtitle: String? = null, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, textAlign = TextAlign.Center, color = Palette.Muted)
        }
    }
}

/** Small all-caps label that introduces a group of controls. */
@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
}

/** A soft coloured box used for cards and banners. */
@Composable
fun Panel(bg: Color, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), color = bg, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

/** Small pill with an icon and a short text. */
@Composable
fun InfoPill(icon: ImageVector, text: String, color: Color) {
    Surface(color = color.copy(alpha = 0.10f), shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = color)
            Spacer(Modifier.width(6.dp))
            Text(text, fontSize = 13.sp, color = Palette.Ink)
        }
    }
}

@Composable
fun VSpace(dp: Int = 8) = Spacer(Modifier.height(dp.dp))

/* ---------- Plain-language views of the incident state ---------- */

data class StatusView(val title: String, val detail: String, val color: Color, val bg: Color, val icon: ImageVector)

fun secondsLeft(at: Long, now: Long): Long = ((at - now) / 1000).coerceAtLeast(0)

fun fmtCountdown(s: Long): String = if (s >= 60) "${s / 60}:${(s % 60).toString().padStart(2, '0')}" else "$s s"

fun contactName(config: AppConfig, id: String?): String =
    config.directory.contacts.firstOrNull { it.id == id }?.name?.removeSuffix(" (demo)") ?: "a contact"

/** The big status banner: what is happening with the request for help, in one sentence plus one hint. */
fun helpStatusView(s: IncidentState, now: Long, config: AppConfig): StatusView = if (s.phase.isClosed) StatusView(
    if (s.phase == edu.aub.helpagent.core.model.IncidentPhase.HANDED_OVER) "Handed over" else "Incident ended",
    "The record is kept on this phone.",
    Palette.Grey, Palette.GreyBg, Icons.Default.CheckCircle,
) else when (s.helpStatus) {
    HelpStatus.NOT_STARTED -> StatusView(
        "No one has been called yet",
        "I will call a test contact as soon as I know roughly where you are. Press “Call help” to call right now.",
        Palette.Grey, Palette.GreyBg, Icons.Default.PhoneDisabled,
    )
    HelpStatus.ATTEMPTING -> when {
        s.activeCall != null -> StatusView(
            "Calling ${contactName(config, s.activeCall!!.contactId)}…",
            "When the call ends, tell me what happened using the buttons below.",
            Palette.Amber, Palette.AmberBg, Icons.Default.Call,
        )
        s.retry != null -> StatusView(
            "Nobody reached yet — calling again in ${fmtCountdown(secondsLeft(s.retry!!.dueAt, now))}",
            "Next: ${contactName(config, s.retry!!.contactId)}.",
            Palette.Amber, Palette.AmberBg, Icons.Default.HourglassTop,
        )
        else -> edu.aub.helpagent.core.policy.PolicyEngine(config).noCallReason(s)
            ?.let { StatusView("Nobody has confirmed help", it, Palette.Red, Palette.RedBg, Icons.Default.PhoneDisabled) }
            ?: StatusView("Trying to reach help", "Press “Call help” to try the next contact.", Palette.Amber, Palette.AmberBg, Icons.Default.Call)
    }
    HelpStatus.PENDING_NO_SIGNAL -> StatusView(
        "No phone signal",
        if (s.retryCancelledByUser) "Automatic calls are paused. You can try again when the signal returns."
        else edu.aub.helpagent.core.policy.PolicyEngine(config).noCallReason(s)
            ?: "I’ll try to call when the signal returns.",
        Palette.Red, Palette.RedBg, Icons.Default.SignalCellularOff,
    )
    HelpStatus.REACHED_NOT_CONFIRMED -> StatusView(
        "Someone answered, but help is not confirmed",
        s.retry?.let { "I will try another contact in ${fmtCountdown(secondsLeft(it.dueAt, now))}." } ?: "Press “Call help” to try another contact.",
        Palette.Amber, Palette.AmberBg, Icons.Default.Warning,
    )
    HelpStatus.CONFIRMED -> StatusView(
        "Help is on the way",
        arrivalEstimate(s, now) + " Keep the person as they are and keep the way clear.",
        Palette.Green, Palette.GreenBg, Icons.Default.CheckCircle,
    )
}

private fun arrivalEstimate(state: IncidentState, now: Long): String {
    val eta = state.etaMin ?: return "Arrival time unknown."
    val reportedAt = state.contactAttempts.lastOrNull { it.result == edu.aub.helpagent.core.model.AttemptResult.ACCEPTED }?.endedAt
        ?: return "They said about $eta minutes."
    val remaining = secondsLeft(reportedAt + eta * 60_000L, now)
    return if (remaining > 0) "Estimated arrival in ${fmtCountdown(remaining)}." else "Estimated arrival time reached."
}

fun locationText(s: IncidentState): String = when (s.location.status) {
    LocationStatus.UNKNOWN -> "Location not known yet — tell me a nearby landmark"
    LocationStatus.GPS_FIX -> s.location.card?.text() ?: ("GPS position found" + (s.location.accuracyM?.let { " (±${it.toInt()} m)" } ?: ""))
    LocationStatus.USER_REPORTED -> "Near ${s.location.label ?: "the place you told me"}"
    LocationStatus.RESOLVED -> s.location.label ?: "Landmark found"
    LocationStatus.AMBIGUOUS -> "Which “${s.location.label ?: "place"}”? Please answer above"
}

/** Cards are placeholders; the notice prefix is shown as a small tag instead of as the first sentence. */
private val PLACEHOLDER_PREFIX = Regex("^\\s*PLACEHOLDER\\s*[–-]\\s*to be reviewed\\.?\\s*", RegexOption.IGNORE_CASE)
fun cardBody(text: String): String = text.replace(PLACEHOLDER_PREFIX, "")
fun isPlaceholder(text: String): Boolean = PLACEHOLDER_PREFIX.containsMatchIn(text)

fun attemptsSummary(s: IncidentState, maxAttempts: Int): String =
    "Calls made: ${s.contactAttempts.size} of $maxAttempts"

@Composable
fun RowSpaced(content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
