package edu.aub.helpagent.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * The illustrations of the step-by-step guides. Each one is a small looping animation drawn with
 * simple shapes: the person being helped is grey-blue, the helper is teal, and red marks where to
 * act or what not to do. Drawn in code so there are no image files and nothing to download.
 */

private val Patient = Color(0xFF546E7A)
private val PatientLight = Color(0xFF90A4AE)
private val Helper = Color(0xFF00796B)
private val Accent = Color(0xFFC62828)
private val Ground = Color(0xFFCFD8DC)
private val Water = Color(0xFF1E88E5)
private val Cloth = Color(0xFFFFFFFF)
private val ClothEdge = Color(0xFFB0BEC5)

/** Draws the named illustration. [beatMs] makes the motion follow a beat (compressions); [count] splits the loop into that many hits. */
@Composable
fun GuideVisual(visual: String, modifier: Modifier = Modifier, beatMs: Int? = null, count: Int? = null) {
    val loopMs = beatMs ?: ((count ?: 0) * 800).takeIf { it > 0 } ?: 2400
    val transition = rememberInfiniteTransition(label = visual)
    val t by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(loopMs, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Canvas(modifier.fillMaxSize()) {
        when (visual) {
            "tap_shout" -> tapShout(t)
            "kneel_beside" -> kneelBeside(t)
            "hands_on_chest" -> handsOnChest(t)
            "compressions" -> compressions(t)
            "breathing" -> breathing(t)
            "recovery_arm" -> recovery(Poses.back, Poses.arm, t)
            "recovery_cheek" -> recovery(Poses.arm, Poses.cheek, t)
            "recovery_knee" -> recovery(Poses.cheek, Poses.knee, t)
            "recovery_roll" -> recovery(Poses.knee, Poses.side, t)
            "recovery_final" -> { recovery(Poses.side, Poses.side, t); breathArcs(Offset(size.width * 0.62f, size.height * 0.16f), t) }
            "cough" -> cough(t)
            "back_blows" -> backBlows(t, count ?: 5)
            "abdominal_thrusts" -> thrusts(t, count ?: 5)
            "pressure" -> pressure(t)
            "more_cloth" -> moreCloth(t)
            "no_remove" -> noRemove(t)
            "clear_area" -> clearArea(t)
            "cushion_head" -> cushionHead(t)
            "no_mouth" -> noMouth(t)
            "clock" -> clock(t)
            "sit_rest" -> sitRest(t)
            "cool_water" -> coolWater(t)
            "remove_rings" -> removeRings(t)
            "cover_cloth" -> coverCloth(t)
            "no_ice" -> noIce(t)
            "keep_still" -> keepStill(t)
            "support_head" -> supportHead(t)
            "no_straighten" -> noStraighten(t)
            "support_limb" -> supportLimb(t)
            "lie_legs_up" -> legsUp(t)
            "blanket" -> blanket(t)
            "no_food" -> noFood(t)
            "tourniquet" -> tourniquet(t)
            "pressure_bandage" -> pressureBandage(t)
            "ice_cloth" -> iceCloth(t)
            "burn_size" -> burnSize(t)
            "no_restrain" -> noRestrain(t)
            "chew_tablet" -> chewTablet(t)
            "warning_signs" -> warningSigns(t)
            "limb_colour" -> limbColour(t)
            "leg_cross" -> legCross(t)
            "insulate" -> insulate(t)
            "warm_drink" -> warmDrink(t)
            "no_rub" -> noRub(t)
            "ask_dispatcher" -> askDispatcher(t)
            "stroke_face" -> strokeFace(t)
            "stroke_arms" -> strokeArms(t)
            "stroke_speech" -> strokeSpeech(t)
            // added with the Canadian Red Cross guide: allergy, asthma, diabetes, heat
            "epipen_thigh" -> epipenThigh(t)
            "inhaler_puff" -> inhalerPuff(t)
            "sweet_drink" -> sipDrink(t, sweet = true)
            "cool_drink" -> sipDrink(t, sweet = false)
            "shade_move" -> shadeMove(t)
            "cool_fan" -> coolFan(t)
            // poisoning, drowning, nosebleed, eye injury, bites and stings
            "move_away" -> moveAway(t)
            "check_label" -> checkLabel(t)
            "reach_pole" -> reachPole(t)
            "nose_pinch" -> nosePinch(t)
            "eye_flush" -> eyeFlush(t)
            "eye_cover" -> eyeCover(t)
            "scrape_stinger" -> scrapeStinger(t)
            else -> pulseCross(t)
        }
    }
}

/* ---------------- drawing helpers ---------------- */

private val DrawScope.u get() = size.height / 10f
private fun DrawScope.p(x: Float, y: Float) = Offset(size.width * x, size.height * y)
private fun DrawScope.limb(a: Offset, b: Offset, w: Float, c: Color) = drawLine(c, a, b, strokeWidth = w, cap = StrokeCap.Round)
private fun polar(from: Offset, deg: Float, len: Float) = Offset(from.x + len * cos(deg * PI / 180).toFloat(), from.y + len * sin(deg * PI / 180).toFloat())
private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
/** 0 -> 1 -> 0 over one loop. */
private fun wave(t: Float) = (0.5f - 0.5f * cos(2 * PI * t).toFloat())
/** Moves from 0 to 1 in the first 60% of the loop, then holds. */
private fun settle(t: Float) = (t / 0.6f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun DrawScope.ground(y: Float = 0.8f) = drawLine(Ground, p(0.06f, y), p(0.94f, y), strokeWidth = u * 0.18f, cap = StrokeCap.Round)

/** Someone lying on their back, seen from the side. [lift] raises the chest a little (breathing). */
private fun DrawScope.lying(lift: Float = 0f, squash: Float = 0f, legsUp: Float = 0f, color: Color = Patient) {
    val g = size.height * 0.8f
    drawCircle(color, u * 0.8f, Offset(size.width * 0.2f, g - u * 0.95f))
    limb(Offset(size.width * 0.31f, g - u * 0.85f - lift + squash), Offset(size.width * 0.56f, g - u * 0.85f - lift * 0.4f + squash * 0.4f), u * (1.6f - squash / u * 0.5f), color)
    val hip = Offset(size.width * 0.58f, g - u * 0.7f)
    val knee = Offset(size.width * 0.72f, g - u * 0.65f - legsUp * u * 1.4f)
    limb(hip, knee, u * 1.0f, color); limb(knee, Offset(size.width * 0.87f, g - u * 0.55f - legsUp * u * 2.4f), u * 0.9f, color)
}

/** Someone kneeling beside the chest, arms straight down. [down] is how far the shoulders drop while pushing. */
private fun DrawScope.kneeling(down: Float = 0f, handsAt: Offset? = null, alpha: Float = 1f, shift: Float = 0f) {
    val g = size.height * 0.8f
    val c = Helper.copy(alpha = alpha)
    val x = size.width * 0.43f + shift
    val hip = Offset(x + u * 2.2f, g - u * 2.0f)
    val shoulder = Offset(x + u * 0.5f, g - u * 4.6f + down)
    limb(Offset(x + u * 0.7f, g - u * 0.4f), hip, u * 1.0f, c)                      // thigh, knee on the ground
    limb(Offset(x + u * 0.7f, g - u * 0.4f), Offset(x + u * 3.0f, g - u * 0.4f), u * 0.9f, c) // shin
    limb(hip, shoulder, u * 1.5f, c)                                               // back
    drawCircle(c, u * 0.8f, Offset(shoulder.x - u * 0.2f, shoulder.y - u * 1.3f))  // head
    handsAt?.let { limb(shoulder, it, u * 0.7f, c) }                                // straight arms
}

private fun DrawScope.ring(center: Offset, r: Float, a: Float, color: Color = Accent) = drawCircle(color.copy(alpha = a.coerceIn(0f, 1f)), r, center, style = Stroke(width = u * 0.16f))
private fun DrawScope.rings(center: Offset, t: Float, color: Color = Accent) { for (i in 0..1) { val k = (t + i * 0.5f) % 1f; ring(center, u * (0.6f + k * 1.6f), 1f - k, color) } }

private fun DrawScope.arrow(from: Offset, to: Offset, color: Color = Accent, w: Float = u * 0.28f) {
    drawLine(color, from, to, strokeWidth = w, cap = StrokeCap.Round)
    val ang = Math.toDegrees(kotlin.math.atan2((to.y - from.y).toDouble(), (to.x - from.x).toDouble())).toFloat()
    drawLine(color, to, polar(to, ang + 150, u * 0.8f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, to, polar(to, ang - 150, u * 0.8f), strokeWidth = w, cap = StrokeCap.Round)
}

/** A red "do not" cross over something. */
private fun DrawScope.forbidden(center: Offset, r: Float, t: Float) {
    val a = 0.7f + 0.3f * wave(t)
    drawCircle(Accent.copy(alpha = a), r, center, style = Stroke(width = u * 0.35f))
    drawLine(Accent.copy(alpha = a), polar(center, 225f, r), polar(center, 45f, r), strokeWidth = u * 0.35f, cap = StrokeCap.Round)
}

private fun DrawScope.breathArcs(at: Offset, t: Float) {
    for (i in 0..2) { val k = (t + i / 3f) % 1f; drawArc(Water.copy(alpha = 1f - k), -40f, 80f, false, Offset(at.x - u * (0.4f + k * 1.6f), at.y - u * (0.4f + k * 1.6f)), Size(u * (0.8f + k * 3.2f), u * (0.8f + k * 3.2f)), style = Stroke(u * 0.16f, cap = StrokeCap.Round)) }
}

/* ---------------- CPR ---------------- */

private fun DrawScope.tapShout(t: Float) {
    ground(); lying()
    val tap = wave((t * 2f) % 1f)
    val shoulder = Offset(size.width * 0.33f, size.height * 0.8f - u * 1.7f - (1 - tap) * u * 0.6f)
    kneeling(handsAt = shoulder)
    rings(Offset(size.width * 0.33f, size.height * 0.8f - u * 1.6f), (t * 2f) % 1f)
    // shouting
    for (i in 0..2) { val k = (t + i / 3f) % 1f; drawArc(Helper.copy(alpha = 1f - k), 150f, 60f, false, Offset(size.width * 0.43f - u * (1.2f + k * 1.5f), size.height * 0.8f - u * (6.2f + k * 1.5f)), Size(u * (2.4f + k * 3f), u * (2.4f + k * 3f)), style = Stroke(u * 0.16f, cap = StrokeCap.Round)) }
}

private fun DrawScope.kneelBeside(t: Float) {
    ground(); lying()
    val s = settle(t)
    kneeling(alpha = 0.3f + 0.7f * s, shift = (1 - s) * u * 3f, handsAt = null)
    // firm, flat surface
    drawLine(Helper.copy(alpha = 0.6f), p(0.14f, 0.87f), p(0.9f, 0.87f), strokeWidth = u * 0.12f, cap = StrokeCap.Round)
}

/** Looking down at the chest: where the hands go. */
private fun DrawScope.handsOnChest(t: Float) {
    val c = p(0.5f, 0.52f)
    drawRoundRect(PatientLight, Offset(c.x - u * 3.2f, c.y - u * 3.6f), Size(u * 6.4f, u * 7.4f), CornerRadius(u * 2.2f, u * 2.2f))
    drawCircle(Patient, u * 1.3f, Offset(c.x, c.y - u * 4.2f))
    // centre of the chest
    drawLine(Color.White.copy(alpha = 0.9f), Offset(c.x, c.y - u * 2.6f), Offset(c.x, c.y + u * 1.6f), strokeWidth = u * 0.1f)
    rings(c, t)
    val s = settle(t)
    // first hand, then the second on top
    drawRoundRect(Helper, Offset(c.x - u * 1.5f, c.y - u * 0.7f), Size(u * 3.0f, u * 1.5f), CornerRadius(u * 0.7f, u * 0.7f))
    drawRoundRect(Helper.copy(alpha = 0.55f + 0.45f * s), Offset(c.x - u * 1.5f + (1 - s) * u * 3.5f, c.y - u * 0.9f - (1 - s) * u * 1.5f), Size(u * 3.0f, u * 1.5f), CornerRadius(u * 0.7f, u * 0.7f))
}

/** One push per loop: quick down, slower release. The loop length is the beat. */
private fun DrawScope.compressions(t: Float) {
    val press = if (t < 0.4f) t / 0.4f else 1f - (t - 0.4f) / 0.6f
    val depth = press * u * 0.6f
    ground(); lying(squash = depth)
    val chest = Offset(size.width * 0.43f, size.height * 0.8f - u * 1.75f + depth)
    kneeling(down = depth, handsAt = chest)
    drawRoundRect(Helper, Offset(chest.x - u * 0.7f, chest.y - u * 0.3f), Size(u * 1.4f, u * 0.6f), CornerRadius(u * 0.3f, u * 0.3f))
    ring(chest, u * (0.8f + press * 1.4f), 1f - press)
    arrow(Offset(size.width * 0.16f, size.height * 0.18f), Offset(size.width * 0.16f, size.height * 0.18f + u * (1.2f + press * 0.8f)))
}

private fun DrawScope.breathing(t: Float) {
    ground(); lying(lift = wave(t) * u * 0.35f)
    breathArcs(Offset(size.width * 0.22f, size.height * 0.8f - u * 2.2f), t)
    // watch the chest
    arrow(Offset(size.width * 0.44f, size.height * 0.22f), Offset(size.width * 0.44f, size.height * 0.8f - u * 2.6f), Helper)
}

/* ---------------- recovery position (seen from above) ---------------- */

/** Angles in degrees: 0 = to the right, 90 = towards the feet, 180 = left, 270 = towards the head. */
private data class Pose(
    val rArm: Pair<Float, Float>, val lArm: Pair<Float, Float>, val rLeg: Pair<Float, Float>, val lLeg: Pair<Float, Float>,
    val width: Float = 1f, val shift: Float = 0f, val face: Float = 0f,
)

private object Poses {
    val back = Pose(80f to 90f, 100f to 90f, 88f to 90f, 92f to 90f)
    val arm = back.copy(rArm = 0f to 270f)
    val cheek = arm.copy(lArm = 5f to 285f)
    val knee = cheek.copy(lLeg = 140f to 55f)
    val side = knee.copy(lLeg = 35f to 125f, lArm = 0f to 280f, width = 0.62f, shift = 0.7f, face = 1f)
}

private fun mix(a: Pair<Float, Float>, b: Pair<Float, Float>, t: Float) = lerp(a.first, b.first, t) to lerp(a.second, b.second, t)

private fun DrawScope.recovery(from: Pose, to: Pose, t: Float) {
    val s = settle(t)
    val pose = Pose(mix(from.rArm, to.rArm, s), mix(from.lArm, to.lArm, s), mix(from.rLeg, to.rLeg, s), mix(from.lLeg, to.lLeg, s), lerp(from.width, to.width, s), lerp(from.shift, to.shift, s), lerp(from.face, to.face, s))
    val cx = size.width * 0.44f + pose.shift * u
    val tw = u * 2.2f * pose.width
    // mat
    drawRoundRect(Ground.copy(alpha = 0.5f), p(0.14f, 0.04f), Size(size.width * 0.72f, size.height * 0.92f), CornerRadius(u, u))
    val shoulderY = size.height * 0.29f; val hipY = size.height * 0.52f
    // the leg and arm that end up underneath are drawn first
    val rHip = Offset(cx + tw * 0.25f, hipY); val lHip = Offset(cx - tw * 0.25f, hipY)
    val rKnee = polar(rHip, pose.rLeg.first, u * 1.65f); limb(rHip, rKnee, u * 0.95f, PatientLight); limb(rKnee, polar(rKnee, pose.rLeg.second, u * 1.65f), u * 0.85f, PatientLight)
    val rSh = Offset(cx + tw * 0.45f, shoulderY)
    val rElbow = polar(rSh, pose.rArm.first, u * 1.5f); limb(rSh, rElbow, u * 0.7f, PatientLight); limb(rElbow, polar(rElbow, pose.rArm.second, u * 1.4f), u * 0.65f, PatientLight)
    limb(Offset(cx, shoulderY), Offset(cx, hipY), tw, Patient)
    drawCircle(Patient, u * 0.85f, Offset(cx + pose.face * u * 0.15f, size.height * 0.155f))
    drawCircle(Color.White, u * 0.16f, Offset(cx + pose.face * u * 0.6f, size.height * 0.155f)) // which way the face looks
    val lKnee = polar(lHip, pose.lLeg.first, u * 1.65f); limb(lHip, lKnee, u * 0.95f, Patient); limb(lKnee, polar(lKnee, pose.lLeg.second, u * 1.65f), u * 0.85f, Patient)
    val lSh = Offset(cx - tw * 0.45f, shoulderY)
    val lElbow = polar(lSh, pose.lArm.first, u * 1.5f); limb(lSh, lElbow, u * 0.7f, Patient); val lHand = polar(lElbow, pose.lArm.second, u * 1.4f); limb(lElbow, lHand, u * 0.65f, Patient)
    // the part that moves in this step is marked while it moves
    if (from != to && s < 1f) {
        val moving = when { from.rArm != to.rArm -> polar(rElbow, pose.rArm.second, u * 1.4f); from.lLeg != to.lLeg -> lKnee; else -> lHand }
        ring(moving, u * (0.7f + (1 - s) * 0.8f), 1f)
    }
    // you kneel on this side
    drawCircle(Helper, u * 0.55f, p(0.86f, 0.5f))
}

/* ---------------- choking ---------------- */

/** Someone standing, seen from the side, leaning forward by [lean] degrees. Returns where the back, belly and mouth are. */
private fun DrawScope.standing(x: Float, lean: Float, color: Color = Patient, drawArm: Boolean = true): Triple<Offset, Offset, Offset> {
    val g = size.height * 0.86f
    val hip = Offset(x, g - u * 3.6f)
    limb(Offset(x, g), hip, u * 1.1f, color)
    val shoulder = polar(hip, 270f + lean, u * 2.8f)
    limb(hip, shoulder, u * 1.6f, color)
    val head = polar(shoulder, 270f + lean, u * 1.4f)
    drawCircle(color, u * 0.85f, head)
    if (drawArm) limb(shoulder, polar(shoulder, 90f + lean * 0.5f, u * 2.2f), u * 0.6f, color)
    val mid = Offset((hip.x + shoulder.x) / 2, (hip.y + shoulder.y) / 2)
    return Triple(polar(mid, 180f + lean, u * 0.8f), polar(mid, lean, u * 0.8f), polar(head, lean, u * 0.9f))
}

private fun DrawScope.cough(t: Float) {
    ground(0.86f)
    val (_, _, mouth) = standing(size.width * 0.4f, 12f)
    for (i in 0..2) { val k = (t * 2f + i / 3f) % 1f; drawArc(Accent.copy(alpha = 1f - k), -35f, 70f, false, Offset(mouth.x - u * (0.3f + k * 1.8f), mouth.y - u * (0.3f + k * 1.8f)), Size(u * (0.6f + k * 3.6f), u * (0.6f + k * 3.6f)), style = Stroke(u * 0.18f, cap = StrokeCap.Round)) }
}

private fun DrawScope.backBlows(t: Float, count: Int) {
    ground(0.86f)
    val (back, _, _) = standing(size.width * 0.56f, 38f)
    val hit = wave((t * count) % 1f)
    val helperX = size.width * 0.3f
    val g = size.height * 0.86f
    limb(Offset(helperX, g), Offset(helperX, g - u * 3.6f), u * 1.1f, Helper)
    val sh = Offset(helperX + u * 0.2f, g - u * 6.3f)
    limb(Offset(helperX, g - u * 3.6f), sh, u * 1.6f, Helper); drawCircle(Helper, u * 0.85f, Offset(sh.x, sh.y - u * 1.4f))
    val hand = Offset(lerp(back.x - u * 2.2f, back.x, hit), lerp(back.y - u * 1.6f, back.y, hit))
    limb(sh, hand, u * 0.7f, Helper)
    drawCircle(Helper, u * 0.45f, hand)
    if (hit > 0.75f) rings(back, (hit - 0.75f) * 4f)
}

private fun DrawScope.thrusts(t: Float, count: Int) {
    ground(0.86f)
    val x = size.width * 0.52f
    val (_, belly, _) = standing(x, 6f, drawArm = false)
    val pull = wave((t * count) % 1f)
    val g = size.height * 0.86f
    // helper behind, arms around
    val hx = x - u * 1.7f
    limb(Offset(hx, g), Offset(hx, g - u * 3.6f), u * 1.1f, Helper)
    val sh = Offset(hx + u * 0.2f, g - u * 6.3f)
    limb(Offset(hx, g - u * 3.6f), sh, u * 1.6f, Helper); drawCircle(Helper, u * 0.85f, Offset(sh.x - u * 0.1f, sh.y - u * 1.4f))
    val fist = Offset(belly.x - pull * u * 0.5f, belly.y + u * 0.3f - pull * u * 0.5f)
    limb(sh, fist, u * 0.7f, Helper); drawCircle(Helper, u * 0.5f, fist)
    arrow(Offset(belly.x + u * 2.4f, belly.y + u * 1.0f), Offset(belly.x + u * 2.4f - u * (0.6f + pull * 0.8f), belly.y + u * 1.0f - u * (0.6f + pull * 0.8f)))
}

/* ---------------- bleeding ---------------- */

private fun DrawScope.forearm(y: Float = 0.55f) = limb(p(0.12f, y), p(0.88f, y), u * 2.4f, PatientLight)

private fun DrawScope.pressure(t: Float) {
    forearm(); val c = p(0.5f, 0.55f)
    drawCircle(Accent, u * 0.7f, c)
    val press = wave(t)
    drawRoundRect(Cloth, Offset(c.x - u * 1.6f, c.y - u * 1.1f), Size(u * 3.2f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(ClothEdge, Offset(c.x - u * 1.6f, c.y - u * 1.1f), Size(u * 3.2f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f), style = Stroke(u * 0.08f))
    drawRoundRect(Helper, Offset(c.x - u * 1.3f, c.y - u * 0.9f - (1 - press) * u * 0.5f), Size(u * 2.6f, u * 1.6f), CornerRadius(u * 0.7f, u * 0.7f))
    limb(Offset(c.x, c.y - u * 0.9f - (1 - press) * u * 0.5f), Offset(c.x + u * 0.6f, size.height * 0.08f), u * 1.2f, Helper)
    arrow(Offset(c.x - u * 3.2f, size.height * 0.12f), Offset(c.x - u * 3.2f, size.height * 0.12f + u * (1.4f + press * 0.8f)))
    ring(c, u * (1.9f + press * 0.9f), 1f - press)
}

private fun DrawScope.moreCloth(t: Float) {
    forearm(0.62f); val c = p(0.5f, 0.62f)
    drawRoundRect(Color(0xFFEF9A9A), Offset(c.x - u * 1.6f, c.y - u * 1.3f), Size(u * 3.2f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f))
    val s = settle(t)
    drawRoundRect(Cloth, Offset(c.x - u * 1.7f, c.y - u * 1.7f - (1 - s) * u * 3f), Size(u * 3.4f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(ClothEdge, Offset(c.x - u * 1.7f, c.y - u * 1.7f - (1 - s) * u * 3f), Size(u * 3.4f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f), style = Stroke(u * 0.08f))
    if (s < 1f) arrow(Offset(c.x + u * 2.8f, size.height * 0.1f), Offset(c.x + u * 2.8f, size.height * 0.1f + u * 1.8f), Helper)
}

private fun DrawScope.noRemove(t: Float) {
    forearm(); val c = p(0.5f, 0.55f)
    drawCircle(Accent, u * 0.6f, c)
    limb(Offset(c.x, c.y), Offset(c.x + u * 0.5f, c.y - u * 2.6f), u * 0.4f, Color(0xFF37474F)) // the object
    forbidden(Offset(c.x + u * 0.25f, c.y - u * 1.6f), u * 2.0f, t)
}

/* ---------------- seizure ---------------- */

private fun DrawScope.clearArea(t: Float) {
    ground(); lying()
    val k = settle(t)
    val g = size.height * 0.8f
    drawRoundRect(Color(0xFF8D6E63), Offset(lerp(size.width * 0.30f, size.width * 0.06f, k), g - u * 4.4f), Size(u * 1.6f, u * 1.6f), CornerRadius(u * 0.2f, u * 0.2f))
    drawRoundRect(Color(0xFF8D6E63), Offset(lerp(size.width * 0.62f, size.width * 0.84f, k), g - u * 4.8f), Size(u * 1.4f, u * 2.0f), CornerRadius(u * 0.2f, u * 0.2f))
    arrow(Offset(size.width * 0.34f, g - u * 5.6f), Offset(size.width * 0.2f, g - u * 5.6f)); arrow(Offset(size.width * 0.62f, g - u * 5.8f), Offset(size.width * 0.78f, g - u * 5.8f))
}

private fun DrawScope.cushionHead(t: Float) {
    ground()
    val s = settle(t); val g = size.height * 0.8f
    drawRoundRect(Helper, Offset(lerp(-u * 2f, size.width * 0.11f, s), g - u * 0.7f), Size(u * 3.0f, u * 0.75f), CornerRadius(u * 0.4f, u * 0.4f))
    lying()
    ring(Offset(size.width * 0.2f, g - u * 0.95f), u * 1.5f, 0.3f + 0.7f * wave(t))
}

private fun DrawScope.face(c: Offset) { drawCircle(PatientLight, u * 3.0f, c); drawCircle(Patient, u * 0.3f, Offset(c.x - u * 1.0f, c.y - u * 0.7f)); drawCircle(Patient, u * 0.3f, Offset(c.x + u * 1.0f, c.y - u * 0.7f)) }

private fun DrawScope.noMouth(t: Float) {
    val c = p(0.5f, 0.5f); face(c)
    drawOval(Patient, Offset(c.x - u * 0.8f, c.y + u * 0.9f), Size(u * 1.6f, u * 0.9f))
    forbidden(Offset(c.x, c.y + u * 1.35f), u * 1.5f, t)
}

private fun DrawScope.clock(t: Float) {
    val c = p(0.5f, 0.5f)
    drawCircle(Color.White, u * 3.4f, c); drawCircle(Patient, u * 3.4f, c, style = Stroke(u * 0.35f))
    for (i in 0 until 12) drawLine(Patient, polar(c, i * 30f, u * 2.7f), polar(c, i * 30f, u * 3.1f), strokeWidth = u * 0.14f, cap = StrokeCap.Round)
    limb(c, polar(c, 300f, u * 1.7f), u * 0.3f, Patient)
    rotate(t * 360f, c) { limb(c, Offset(c.x, c.y - u * 2.5f), u * 0.2f, Accent) }
    drawCircle(Accent, u * 0.3f, c)
}

/* ---------------- sitting, legs up, warmth ---------------- */

private fun DrawScope.sitRest(t: Float) {
    ground()
    val g = size.height * 0.8f
    // something to lean on
    limb(Offset(size.width * 0.3f, g), Offset(size.width * 0.24f, g - u * 5.4f), u * 0.5f, Ground)
    val hip = Offset(size.width * 0.38f, g - u * 0.7f)
    val shoulder = Offset(size.width * 0.31f, g - u * 3.8f - wave(t) * u * 0.12f)
    limb(hip, shoulder, u * 1.6f, Patient); drawCircle(Patient, u * 0.85f, Offset(shoulder.x - u * 0.2f, shoulder.y - u * 1.4f))
    val knee = Offset(size.width * 0.55f, g - u * 2.3f)
    limb(hip, knee, u * 1.05f, Patient); limb(knee, Offset(size.width * 0.66f, g - u * 0.4f), u * 0.95f, Patient)
    breathArcs(Offset(shoulder.x + u * 0.8f, shoulder.y - u * 1.4f), t)
}

private fun DrawScope.legsUp(t: Float) {
    ground()
    val up = settle(t)
    val g = size.height * 0.8f
    drawRoundRect(Helper, Offset(size.width * 0.68f, g - u * 2.2f * up - u * 0.1f), Size(u * 3.2f, u * 2.2f * up + u * 0.1f), CornerRadius(u * 0.3f, u * 0.3f))
    lying(legsUp = up)
    if (up < 1f) arrow(Offset(size.width * 0.9f, g - u * 1.0f), Offset(size.width * 0.9f, g - u * 3.4f), Helper)
}

private fun DrawScope.blanket(t: Float) {
    ground(); lying()
    val s = settle(t); val g = size.height * 0.8f
    val right = lerp(size.width * 0.9f, size.width * 0.28f, s)
    drawRoundRect(Helper.copy(alpha = 0.9f), Offset(right, g - u * 1.9f), Size(size.width * 0.9f - right, u * 1.9f), CornerRadius(u * 0.6f, u * 0.6f))
    // something underneath, off the cold ground
    drawLine(Helper, p(0.14f, 0.84f), p(0.9f, 0.84f), strokeWidth = u * 0.3f, cap = StrokeCap.Round)
}

private fun DrawScope.keepStill(t: Float) {
    ground(); lying()
    val g = size.height * 0.8f; val a = 0.4f + 0.6f * wave(t)
    // brackets around the whole person: do not move
    val l = size.width * 0.08f; val r = size.width * 0.92f; val top = g - u * 3.2f; val w = u * 0.3f
    for ((x, d) in listOf(l to 1f, r to -1f)) {
        drawLine(Accent.copy(alpha = a), Offset(x, top), Offset(x, g + u * 0.5f), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(Accent.copy(alpha = a), Offset(x, top), Offset(x + d * u, top), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(Accent.copy(alpha = a), Offset(x, g + u * 0.5f), Offset(x + d * u, g + u * 0.5f), strokeWidth = w, cap = StrokeCap.Round)
    }
}

private fun DrawScope.supportHead(t: Float) {
    ground(); lying()
    val g = size.height * 0.8f; val head = Offset(size.width * 0.2f, g - u * 0.95f)
    val s = settle(t)
    // two hands, one on each side of the head
    drawRoundRect(Helper, Offset(head.x - u * 0.6f, lerp(head.y - u * 3.2f, head.y - u * 1.75f, s)), Size(u * 1.2f, u * 0.8f), CornerRadius(u * 0.4f, u * 0.4f))
    drawRoundRect(Helper, Offset(lerp(-u * 2f, head.x - u * 2.0f, s), head.y - u * 0.5f), Size(u * 1.1f, u * 1.0f), CornerRadius(u * 0.4f, u * 0.4f))
    ring(head, u * 1.6f, 0.3f + 0.7f * wave(t), Helper)
}

/* ---------------- burns ---------------- */

private fun DrawScope.hand(c: Offset, color: Color = PatientLight) {
    drawRoundRect(color, Offset(c.x - u * 1.5f, c.y - u * 0.3f), Size(u * 3.0f, u * 2.6f), CornerRadius(u * 0.9f, u * 0.9f))
    for (i in 0..3) limb(Offset(c.x - u * 1.1f + i * u * 0.75f, c.y - u * 0.1f), Offset(c.x - u * 1.1f + i * u * 0.75f, c.y - u * 2.0f), u * 0.62f, color)
    limb(Offset(c.x + u * 1.5f, c.y + u * 1.0f), Offset(c.x + u * 2.6f, c.y + u * 0.2f), u * 0.62f, color)
}

private fun DrawScope.coolWater(t: Float) {
    val c = p(0.5f, 0.62f)
    // tap
    limb(p(0.5f, 0.02f), p(0.5f, 0.14f), u * 0.9f, Patient); limb(p(0.36f, 0.06f), p(0.64f, 0.06f), u * 0.5f, Patient)
    hand(c); drawCircle(Accent.copy(alpha = 0.7f), u * 0.75f, Offset(c.x, c.y + u * 0.9f))
    for (i in 0..5) {
        val k = (t * 2f + i / 6f) % 1f
        val x = c.x + (i % 3 - 1) * u * 0.5f
        drawLine(Water.copy(alpha = 1f - k * 0.5f), Offset(x, lerp(size.height * 0.16f, c.y - u * 0.2f, k)), Offset(x, lerp(size.height * 0.16f, c.y - u * 0.2f, k) + u * 0.7f), strokeWidth = u * 0.28f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.removeRings(t: Float) {
    val c = p(0.5f, 0.62f); hand(c)
    val s = settle(t)
    val x = c.x - u * 0.35f
    drawOval(Color(0xFFF9A825), Offset(x - u * 0.5f, lerp(c.y - u * 1.0f, c.y - u * 3.8f, s)), Size(u * 1.0f, u * 0.5f), style = Stroke(u * 0.22f))
    arrow(Offset(c.x + u * 2.6f, c.y - u * 1.2f), Offset(c.x + u * 2.6f, c.y - u * 3.4f), Helper)
}

private fun DrawScope.coverCloth(t: Float) {
    val c = p(0.5f, 0.66f); hand(c); drawCircle(Accent.copy(alpha = 0.7f), u * 0.75f, Offset(c.x, c.y + u * 0.9f))
    val s = settle(t)
    val y = lerp(-u * 3f, c.y - u * 0.4f, s)
    drawRoundRect(Cloth.copy(alpha = 0.92f), Offset(c.x - u * 2.2f, y), Size(u * 4.4f, u * 3.0f), CornerRadius(u * 0.4f, u * 0.4f))
    drawRoundRect(ClothEdge, Offset(c.x - u * 2.2f, y), Size(u * 4.4f, u * 3.0f), CornerRadius(u * 0.4f, u * 0.4f), style = Stroke(u * 0.1f))
}

private fun DrawScope.noIce(t: Float) {
    // an ice cube and a tube of cream, both crossed out
    val a = p(0.3f, 0.5f); val b = p(0.7f, 0.5f)
    drawRoundRect(Color(0xFFB3E5FC), Offset(a.x - u * 1.2f, a.y - u * 1.2f), Size(u * 2.4f, u * 2.4f), CornerRadius(u * 0.4f, u * 0.4f))
    drawRoundRect(Water, Offset(a.x - u * 1.2f, a.y - u * 1.2f), Size(u * 2.4f, u * 2.4f), CornerRadius(u * 0.4f, u * 0.4f), style = Stroke(u * 0.14f))
    drawRoundRect(Color(0xFFFFE082), Offset(b.x - u * 0.8f, b.y - u * 1.5f), Size(u * 1.6f, u * 2.6f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Patient, Offset(b.x - u * 0.45f, b.y + u * 1.1f), Size(u * 0.9f, u * 0.6f), CornerRadius(u * 0.15f, u * 0.15f))
    forbidden(a, u * 2.1f, t); forbidden(b, u * 2.1f, (t + 0.5f) % 1f)
}

/* ---------------- broken bones ---------------- */

private fun DrawScope.bentLimb(): Offset {
    val a = p(0.14f, 0.6f); val m = p(0.52f, 0.52f); val b = p(0.86f, 0.68f)
    limb(a, m, u * 2.0f, PatientLight); limb(m, b, u * 2.0f, PatientLight)
    return m
}

private fun DrawScope.noStraighten(t: Float) {
    val m = bentLimb()
    // the wrong idea: pulling it straight
    drawLine(Accent.copy(alpha = 0.5f), p(0.14f, 0.3f), p(0.86f, 0.3f), strokeWidth = u * 0.2f, cap = StrokeCap.Round)
    forbidden(Offset(m.x, size.height * 0.3f), u * 1.5f, t)
    ring(m, u * 1.8f, 0.3f + 0.7f * wave(t))
}

private fun DrawScope.supportLimb(t: Float) {
    val s = settle(t)
    // padding slides in underneath, hands hold either side
    drawRoundRect(Helper.copy(alpha = 0.85f), Offset(size.width * 0.2f, lerp(size.height * 1.1f, size.height * 0.68f, s)), Size(size.width * 0.6f, u * 1.3f), CornerRadius(u * 0.6f, u * 0.6f))
    val m = bentLimb()
    drawRoundRect(Helper, Offset(m.x - u * 4.2f, size.height * 0.5f), Size(u * 1.2f, u * 1.8f), CornerRadius(u * 0.5f, u * 0.5f))
    drawRoundRect(Helper, Offset(m.x + u * 3.0f, size.height * 0.56f), Size(u * 1.2f, u * 1.8f), CornerRadius(u * 0.5f, u * 0.5f))
}

/* ---------------- added with the 2024 AHA / Red Cross first-aid guideline ---------------- */

/** Smooth 0 -> 1 between [from] and [to] of the loop. */
private fun phase(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** Limb bleeding that pressure did not stop: a wide band goes on above the wound (towards the body) and is twisted tight; the bleeding stops. */
private fun DrawScope.tourniquet(t: Float) {
    // the body is on the left, so "above the wound" is to its left
    drawRoundRect(Patient, p(0.0f, 0.3f), Size(size.width * 0.1f, size.height * 0.5f), CornerRadius(u * 0.8f, u * 0.8f))
    forearm(); val wound = p(0.7f, 0.55f)
    val on = phase(t, 0f, 0.25f); val tight = phase(t, 0.3f, 0.75f)
    drawCircle(Accent, u * 0.7f, wound)
    if (tight < 1f) rings(wound, (t * 2f) % 1f) else ring(wound, u * 0.9f, 0.25f, Helper)
    val bx = size.width * 0.42f; val by = lerp(size.height * 0.1f, wound.y, on)
    // a wide band: at least 5 cm
    drawRoundRect(Helper, Offset(bx - u * 0.6f, by - u * 1.5f), Size(u * 1.2f, u * 3.0f), CornerRadius(u * 0.3f, u * 0.3f))
    // the stick that is twisted to tighten it
    rotate(tight * 540f, Offset(bx, by - u * 1.9f)) { limb(Offset(bx - u * 1.3f, by - u * 1.9f), Offset(bx + u * 1.3f, by - u * 1.9f), u * 0.35f, Patient) }
    if (on < 1f) arrow(Offset(bx, size.height * 0.02f), Offset(bx, by - u * 2.4f), Helper)
}

/** Once the bleeding has stopped: a bandage wrapped firmly over the cloth. */
private fun DrawScope.pressureBandage(t: Float) {
    forearm(); val c = p(0.5f, 0.55f)
    drawRoundRect(Cloth, Offset(c.x - u * 1.6f, c.y - u * 1.1f), Size(u * 3.2f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(ClothEdge, Offset(c.x - u * 1.6f, c.y - u * 1.1f), Size(u * 3.2f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f), style = Stroke(u * 0.08f))
    val turns = (phase(t, 0f, 0.8f) * 6).toInt()
    for (i in 0 until turns) {
        val x = c.x - u * 3.0f + i * u * 1.2f
        limb(Offset(x, c.y + u * 1.25f), Offset(x + u * 1.0f, c.y - u * 1.25f), u * 0.75f, Color(0xFFE0F2F1))
        limb(Offset(x, c.y + u * 1.25f), Offset(x + u * 1.0f, c.y - u * 1.25f), u * 0.12f, Helper)
    }
}

/** No running water, small burn, skin not broken: ice wrapped in a cloth, never bare. */
private fun DrawScope.iceCloth(t: Float) {
    val c = p(0.5f, 0.66f); hand(c); drawCircle(Accent.copy(alpha = 0.5f), u * 0.75f, Offset(c.x, c.y + u * 0.9f))
    val y = lerp(size.height * 0.02f, c.y - u * 0.5f, phase(t, 0f, 0.55f))
    drawRoundRect(Cloth, Offset(c.x - u * 1.9f, y), Size(u * 3.8f, u * 2.4f), CornerRadius(u * 0.9f, u * 0.9f))
    drawRoundRect(ClothEdge, Offset(c.x - u * 1.9f, y), Size(u * 3.8f, u * 2.4f), CornerRadius(u * 0.9f, u * 0.9f), style = Stroke(u * 0.1f))
    // the ice inside, showing at the fold
    drawRoundRect(Color(0xFFB3E5FC), Offset(c.x - u * 0.7f, y - u * 0.5f), Size(u * 1.4f, u * 1.0f), CornerRadius(u * 0.2f, u * 0.2f))
    drawRoundRect(Water, Offset(c.x - u * 0.7f, y - u * 0.5f), Size(u * 1.4f, u * 1.0f), CornerRadius(u * 0.2f, u * 0.2f), style = Stroke(u * 0.1f))
    limb(Offset(c.x - u * 1.9f, y + u * 0.2f), Offset(c.x + u * 1.9f, y + u * 0.2f), u * 0.1f, ClothEdge)
}

/** Bigger than their palm (or on the face, hands, feet, genitals): it needs to be checked. */
private fun DrawScope.burnSize(t: Float) {
    limb(p(0.06f, 0.55f), p(0.94f, 0.55f), u * 4.4f, PatientLight)
    val c = p(0.5f, 0.55f); val grow = wave(t)
    drawOval(Accent.copy(alpha = 0.75f), Offset(c.x - u * (1.0f + grow * 2.6f), c.y - u * (0.8f + grow * 0.9f)), Size(u * (2.0f + grow * 5.2f), u * (1.6f + grow * 1.8f)))
    // the size of the person's palm, for comparison
    drawRoundRect(Helper, Offset(c.x - u * 1.5f, c.y - u * 1.3f), Size(u * 3.0f, u * 2.6f), CornerRadius(u * 0.9f, u * 0.9f), style = Stroke(u * 0.2f))
    if (grow > 0.55f) rings(Offset(c.x, size.height * 0.18f), (t * 2f) % 1f)
}

/** Shaking: hands holding them down are crossed out. */
private fun DrawScope.noRestrain(t: Float) {
    ground(); lying(lift = sin(t * 2 * PI * 6).toFloat() * u * 0.18f)
    val g = size.height * 0.8f
    for (x in listOf(0.38f, 0.56f)) {
        drawRoundRect(Helper, Offset(size.width * x - u * 0.7f, g - u * 2.6f), Size(u * 1.4f, u * 0.8f), CornerRadius(u * 0.4f, u * 0.4f))
        limb(Offset(size.width * x, g - u * 2.4f), Offset(size.width * x + u * 0.5f, g - u * 5.2f), u * 0.6f, Helper)
    }
    forbidden(Offset(size.width * 0.47f, g - u * 3.0f), u * 2.6f, t)
}

/** A tablet goes to the mouth and is chewed. */
private fun DrawScope.chewTablet(t: Float) {
    val c = p(0.42f, 0.5f); face(c)
    val reach = phase(t, 0f, 0.4f)
    val chew = if (t > 0.45f) wave(((t - 0.45f) / 0.55f * 3f) % 1f) else 0f
    drawOval(Patient, Offset(c.x - u * 0.8f, c.y + u * 0.9f), Size(u * 1.6f, u * (0.35f + chew * 0.6f)))
    if (t < 0.45f) {
        val pill = Offset(lerp(size.width * 0.9f, c.x, reach), lerp(c.y + u * 3.2f, c.y + u * 1.2f, reach))
        drawRoundRect(Color.White, Offset(pill.x - u * 0.6f, pill.y - u * 0.35f), Size(u * 1.2f, u * 0.7f), CornerRadius(u * 0.35f, u * 0.35f))
        drawRoundRect(ClothEdge, Offset(pill.x - u * 0.6f, pill.y - u * 0.35f), Size(u * 1.2f, u * 0.7f), CornerRadius(u * 0.35f, u * 0.35f), style = Stroke(u * 0.08f))
    } else rings(Offset(c.x, c.y + u * 1.2f), (t * 2f) % 1f, Helper)
}

/** Danger signs: tell the helper (and the app) at once. */
private fun DrawScope.warningSigns(t: Float) {
    val c = p(0.5f, 0.52f); val k = 1f + 0.06f * wave(t)
    val tri = Path().apply { moveTo(c.x, c.y - u * 3.2f * k); lineTo(c.x + u * 3.4f * k, c.y + u * 2.6f * k); lineTo(c.x - u * 3.4f * k, c.y + u * 2.6f * k); close() }
    drawPath(tri, Accent)
    limb(Offset(c.x, c.y - u * 1.4f), Offset(c.x, c.y + u * 0.8f), u * 0.6f, Color.White)
    drawCircle(Color.White, u * 0.38f, Offset(c.x, c.y + u * 1.8f))
    rings(c, t)
}

/** Look at the hand or foot beyond the injury: blue, purple or pale is an emergency. */
private fun DrawScope.limbColour(t: Float) {
    val m = bentLimb(); val end = p(0.86f, 0.68f)
    val bad = wave(t)
    val col = Color(lerp(0.565f, 0.494f, bad), lerp(0.643f, 0.341f, bad), lerp(0.682f, 0.761f, bad))
    drawCircle(col, u * 1.5f, end)
    ring(end, u * 2.2f, 0.3f + 0.7f * bad)
    arrow(Offset(end.x - u * 1.2f, size.height * 0.12f), Offset(end.x - u * 0.4f, end.y - u * 2.0f), Helper)
    ring(m, u * 1.6f, 0.25f, PatientLight)
}

/** Sitting safely, legs crossed and squeezed hard. */
private fun DrawScope.legCross(t: Float) {
    ground()
    val g = size.height * 0.8f
    limb(Offset(size.width * 0.3f, g), Offset(size.width * 0.24f, g - u * 5.4f), u * 0.5f, Ground)
    val hip = Offset(size.width * 0.38f, g - u * 0.7f)
    val shoulder = Offset(size.width * 0.31f, g - u * 3.8f)
    limb(hip, shoulder, u * 1.6f, Patient); drawCircle(Patient, u * 0.85f, Offset(shoulder.x - u * 0.2f, shoulder.y - u * 1.4f))
    val squeeze = wave((t * 2f) % 1f)
    // the far leg, then the near leg crossing over it
    val k1 = Offset(size.width * 0.55f, g - u * 2.1f); limb(hip, k1, u * 1.0f, PatientLight); limb(k1, Offset(size.width * 0.62f, g - u * 0.3f), u * 0.9f, PatientLight)
    val k2 = Offset(size.width * 0.56f, g - u * 2.9f); limb(hip, k2, u * 1.05f, Patient); limb(k2, Offset(size.width * 0.72f, g - u * 1.6f), u * 0.95f, Patient)
    // muscles squeezed
    val thigh = Offset((hip.x + k2.x) / 2, (hip.y + k2.y) / 2)
    ring(thigh, u * (1.0f + squeeze * 0.9f), 1f - squeeze * 0.6f)
    arrow(Offset(thigh.x, thigh.y - u * 3.2f), Offset(thigh.x, thigh.y - u * (1.4f + squeeze * 0.4f)))
}

/** Covered, head and neck too, with something underneath and a wind-proof outer layer. */
private fun DrawScope.insulate(t: Float) {
    ground()
    val g = size.height * 0.8f
    drawLine(Helper, p(0.08f, 0.84f), p(0.92f, 0.84f), strokeWidth = u * 0.45f, cap = StrokeCap.Round) // insulation underneath
    lying()
    val s = phase(t, 0f, 0.5f)
    drawRoundRect(Helper.copy(alpha = 0.9f), Offset(size.width * 0.26f, g - u * 1.9f), Size(size.width * 0.66f, u * 1.9f), CornerRadius(u * 0.6f, u * 0.6f))
    // the head covered
    drawArc(Helper, 180f, 180f, true, Offset(size.width * 0.2f - u * 0.95f, g - u * 1.95f - (1 - s) * u * 2f), Size(u * 1.9f, u * 1.9f))
    // foil or plastic on the outside: the wind is stopped
    drawRoundRect(Color(0xFFB0BEC5), Offset(size.width * 0.25f, g - u * 2.1f), Size(size.width * 0.68f, u * 2.1f), CornerRadius(u * 0.7f, u * 0.7f), style = Stroke(u * 0.18f))
    for (i in 0..2) { val k = (t + i / 3f) % 1f; val y = g - u * (2.6f + i * 0.9f); drawLine(ClothEdge.copy(alpha = 1f - k), Offset(lerp(size.width, size.width * 0.75f, k), y), Offset(lerp(size.width, size.width * 0.75f, k) + u * 1.2f, y), strokeWidth = u * 0.18f, cap = StrokeCap.Round) }
}

/** Fully alert and can swallow: a warm, sweet drink. */
private fun DrawScope.warmDrink(t: Float) {
    val c = p(0.5f, 0.6f)
    val cup = Path().apply { moveTo(c.x - u * 1.6f, c.y - u * 1.8f); lineTo(c.x + u * 1.6f, c.y - u * 1.8f); lineTo(c.x + u * 1.2f, c.y + u * 2.0f); lineTo(c.x - u * 1.2f, c.y + u * 2.0f); close() }
    drawPath(cup, Color(0xFFFFCC80)); drawPath(cup, Color(0xFF8D6E63), style = Stroke(u * 0.18f))
    drawArc(Color(0xFF8D6E63), -90f, 180f, false, Offset(c.x + u * 1.0f, c.y - u * 1.0f), Size(u * 1.6f, u * 2.0f), style = Stroke(u * 0.3f))
    for (i in 0..2) {
        val k = (t + i / 3f) % 1f; val x = c.x + (i - 1) * u * 0.9f; val y = c.y - u * (2.2f + k * 2.6f)
        drawLine(Accent.copy(alpha = (1f - k) * 0.7f), Offset(x + sin(k * 2 * PI).toFloat() * u * 0.3f, y), Offset(x - sin(k * 2 * PI).toFloat() * u * 0.3f, y - u * 0.9f), strokeWidth = u * 0.2f, cap = StrokeCap.Round)
    }
}

/** Rubbing cold hands or feet is crossed out. */
private fun DrawScope.noRub(t: Float) {
    val c = p(0.5f, 0.62f); hand(c, Color(0xFFB0BEC5))
    val x = c.x + sin(t * 2 * PI * 3).toFloat() * u * 1.2f
    drawRoundRect(Helper, Offset(x - u * 1.3f, c.y - u * 0.8f), Size(u * 2.6f, u * 1.3f), CornerRadius(u * 0.6f, u * 0.6f))
    forbidden(Offset(c.x, c.y - u * 0.2f), u * 3.0f, t)
}

/** A phone with speech bubbles: ask the dispatcher before giving any medicine. */
private fun DrawScope.askDispatcher(t: Float) {
    val c = p(0.36f, 0.55f)
    drawRoundRect(Patient, Offset(c.x - u * 1.5f, c.y - u * 3.0f), Size(u * 3.0f, u * 6.0f), CornerRadius(u * 0.5f, u * 0.5f))
    drawRoundRect(Color.White, Offset(c.x - u * 1.2f, c.y - u * 2.4f), Size(u * 2.4f, u * 4.4f), CornerRadius(u * 0.2f, u * 0.2f))
    limb(Offset(c.x - u * 0.7f, c.y - u * 1.2f), Offset(c.x + u * 0.7f, c.y - u * 1.2f), u * 0.25f, Helper)
    limb(Offset(c.x - u * 0.7f, c.y - u * 0.4f), Offset(c.x + u * 0.4f, c.y - u * 0.4f), u * 0.25f, Helper)
    for (i in 0..1) {
        val k = phase((t + i * 0.5f) % 1f, 0f, 0.4f); val b = Offset(size.width * (0.64f + i * 0.12f), size.height * (0.32f + i * 0.28f))
        drawRoundRect((if (i == 0) Helper else Water).copy(alpha = k), Offset(b.x - u * 1.3f, b.y - u * 0.8f), Size(u * 2.6f, u * 1.6f), CornerRadius(u * 0.8f, u * 0.8f))
        for (j in 0..2) drawCircle(Color.White.copy(alpha = k), u * 0.2f, Offset(b.x - u * 0.7f + j * u * 0.7f, b.y))
    }
}

/** FAST, Face: asked to smile, one side of the mouth droops. */
private fun DrawScope.strokeFace(t: Float) {
    val c = p(0.5f, 0.5f); face(c)
    val droop = phase(t, 0.2f, 0.6f)
    val smile = Path().apply { moveTo(c.x - u * 1.4f, c.y + u * 1.0f + droop * u * 0.9f); quadraticTo(c.x, c.y + u * 2.0f + droop * u * 0.4f, c.x + u * 1.4f, c.y + u * 1.0f) }
    drawPath(smile, Patient, style = Stroke(u * 0.3f, cap = StrokeCap.Round))
    if (droop > 0.5f) ring(Offset(c.x - u * 1.3f, c.y + u * 1.4f), u * (0.8f + wave(t) * 0.5f), 1f)
}

/** FAST, Arms: both arms raised, one drifts down. */
private fun DrawScope.strokeArms(t: Float) {
    ground(0.9f)
    val g = size.height * 0.9f; val x = size.width * 0.5f
    limb(Offset(x, g), Offset(x, g - u * 3.4f), u * 1.1f, Patient)
    val sh = Offset(x, g - u * 6.0f); limb(Offset(x, g - u * 3.4f), sh, u * 1.6f, Patient); drawCircle(Patient, u * 0.85f, Offset(x, sh.y - u * 1.4f))
    val drift = phase(t, 0.25f, 0.8f)
    limb(sh, Offset(sh.x - u * 3.0f, sh.y - u * 0.3f), u * 0.6f, Patient)
    val weak = Offset(sh.x + u * 3.0f, sh.y - u * 0.3f + drift * u * 2.2f)
    limb(sh, weak, u * 0.6f, Patient)
    if (drift > 0.3f) { ring(weak, u * (0.7f + wave(t) * 0.5f), 1f); arrow(Offset(weak.x + u * 1.0f, sh.y - u * 0.6f), Offset(weak.x + u * 1.0f, sh.y + u * 1.8f)) }
}

/** FAST, Speech: the words come out jumbled. */
private fun DrawScope.strokeSpeech(t: Float) {
    val c = p(0.32f, 0.52f); face(c)
    drawOval(Patient, Offset(c.x - u * 0.7f, c.y + u * 1.0f), Size(u * 1.4f, u * (0.4f + wave((t * 3f) % 1f) * 0.4f)))
    val b = p(0.74f, 0.4f)
    drawRoundRect(Color.White, Offset(b.x - u * 2.4f, b.y - u * 1.3f), Size(u * 4.8f, u * 2.6f), CornerRadius(u * 1.0f, u * 1.0f))
    drawRoundRect(ClothEdge, Offset(b.x - u * 2.4f, b.y - u * 1.3f), Size(u * 4.8f, u * 2.6f), CornerRadius(u * 1.0f, u * 1.0f), style = Stroke(u * 0.12f))
    for (j in 0..3) {
        val wobble = sin((t * 2 + j * 0.3f) * 2 * PI).toFloat() * u * 0.3f
        limb(Offset(b.x - u * 1.8f + j * u * 1.0f, b.y - u * 0.4f + wobble), Offset(b.x - u * 1.2f + j * u * 1.0f, b.y + u * 0.4f - wobble), u * 0.22f, Accent)
    }
}

/* ---------------- allergy, asthma, diabetes, heat ---------------- */

private val Sun = Color(0xFFFFB300)
private val Ice = Color(0xFFB3E5FC)

/** An auto-injector is pressed into the outer thigh, clicks, and is held while a ring fills (5 to 10 s). */
private fun DrawScope.epipenThigh(t: Float) {
    val thighY = size.height * 0.66f
    limb(p(0.06f, 0.66f), p(0.94f, 0.66f), u * 3.4f, PatientLight)                       // the thigh, from the side
    limb(p(0.06f, 0.66f), p(0.94f, 0.66f), u * 0.12f, Patient.copy(alpha = 0.3f))        // seam of the trousers: through clothing is fine
    val down = phase(t, 0f, 0.3f); val press = if (t in 0.3f..0.4f) wave((t - 0.3f) / 0.1f) else 0f
    val x = size.width * 0.5f; val tipY = lerp(size.height * 0.08f + u * 4.2f, thighY - u * 1.6f, down) + press * u * 0.4f
    // the injector: body, orange tip at the bottom (the end that touches the leg)
    drawRoundRect(Color.White, Offset(x - u * 0.6f, tipY - u * 4.2f), Size(u * 1.2f, u * 4.2f), CornerRadius(u * 0.4f, u * 0.4f))
    drawRoundRect(ClothEdge, Offset(x - u * 0.6f, tipY - u * 4.2f), Size(u * 1.2f, u * 4.2f), CornerRadius(u * 0.4f, u * 0.4f), style = Stroke(u * 0.1f))
    drawRoundRect(Color(0xFFFF7043), Offset(x - u * 0.6f, tipY - u * 1.0f), Size(u * 1.2f, u * 1.0f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Helper, Offset(x - u * 1.0f, tipY - u * 3.4f), Size(u * 2.0f, u * 1.6f), CornerRadius(u * 0.6f, u * 0.6f))   // the helper's fist
    if (t >= 0.3f) {
        rings(Offset(x, thighY - u * 1.6f), ((t - 0.3f) * 3f) % 1f)                       // the click
        // holding: a ring fills while the injector stays in place
        val hold = phase(t, 0.4f, 0.95f); val c = Offset(size.width * 0.8f, size.height * 0.2f)
        drawCircle(Ground, u * 1.3f, c, style = Stroke(u * 0.3f))
        drawArc(Helper, -90f, 360f * hold, false, Offset(c.x - u * 1.3f, c.y - u * 1.3f), Size(u * 2.6f, u * 2.6f), style = Stroke(u * 0.3f, cap = StrokeCap.Round))
    }
}

/** Shake, breathe out, then one slow breath in while the inhaler is pressed once. */
private fun DrawScope.inhalerPuff(t: Float) {
    val c = p(0.34f, 0.5f); face(c)
    val mouth = Offset(c.x + u * 0.2f, c.y + u * 1.2f)
    val shake = if (t < 0.25f) sin(t * 2 * PI * 12).toFloat() * u * 0.4f else 0f
    val reach = phase(t, 0.25f, 0.45f)
    val m = Offset(lerp(size.width * 0.8f, mouth.x + u * 1.6f, reach) + shake, lerp(size.height * 0.62f, mouth.y, reach))
    // the inhaler: an upright canister in an L-shaped holder, mouthpiece towards the face
    val pressed = if (t in 0.5f..0.6f) u * 0.5f else 0f
    drawRoundRect(Water, Offset(m.x + u * 0.3f, m.y - u * 3.0f + pressed), Size(u * 1.1f, u * 2.2f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Patient, Offset(m.x, m.y - u * 1.4f), Size(u * 1.7f, u * 2.0f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Patient, Offset(m.x - u * 0.9f, m.y - u * 0.3f), Size(u * 1.2f, u * 0.9f), CornerRadius(u * 0.2f, u * 0.2f))
    if (t < 0.25f) { arrow(Offset(m.x + u * 3.2f, m.y - u * 2.6f), Offset(m.x + u * 3.2f, m.y - u * 0.4f), Helper) }
    if (t >= 0.5f) {
        // the puff goes in with the breath
        for (i in 0..3) { val k = ((t - 0.5f) * 4f + i / 4f) % 1f; drawCircle(Ice.copy(alpha = 1f - k), u * (0.3f + 0.2f * i), Offset(lerp(m.x - u * 0.9f, mouth.x, k), mouth.y + (i - 1.5f) * u * 0.15f)) }
        // hold the breath: up to 10 seconds
        val hold = phase(t, 0.62f, 1f); val hc = Offset(size.width * 0.82f, size.height * 0.18f)
        drawCircle(Ground, u * 1.2f, hc, style = Stroke(u * 0.28f))
        drawArc(Helper, -90f, 360f * hold, false, Offset(hc.x - u * 1.2f, hc.y - u * 1.2f), Size(u * 2.4f, u * 2.4f), style = Stroke(u * 0.28f, cap = StrokeCap.Round))
    }
}

/** A drink sipped slowly: sweet (sugar drops in) for a diabetic emergency, cool water with ice for heat. */
private fun DrawScope.sipDrink(t: Float, sweet: Boolean) {
    val c = p(0.5f, 0.6f)
    val glass = Path().apply { moveTo(c.x - u * 1.5f, c.y - u * 2.2f); lineTo(c.x + u * 1.5f, c.y - u * 2.2f); lineTo(c.x + u * 1.1f, c.y + u * 2.2f); lineTo(c.x - u * 1.1f, c.y + u * 2.2f); close() }
    val sipped = phase(t, 0.55f, 1f) * 0.35f
    val top = c.y - u * 1.4f + sipped * u * 4.0f
    val liquid = Path().apply { moveTo(c.x - u * (1.45f - (top - (c.y - u * 2.2f)) / (u * 4.4f) * 0.4f), top); lineTo(c.x + u * (1.45f - (top - (c.y - u * 2.2f)) / (u * 4.4f) * 0.4f), top); lineTo(c.x + u * 1.1f, c.y + u * 2.2f); lineTo(c.x - u * 1.1f, c.y + u * 2.2f); close() }
    drawPath(liquid, if (sweet) Color(0xFFFFB74D) else Ice)
    drawPath(glass, if (sweet) Color(0xFFEF6C00) else Water, style = Stroke(u * 0.18f))
    limb(Offset(c.x + u * 0.4f, c.y - u * 3.6f), Offset(c.x + u * 0.1f, c.y + u * 1.0f), u * 0.25f, Helper)   // a straw: small sips
    if (sweet) {
        // sugar cubes drop in
        val k = phase(t, 0f, 0.4f)
        if (t < 0.45f) drawRoundRect(Color.White, Offset(c.x - u * 0.9f, lerp(size.height * 0.02f, top - u * 0.6f, k)), Size(u * 0.9f, u * 0.9f), CornerRadius(u * 0.1f, u * 0.1f))
        if (t < 0.45f) drawRoundRect(ClothEdge, Offset(c.x - u * 0.9f, lerp(size.height * 0.02f, top - u * 0.6f, k)), Size(u * 0.9f, u * 0.9f), CornerRadius(u * 0.1f, u * 0.1f), style = Stroke(u * 0.08f))
        if (t in 0.35f..0.6f) rings(Offset(c.x - u * 0.45f, top), ((t - 0.35f) * 4f) % 1f, Helper)
    } else {
        for (i in 0..1) drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(c.x - u * (0.9f - i * 1.0f), top + u * 0.2f + i * u * 0.2f), Size(u * 0.8f, u * 0.8f), CornerRadius(u * 0.15f, u * 0.15f))
    }
}

/** Out of the sun: the person is walked from the sun into the shade of a tree. */
private fun DrawScope.shadeMove(t: Float) {
    ground(0.86f)
    val g = size.height * 0.86f
    // the sun, top left, with rays
    val sun = p(0.14f, 0.2f); drawCircle(Sun, u * 1.2f, sun)
    for (i in 0..7) { val a = i * 45f + t * 30f; drawLine(Sun.copy(alpha = 0.8f), polar(sun, a, u * 1.6f), polar(sun, a, u * 2.3f), strokeWidth = u * 0.22f, cap = StrokeCap.Round) }
    // the tree and its shade on the right
    drawOval(Ground.copy(alpha = 0.9f), Offset(size.width * 0.58f, g - u * 0.4f), Size(size.width * 0.36f, u * 0.8f))
    limb(Offset(size.width * 0.8f, g), Offset(size.width * 0.8f, g - u * 4.6f), u * 0.8f, Color(0xFF8D6E63))
    drawCircle(Color(0xFF66BB6A), u * 2.4f, Offset(size.width * 0.8f, g - u * 5.6f))
    // the person walks across, helped along
    val walk = phase(t, 0.05f, 0.75f)
    val x = lerp(size.width * 0.3f, size.width * 0.66f, walk)
    standing(x, 6f * (1f - walk))
    if (walk < 1f) arrow(Offset(x + u * 1.6f, g - u * 7.6f), Offset(x + u * 3.8f, g - u * 7.6f), Helper)
    else rings(Offset(x, g - u * 6.4f), (t * 2f) % 1f, Helper)
}

/** Cool fast: water poured over them, wrapped ice in the armpit, and fanning. */
private fun DrawScope.coolFan(t: Float) {
    ground(); lying()
    val g = size.height * 0.8f
    // water falling onto the chest
    for (i in 0..4) {
        val k = (t * 2f + i / 5f) % 1f; val x = size.width * (0.36f + i * 0.04f)
        drawLine(Water.copy(alpha = 1f - k * 0.5f), Offset(x, lerp(size.height * 0.12f, g - u * 2.0f, k)), Offset(x, lerp(size.height * 0.12f, g - u * 2.0f, k) + u * 0.6f), strokeWidth = u * 0.25f, cap = StrokeCap.Round)
    }
    // wrapped ice pack at the armpit (near the shoulder)
    drawRoundRect(Cloth, Offset(size.width * 0.27f, g - u * 2.4f), Size(u * 1.6f, u * 1.0f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Ice, Offset(size.width * 0.27f + u * 0.3f, g - u * 2.3f), Size(u * 1.0f, u * 0.6f), CornerRadius(u * 0.2f, u * 0.2f))
    // a fan waved above the legs, with moving air
    val fan = Offset(size.width * 0.74f, size.height * 0.24f); val swing = sin(t * 2 * PI * 2).toFloat() * 25f
    rotate(swing, fan) { drawArc(Helper, 200f, 140f, true, Offset(fan.x - u * 1.8f, fan.y - u * 1.4f), Size(u * 3.6f, u * 3.6f)) }
    limb(fan, Offset(fan.x + u * 0.4f, fan.y + u * 1.6f), u * 0.3f, Helper)
    for (i in 0..2) { val k = (t * 1.5f + i / 3f) % 1f; val y = g - u * (2.6f + i * 0.7f); drawLine(Ice.copy(alpha = 1f - k), Offset(lerp(size.width * 0.7f, size.width * 0.5f, k), y), Offset(lerp(size.width * 0.7f, size.width * 0.5f, k) - u * 1.0f, y), strokeWidth = u * 0.2f, cap = StrokeCap.Round) }
}

/* ---------------- poisoning, drowning, nosebleed, eye, bites ---------------- */

/** A danger sign on the left (fumes, an animal, insects); the person is walked away from it, to the right. */
private fun DrawScope.moveAway(t: Float) {
    ground(0.86f)
    val g = size.height * 0.86f
    val c = p(0.16f, 0.5f); val k = 1f + 0.06f * wave(t)
    val tri = Path().apply { moveTo(c.x, c.y - u * 1.8f * k); lineTo(c.x + u * 1.9f * k, c.y + u * 1.5f * k); lineTo(c.x - u * 1.9f * k, c.y + u * 1.5f * k); close() }
    drawPath(tri, Accent); limb(Offset(c.x, c.y - u * 0.7f), Offset(c.x, c.y + u * 0.4f), u * 0.4f, Color.White); drawCircle(Color.White, u * 0.25f, Offset(c.x, c.y + u * 0.95f))
    // fumes drifting from the danger
    for (i in 0..2) { val q = (t + i / 3f) % 1f; drawCircle(PatientLight.copy(alpha = (1f - q) * 0.6f), u * (0.5f + q), Offset(c.x + u * (0.6f + q * 2f), c.y - u * (2.4f + q * 2.2f))) }
    val walk = phase(t, 0.05f, 0.75f)
    val x = lerp(size.width * 0.38f, size.width * 0.76f, walk)
    standing(x, -6f * (1f - walk))
    if (walk < 1f) arrow(Offset(x + u * 1.6f, g - u * 7.6f), Offset(x + u * 3.8f, g - u * 7.6f), Helper)
    else rings(Offset(x, g - u * 6.4f), (t * 2f) % 1f, Helper)
}

/** A pill bottle is turned so its label can be read: what was taken, and how much. */
private fun DrawScope.checkLabel(t: Float) {
    val c = p(0.42f, 0.56f)
    drawRoundRect(Color(0xFFFF8A65), Offset(c.x - u * 1.6f, c.y - u * 2.6f), Size(u * 3.2f, u * 5.0f), CornerRadius(u * 0.5f, u * 0.5f))
    drawRoundRect(Color.White, Offset(c.x - u * 1.9f, c.y - u * 3.6f), Size(u * 3.8f, u * 1.2f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(Color.White, Offset(c.x - u * 1.3f, c.y - u * 1.4f), Size(u * 2.6f, u * 2.6f), CornerRadius(u * 0.2f, u * 0.2f))
    for (i in 0..2) limb(Offset(c.x - u * 0.9f, c.y - u * (0.8f - i * 0.75f)), Offset(c.x + u * (0.9f - i * 0.4f), c.y - u * (0.8f - i * 0.75f)), u * 0.22f, Patient)
    // a magnifying glass moves over the label
    val m = Offset(c.x + u * (-0.4f + wave(t) * 1.0f), c.y - u * (0.2f - wave(t) * 0.4f))
    drawCircle(Helper, u * 1.3f, m, style = Stroke(u * 0.3f))
    limb(polar(m, 45f, u * 1.3f), polar(m, 45f, u * 3.2f), u * 0.45f, Helper)
}

/** From the edge, a pole is held out to the person in the water. Nobody goes in. */
private fun DrawScope.reachPole(t: Float) {
    val waterY = size.height * 0.6f
    drawRect(Water.copy(alpha = 0.25f), Offset(size.width * 0.4f, waterY), Size(size.width * 0.6f, size.height - waterY))
    for (i in 0..2) { val x = size.width * (0.45f + i * 0.18f) + sin((t + i * 0.3f) * 2 * PI).toFloat() * u * 0.3f; drawArc(Water, 200f, 140f, false, Offset(x, waterY - u * 0.4f), Size(u * 2.0f, u * 0.8f), style = Stroke(u * 0.18f)) }
    // the edge and the helper on it
    drawRect(Ground, Offset(0f, waterY - u * 0.2f), Size(size.width * 0.4f, size.height - waterY + u * 0.2f))
    val hip = Offset(size.width * 0.2f, waterY - u * 2.6f)
    limb(Offset(size.width * 0.18f, waterY - u * 0.2f), hip, u * 1.1f, Helper)
    val shoulder = polar(hip, 300f, u * 2.6f); limb(hip, shoulder, u * 1.5f, Helper); drawCircle(Helper, u * 0.8f, polar(shoulder, 300f, u * 1.3f))
    val reach = phase(t, 0f, 0.5f)
    val tip = Offset(lerp(size.width * 0.5f, size.width * 0.72f, reach), waterY - u * 0.6f)
    limb(shoulder, Offset(shoulder.x + u * 1.6f, shoulder.y + u * 0.6f), u * 0.55f, Helper)
    limb(Offset(shoulder.x + u * 1.4f, shoulder.y + u * 0.5f), tip, u * 0.35f, Color(0xFF8D6E63))
    // the person in the water: head and a raised arm grabbing the pole
    val bob = sin(t * 2 * PI * 2).toFloat() * u * 0.2f
    val head = Offset(size.width * 0.8f, waterY - u * 0.3f + bob)
    drawCircle(Patient, u * 0.8f, head)
    limb(Offset(head.x - u * 0.5f, head.y + u * 0.3f), if (reach >= 1f) tip else Offset(head.x - u * 1.0f, head.y - u * 1.6f), u * 0.5f, Patient)
    if (reach >= 1f) rings(tip, (t * 2f) % 1f, Helper)
}

/** Sitting, head slightly forward, the soft part of the nose pinched; a ring fills for 10 to 15 minutes. */
private fun DrawScope.nosePinch(t: Float) {
    val c = p(0.4f, 0.52f); face(c)
    // a small red drop under the nose, and the forward tilt shown by an arrow
    drawCircle(Accent.copy(alpha = 0.8f), u * 0.3f, Offset(c.x + u * 0.1f, c.y + u * 0.9f))
    val pinch = phase(t, 0f, 0.3f)
    val nose = Offset(c.x + u * 0.1f, c.y + u * 0.2f)
    // the nose, and a hand coming up from below: thumb and finger close on the soft part of it
    drawOval(Patient, Offset(nose.x - u * 0.45f, nose.y - u * 0.9f), Size(u * 0.9f, u * 1.4f))
    val gap = lerp(u * 1.6f, u * 0.55f, pinch)
    val wrist = Offset(nose.x + u * 2.6f, nose.y + u * 3.6f)
    limb(wrist, Offset(nose.x + u * 0.4f, nose.y + u * 1.4f), u * 1.3f, Helper)
    limb(Offset(nose.x + u * 0.4f, nose.y + u * 1.4f), Offset(nose.x - gap, nose.y), u * 0.55f, Helper)
    limb(Offset(nose.x + u * 0.4f, nose.y + u * 1.4f), Offset(nose.x + gap, nose.y), u * 0.55f, Helper)
    if (pinch >= 1f) rings(nose, (t * 2f) % 1f, Helper)
    arrow(Offset(c.x + u * 3.4f, c.y - u * 2.6f), Offset(c.x + u * 3.8f, c.y - u * 0.8f), Helper)
    val hold = phase(t, 0.3f, 1f); val hc = Offset(size.width * 0.82f, size.height * 0.72f)
    drawCircle(Ground, u * 1.2f, hc, style = Stroke(u * 0.28f))
    drawArc(Helper, -90f, 360f * hold, false, Offset(hc.x - u * 1.2f, hc.y - u * 1.2f), Size(u * 2.4f, u * 2.4f), style = Stroke(u * 0.28f, cap = StrokeCap.Round))
}

/** Water runs gently across the eye from the inner corner outwards, away from the other eye. */
private fun DrawScope.eyeFlush(t: Float) {
    val c = p(0.5f, 0.55f)
    drawOval(PatientLight, Offset(c.x - u * 3.4f, c.y - u * 1.8f), Size(u * 6.8f, u * 3.6f))
    drawOval(Color.White, Offset(c.x - u * 2.2f, c.y - u * 1.0f), Size(u * 4.4f, u * 2.0f))
    drawCircle(Patient, u * 0.8f, c); drawCircle(Color.Black.copy(alpha = 0.7f), u * 0.35f, c)
    // a gentle stream: from the inner corner (left), off to the outer side (right)
    for (i in 0..5) {
        val k = (t * 1.5f + i / 6f) % 1f
        val x = lerp(c.x - u * 2.6f, c.x + u * 3.8f, k); val y = c.y - u * 1.6f + k * k * u * 3.8f
        drawCircle(Water.copy(alpha = 1f - k * 0.6f), u * 0.28f, Offset(x, y))
    }
    arrow(Offset(c.x - u * 2.0f, size.height * 0.14f), Offset(c.x + u * 2.0f, size.height * 0.14f), Water)
}

/** Lying still, something stuck in the eye padded around, and both eyes lightly covered. */
private fun DrawScope.eyeCover(t: Float) {
    val c = p(0.5f, 0.52f); face(c)
    val cover = phase(t, 0.2f, 0.7f)
    for (dx in listOf(-1f, 1f)) {
        val e = Offset(c.x + dx * u * 1.0f, c.y - u * 0.7f)
        drawRoundRect(Cloth.copy(alpha = cover), Offset(e.x - u * 0.9f, e.y - u * 0.6f), Size(u * 1.8f, u * 1.2f), CornerRadius(u * 0.5f, u * 0.5f))
        drawRoundRect(ClothEdge.copy(alpha = cover), Offset(e.x - u * 0.9f, e.y - u * 0.6f), Size(u * 1.8f, u * 1.2f), CornerRadius(u * 0.5f, u * 0.5f), style = Stroke(u * 0.1f))
    }
    // the object stays in: a red "do not pull" mark next to it
    val obj = Offset(c.x - u * 1.0f, c.y - u * 0.7f)
    val end = Offset(obj.x - u * 0.8f, obj.y - u * 2.2f)
    limb(obj, end, u * 0.25f, Patient)
    // padding around the object keeps it from moving
    drawRoundRect(Cloth, Offset(obj.x - u * 1.4f, obj.y - u * 1.3f), Size(u * 1.2f, u * 0.6f), CornerRadius(u * 0.3f, u * 0.3f))
    drawRoundRect(ClothEdge, Offset(obj.x - u * 1.4f, obj.y - u * 1.3f), Size(u * 1.2f, u * 0.6f), CornerRadius(u * 0.3f, u * 0.3f), style = Stroke(u * 0.08f))
    // a pulling hand at its end, crossed out: never pull it out
    drawRoundRect(Helper.copy(alpha = 0.8f), Offset(end.x - u * 0.6f, end.y - u * 1.2f), Size(u * 1.2f, u * 0.9f), CornerRadius(u * 0.4f, u * 0.4f))
    forbidden(Offset(end.x, end.y - u * 0.7f), u * 1.5f, t)
}

/** The edge of a card is drawn sideways across the skin to scrape a stinger out. */
private fun DrawScope.scrapeStinger(t: Float) {
    limb(p(0.06f, 0.6f), p(0.94f, 0.6f), u * 3.4f, PatientLight)
    val s = Offset(size.width * 0.5f, size.height * 0.6f - u * 1.6f)
    val gone = t > 0.55f
    drawCircle(Accent.copy(alpha = 0.35f), u * 0.9f, Offset(s.x, s.y + u * 0.3f))
    if (!gone) limb(s, Offset(s.x + u * 0.2f, s.y - u * 1.0f), u * 0.2f, Color.Black.copy(alpha = 0.8f))
    else { val q = phase(t, 0.55f, 0.8f); limb(Offset(s.x + u * (1.6f + q * 2f), s.y - u * 1.6f), Offset(s.x + u * (1.9f + q * 2f), s.y - u * 2.4f), u * 0.2f, Color.Black.copy(alpha = 1f - q)) }
    val x = lerp(size.width * 0.22f, size.width * 0.72f, phase(t, 0.1f, 0.6f))
    drawRoundRect(Water, Offset(x - u * 0.25f, s.y - u * 2.8f), Size(u * 0.5f, u * 2.9f), CornerRadius(u * 0.15f, u * 0.15f))
    drawRoundRect(Helper, Offset(x - u * 0.7f, s.y - u * 3.6f), Size(u * 1.4f, u * 1.1f), CornerRadius(u * 0.5f, u * 0.5f))
    if (t < 0.6f) arrow(Offset(x + u * 1.0f, s.y - u * 3.2f), Offset(x + u * 2.8f, s.y - u * 3.2f), Helper)
}

/* ---------------- food and drink, fallback ---------------- */

private fun DrawScope.noFood(t: Float) {
    val c = p(0.5f, 0.52f)
    val cup = Path().apply { moveTo(c.x - u * 1.6f, c.y - u * 2.0f); lineTo(c.x + u * 1.6f, c.y - u * 2.0f); lineTo(c.x + u * 1.2f, c.y + u * 2.2f); lineTo(c.x - u * 1.2f, c.y + u * 2.2f); close() }
    drawPath(cup, Color(0xFFB3E5FC)); drawPath(cup, Water, style = Stroke(u * 0.18f))
    forbidden(c, u * 3.2f, t)
}

private fun DrawScope.pulseCross(t: Float) {
    val c = p(0.5f, 0.5f); val k = 1f + 0.08f * wave(t)
    drawCircle(Accent, u * 3.0f * k, c)
    limb(Offset(c.x - u * 1.4f * k, c.y), Offset(c.x + u * 1.4f * k, c.y), u * 0.9f, Color.White); limb(Offset(c.x, c.y - u * 1.4f * k), Offset(c.x, c.y + u * 1.4f * k), u * 0.9f, Color.White)
}
