package edu.aub.helpagent.core.location

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What the user says about where they are, in their own words: "we're next to the blue pharmacy",
 * "in front of the main gate", "second floor of the building opposite the bank". GPS can be off by
 * tens of metres (more indoors); these words are what lets the responders find the exact door.
 * Kept as the user's report, never as a verified position.
 */
object PlaceTalk {
    private val PLACE_WORDS = Regex(
        """\b(next to|near|nearby|close to|in front of|behind|opposite|across from|beside|outside|inside|at the|on the corner|corner of|on the \w+ floor|floor|building|street|road|avenue|highway|shop|store|supermarket|pharmacy|bakery|restaurant|cafe|bank|school|university|mosque|church|hospital|gate|entrance|parking|car park|roundabout|bridge|square|station|beach|park|garden|mall)\b""",
    )
    private val ABOUT_ME = Regex("""^(we are|we're|were|i am|i'm|im|it's|its|it is|the address is|address|location is|we are at|we're at|at |near |next to |in front of |behind |opposite |beside |outside |inside |on )""")
    private val PHRASE = Regex("""\b(next to|near|close to|in front of|behind|opposite|across from|beside|outside|inside|at the|on the corner of|corner of)\s+(.{3,80})""")

    /** True when the whole sentence is about the place ("we're next to the pharmacy"), not about the person. */
    fun isOnlyAboutPlace(text: String): Boolean {
        val t = text.lowercase().trim()
        return ABOUT_ME.containsMatchIn(t) && PLACE_WORDS.containsMatchIn(t)
    }

    /**
     * The part of a sentence that says where ("next to the blue pharmacy on Bliss Street"), or null.
     * A sentence that is only about the place is kept whole.
     */
    fun note(text: String): String? {
        val t = text.trim().trimEnd('.', '!')
        if (t.length < 4) return null
        val lower = t.lowercase()
        if (isOnlyAboutPlace(t)) return t.take(120)
        val m = PHRASE.find(lower) ?: return null
        if (!PLACE_WORDS.containsMatchIn(m.value) && m.groupValues[2].split(' ').size < 2) return null
        return t.substring(m.range.first, minOf(t.length, m.range.last + 1)).take(120)
    }

    /** Distance in metres and compass direction from (lat0, lng0) to (lat, lng). Good enough within a city. */
    fun distanceAndDirection(lat0: Double, lng0: Double, lat: Double, lng: Double): Pair<Int, String> {
        val dy = (lat - lat0) * 110_540.0
        val dx = (lng - lng0) * 111_320.0 * cos(Math.toRadians(lat0))
        val d = sqrt(dx * dx + dy * dy)
        val deg = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
        val dirs = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
        return d.roundToInt() to dirs[((deg + 22.5) / 45).toInt() % 8]
    }

    fun friendlyDistance(m: Int): String = if (m < 1000) "${(m / 10) * 10} m" else "%.1f km".format(m / 1000.0)
}
