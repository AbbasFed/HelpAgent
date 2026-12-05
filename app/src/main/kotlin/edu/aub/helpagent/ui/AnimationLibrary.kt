package edu.aub.helpagent.ui

import java.util.Locale

internal enum class AnimationGroup(val title: String) {
    CPR("Checks and CPR"),
    CHOKING("Adult choking"),
    POSITION("Recovery position"),
    BLEEDING("Bleeding"),
    SEIZURE("Seizure"),
    BURNS("Burns"),
    ALLERGY("Allergic reaction"),
    ASTHMA("Asthma"),
    DIABETES("Diabetic emergency"),
    HEAT("Heat illness"),
    POISONING("Poisoning or overdose"),
    DROWNING("Drowning"),
    NOSEBLEED("Nosebleed"),
    EYE("Eye injury"),
    BITES("Bites and stings"),
}

internal data class AnimationClip(
    val visual: String,
    val group: AnimationGroup,
    val title: String,
    val terms: String = "",
    val beatMs: Int? = null,
    val count: Int? = null,
)

internal object AnimationLibrary {
    val clips = listOf(
        AnimationClip("tap_shout", AnimationGroup.CPR, "Check for a response", "responsive responsiveness"),
        AnimationClip("breathing", AnimationGroup.CPR, "Check breathing", "breathe breath chest rise"),
        AnimationClip("kneel_beside", AnimationGroup.CPR, "Kneel beside the person"),
        AnimationClip("hands_on_chest", AnimationGroup.CPR, "Chest compression hand placement", "hands palms where"),
        AnimationClip("compressions", AnimationGroup.CPR, "Chest compressions", beatMs = 60_000 / 110),
        AnimationClip("back_blows", AnimationGroup.CHOKING, "Back blows", count = 5),
        AnimationClip("abdominal_thrusts", AnimationGroup.CHOKING, "Abdominal thrusts", "heimlich", count = 5),
        AnimationClip("recovery_arm", AnimationGroup.POSITION, "Position the near arm", "closest"),
        AnimationClip("recovery_cheek", AnimationGroup.POSITION, "Bring the far hand to the cheek", "opposite"),
        AnimationClip("recovery_knee", AnimationGroup.POSITION, "Bend the far knee", "farthest furthest"),
        AnimationClip("recovery_roll", AnimationGroup.POSITION, "Roll the person onto their side", "turn"),
        AnimationClip("recovery_final", AnimationGroup.POSITION, "Final recovery position", "side lying"),
        AnimationClip("pressure", AnimationGroup.BLEEDING, "Press on the wound", "pressure cut"),
        AnimationClip("more_cloth", AnimationGroup.BLEEDING, "Add cloth over the dressing", "bandage"),
        AnimationClip("clear_area", AnimationGroup.SEIZURE, "Clear nearby objects"),
        AnimationClip("cushion_head", AnimationGroup.SEIZURE, "Cushion the head", "padding pillow"),
        AnimationClip("cool_water", AnimationGroup.BURNS, "Cool a burn with running water"),
        AnimationClip("cover_cloth", AnimationGroup.BURNS, "Cover a burn loosely", "dressing"),
        AnimationClip("epipen_thigh", AnimationGroup.ALLERGY, "Use an auto-injector in the outer thigh", "epipen epinephrine anaphylaxis"),
        AnimationClip("inhaler_puff", AnimationGroup.ASTHMA, "Use a reliever inhaler", "puffer wheezing"),
        AnimationClip("sweet_drink", AnimationGroup.DIABETES, "Give sugar if awake and able to swallow", "sugar juice low"),
        AnimationClip("shade_move", AnimationGroup.HEAT, "Move into the shade", "sun cool"),
        AnimationClip("cool_fan", AnimationGroup.HEAT, "Cool with water and fanning", "ice fan"),
        AnimationClip("cool_drink", AnimationGroup.HEAT, "Small sips of cool water", "drink"),
        AnimationClip("move_away", AnimationGroup.POISONING, "Move away from the danger", "fumes gas fresh air"),
        AnimationClip("check_label", AnimationGroup.POISONING, "Check what was taken", "pills container overdose"),
        AnimationClip("reach_pole", AnimationGroup.DROWNING, "Reach with a pole, don't go in", "water rescue throw"),
        AnimationClip("nose_pinch", AnimationGroup.NOSEBLEED, "Pinch the nose, head forward", "bleeding nose"),
        AnimationClip("eye_flush", AnimationGroup.EYE, "Rinse the eye with running water", "chemical grit"),
        AnimationClip("eye_cover", AnimationGroup.EYE, "Object in the eye: don't pull, cover both eyes", "impaled stuck"),
        AnimationClip("scrape_stinger", AnimationGroup.BITES, "Scrape a stinger out with a card", "bee sting"),
    )

    private val separator = Regex("[^\\p{L}\\p{N}]+")
    private fun words(text: String) = text.lowercase(Locale.ROOT).split(separator).filter(String::isNotEmpty)

    // This filters the visible list only. A clip opens solely after the user taps its title.
    private val index = clips.associateWith { words("${it.group.title} ${it.title} ${it.terms}") }

    fun browse(query: String): List<AnimationClip> {
        val terms = words(query)
        if (terms.isEmpty()) return clips
        return clips.filter { clip -> terms.all { term -> index.getValue(clip).any { it.startsWith(term) } } }
    }
}
