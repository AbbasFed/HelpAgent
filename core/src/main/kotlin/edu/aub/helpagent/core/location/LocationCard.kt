package edu.aub.helpagent.core.location

import kotlinx.serialization.Serializable

/** One named thing from the offline map near the person. Distances are filled in by [NearbyDescriber]. */
data class MapFeature(
    val name: String,
    val kind: Kind,
    /** OSM value that says what it is: "pharmacy", "mosque", "suburb", "residential", ... */
    val type: String,
    /** For streets: the street's point closest to the person. */
    val lat: Double,
    val lng: Double,
) {
    enum class Kind { PLACE, STREET, LANDMARK }
}

/** Reads the offline map around a point. Android: Mapsforge; tests: a fixed list. */
fun interface PlaceLookup {
    fun featuresNear(lat: Double, lng: Double, radiusM: Double): List<MapFeature>
}

@Serializable
data class NearbyLandmark(val name: String, val type: String, val distanceM: Int, val direction: String)

/**
 * Everything the caller needs to tell the ambulance where they are, ready to read aloud:
 * street, area, the nearest landmarks, the Plus Code and how far the GPS can be trusted.
 * Map parts are empty when the offline map has nothing nearby; the Plus Code is always there.
 */
@Serializable
data class LocationCard(
    val lat: Double,
    val lng: Double,
    val accuracyM: Double,
    val plusCode: String,
    /** "2FX9+XQ Beirut" when a nearby city lets the code be shortened, else the full code. */
    val shortCode: String,
    val street: String? = null,
    /** Other streets within reach when the GPS is not precise enough to pick one. */
    val otherStreets: List<String> = emptyList(),
    val area: String? = null,
    val city: String? = null,
    val landmarks: List<NearbyLandmark> = emptyList(),
) {
    val grade: AccuracyGrade get() = AccuracyGrade.of(accuracyM)

    /** "Bliss Street, Ras Beirut, Beirut" — the address part, or null when the map knows nothing here. */
    fun address(): String? = listOfNotNull(street, area, city).distinct().joinToString(", ").ifBlank { null }

    /** "Fisk Hall (10 m north), Domino's (100 m east)". */
    fun landmarksText(max: Int = 3): String? =
        landmarks.take(max).joinToString(", ") { "${it.name} (${PlaceTalk.friendlyDistance(it.distanceM)} ${it.direction})" }.ifBlank { null }

    /** The location in one block, for the screen and for reading to the dispatcher. */
    fun text(): String = buildString {
        val addr = address()
        if (addr != null) append(addr).append(". ")
        landmarksText()?.let { append("Near ").append(it).append(". ") }
        if (grade >= AccuracyGrade.STREET && otherStreets.isNotEmpty()) append("Could also be ").append(otherStreets.joinToString(" or ")).append(". ")
        append("Plus Code ").append(shortCode).append(". ")
        append("GPS accurate to about ").append(rounded()).append(" m (").append(grade.words).append(").")
    }

    /** Phones report a few metres when they are really this good at best: never claim better than 10 m. */
    fun rounded(): Int = if (accuracyM < 10) 10 else (accuracyM.toInt() / 5) * 5

    companion object {
        /** A card from the GPS alone (no map): still gives the Plus Code and the accuracy. */
        fun basic(lat: Double, lng: Double, accuracyM: Double): LocationCard {
            val code = PlusCode.encode(lat, lng)
            return LocationCard(lat, lng, accuracyM, code, code)
        }
    }
}

object LocationCards {
    /** Features are read within this distance for streets and landmarks; area and city names come from further out. */
    const val RADIUS_M = 300.0

    fun make(places: PlaceLookup?, lat: Double, lng: Double, accuracyM: Double): LocationCard {
        val features = places?.let { p -> runCatching { p.featuresNear(lat, lng, RADIUS_M) }.getOrNull() } ?: return LocationCard.basic(lat, lng, accuracyM)
        return NearbyDescriber.describe(lat, lng, accuracyM, features)
    }
}

/**
 * Turns raw map features near a GPS fix into a [LocationCard]: picks the area and city, the street the
 * person is most likely on, and the few landmarks a stranger could spot and name. Pure, so it is tested
 * without a phone.
 */
