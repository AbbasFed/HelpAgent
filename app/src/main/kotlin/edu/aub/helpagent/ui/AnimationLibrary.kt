package edu.aub.helpagent.ui

import java.util.Locale

internal enum class AnimationGroup(val title: String) {
    CPR("Checks and CPR"),
    CHOKING("Adult choking"),
    POSITION("Recovery position"),
    BLEEDING("Bleeding"),
    SEIZURE("Seizure"),
    BURNS("Burns"),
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
