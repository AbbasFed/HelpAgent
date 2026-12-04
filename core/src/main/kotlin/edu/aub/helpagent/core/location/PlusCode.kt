package edu.aub.helpagent.core.location

import kotlin.math.abs
import kotlin.math.floor

/**
 * Open Location Code ("Plus Code"): a short address for any spot on Earth, computed from the GPS
 * position with arithmetic only (no network, no map). A 10-character code names a square of about
 * 14 x 14 m. Responders can type it into Google Maps ("8G3V2FX9+XQ" or "2FX9+XQ Beirut").
 * Algorithm: https://github.com/google/open-location-code (Apache 2.0 specification).
 */
object PlusCode {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    /** Size of each pair's cell, in 1/8000 of a degree: 20°, 1°, 0.05°, 0.0025°, 0.000125°. */
    private val PAIR_UNITS = longArrayOf(160_000, 8_000, 400, 20, 1)
    private const val UNITS_PER_DEGREE = 8_000.0
    private val PAIR_RESOLUTIONS = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)

    /** The full 10-character code, e.g. "8G3V2FX9+XQ". */
    fun encode(lat: Double, lng: Double): String {
        val clippedLat = lat.coerceIn(-90.0, 90.0)
        var normLng = lng
        while (normLng < -180) normLng += 360
        while (normLng >= 180) normLng -= 360
        val maxLatUnits = (180 * UNITS_PER_DEGREE).toLong() - 1 // the north pole belongs to the last cell
        var latUnits = minOf(floor((clippedLat + 90) * UNITS_PER_DEGREE + 1e-6).toLong(), maxLatUnits)
        var lngUnits = floor((normLng + 180) * UNITS_PER_DEGREE + 1e-6).toLong()
        val sb = StringBuilder()
        for (i in PAIR_UNITS.indices) {
            val u = PAIR_UNITS[i]
            val la = latUnits / u; val ln = lngUnits / u
            latUnits -= la * u; lngUnits -= ln * u
            sb.append(ALPHABET[la.toInt()]).append(ALPHABET[ln.toInt()])
            if (i == 3) sb.append('+')
        }
        return sb.toString()
    }

    /** Centre of the cell a full 10-character code names (used to shorten codes and in tests). */
    fun center(code: String): Pair<Double, Double> {
        val digits = code.replace("+", "")
        require(digits.length == 10) { "expected a full 10-character code" }
        var lat = -90.0; var lng = -180.0
        for (i in 0 until 5) {
            lat += ALPHABET.indexOf(digits[2 * i]) * PAIR_RESOLUTIONS[i]
            lng += ALPHABET.indexOf(digits[2 * i + 1]) * PAIR_RESOLUTIONS[i]
        }
        return (lat + PAIR_RESOLUTIONS[4] / 2) to (lng + PAIR_RESOLUTIONS[4] / 2)
    }

    /**
     * The code without its first four characters ("2FX9+XQ") when the place is close enough to
     * [refLat], [refLng] (a nearby city) that the city name recovers them; otherwise the full code.
     */
    fun shorten(code: String, refLat: Double, refLng: Double): String {
        val (lat, lng) = center(code)
        val range = maxOf(abs(lat - refLat), abs(lng - refLng))
        // Same rule as the reference implementation: drop the first pair(s) only well inside their cell.
        return if (range < PAIR_RESOLUTIONS[1] * 0.3) code.substring(4) else code
    }
}

/** How much the GPS position can be trusted, in words a caller can repeat. */
enum class AccuracyGrade(val words: String) {
    EXACT("this exact spot"),
    STREET("this street"),
    AREA("this area only"),
    ROUGH("rough area only");

    companion object {
        fun of(accuracyM: Double): AccuracyGrade = when {
            accuracyM <= 20 -> EXACT
            accuracyM <= 50 -> STREET
            accuracyM <= 150 -> AREA
            else -> ROUGH
        }
    }
}
