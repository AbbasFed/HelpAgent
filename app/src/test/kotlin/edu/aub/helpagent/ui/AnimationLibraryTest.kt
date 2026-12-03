package edu.aub.helpagent.ui

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnimationLibraryTest {
    @Test
    fun browsingGroupsIncludesReusedClips() {
        assertEquals(
            listOf("back_blows", "abdominal_thrusts"),
            AnimationLibrary.browse(" Choking ").map { it.visual },
        )
        assertEquals(
            listOf("cool_water", "cover_cloth"),
            AnimationLibrary.browse("BURN").map { it.visual },
        )
        assertTrue(AnimationLibrary.browse("final recovery").any { it.visual == "recovery_final" })
    }

    @Test
    fun similarTitlesStayInTheListForManualSelection() {
        assertEquals(
            setOf("kneel_beside", "recovery_knee"),
            AnimationLibrary.browse("knee").map { it.visual }.toSet(),
        )
        assertEquals(
            listOf("hands_on_chest"),
            AnimationLibrary.browse("cpr palms").map { it.visual },
        )
        assertTrue(AnimationLibrary.browse("invented animation").isEmpty())
        assertEquals(AnimationLibrary.clips, AnimationLibrary.browse(""))
    }
}