object NearbyDescriber {
    /** Landmarks people can see and name from the street. Lower = more useful. */
    private val LANDMARK_RANK = mapOf(
        "hospital" to 0, "clinic" to 1, "police" to 0, "fire_station" to 0, "fuel" to 0, "pharmacy" to 0,
        "mosque" to 0, "church" to 0, "place_of_worship" to 0, "school" to 1, "university" to 1, "college" to 1,
        "bank" to 1, "supermarket" to 1, "mall" to 1, "stadium" to 1, "sports_centre" to 1, "post_office" to 1,
        "townhall" to 1, "bus_station" to 1, "marketplace" to 1, "hotel" to 1, "museum" to 1, "park" to 2,
        "fast_food" to 2, "restaurant" to 2, "cafe" to 2, "bakery" to 2, "atm" to 3, "attraction" to 1, "monument" to 1,
    )
    private val AREA_TYPES = listOf("suburb", "neighbourhood", "quarter", "village", "town", "hamlet")
    private val STREET_SKIP = setOf("steps", "footway", "path", "cycleway", "service", "track", "corridor")

    fun describe(lat: Double, lng: Double, accuracyM: Double, features: List<MapFeature>): LocationCard {
        fun dist(f: MapFeature) = PlaceTalk.distanceAndDirection(lat, lng, f.lat, f.lng)
        val places = features.filter { it.kind == MapFeature.Kind.PLACE }.map { it to dist(it).first }

        // A city when one is near (a town next to Beirut is not where the person is); else a close town.
        val city = places.filter { (f, d) -> f.type == "city" && d <= 15_000 }.minByOrNull { it.second }?.first
            ?: places.filter { (f, d) -> f.type == "town" && d <= 3_000 }.minByOrNull { it.second }?.first
        val area = places.filter { (f, d) -> f.type in AREA_TYPES && f.name != city?.name && d <= 2_000 }.minByOrNull { it.second }?.first
            ?: places.filter { (f, d) -> f.type == "locality" && d <= 700 }.minByOrNull { it.second }?.first

        // Streets: the nearest named road; when the GPS is loose, the other roads it could be.
        val streets = features.filter { it.kind == MapFeature.Kind.STREET && it.type !in STREET_SKIP }
            .map { it.name to dist(it).first }
            .groupBy({ it.first }, { it.second }).mapValues { (_, ds) -> ds.min() }
            .entries.sortedBy { it.value }
        val streetReach = maxOf(60.0, accuracyM * 1.5)
        val street = streets.firstOrNull { it.value <= streetReach }?.key
        val others = streets.drop(1).filter { it.value <= streetReach && it.key != street }.take(2).map { it.key }

        // Landmarks: useful kinds first, then the closest; within what the GPS error allows.
        val reach = (accuracyM * 2).coerceIn(120.0, 300.0)
        val landmarks = features.filter { it.kind == MapFeature.Kind.LANDMARK && it.name.isNotBlank() && it.type in LANDMARK_RANK }
            .map { f -> val (d, dir) = dist(f); Triple(f, d, dir) }
            .filter { it.second <= reach }
            .sortedBy { (f, d, _) -> d * (1.0 + 0.6 * LANDMARK_RANK.getValue(f.type)) }
            .distinctBy { it.first.name.lowercase() }
            // The same shop is often in the map twice (English and Arabic name): one per kind within 30 m.
            .fold(mutableListOf<Triple<MapFeature, Int, String>>()) { kept, c ->
                if (kept.none { k -> k.first.type == c.first.type && PlaceTalk.distanceAndDirection(k.first.lat, k.first.lng, c.first.lat, c.first.lng).first < 30 }) kept += c
                kept
            }
            .take(3)
            .map { (f, d, dir) -> NearbyLandmark(f.name, f.type, d, dir) }

        val code = PlusCode.encode(lat, lng)
        val short = city?.let { c -> PlusCode.shorten(code, c.lat, c.lng).let { s -> if (s != code) "$s ${c.name}" else code } } ?: code
        return LocationCard(lat, lng, accuracyM, code, short, street, others, area?.name, city?.name, landmarks)
    }
}
