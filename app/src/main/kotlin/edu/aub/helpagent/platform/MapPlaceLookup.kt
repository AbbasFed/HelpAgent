package edu.aub.helpagent.platform

import android.content.Context
import edu.aub.helpagent.core.location.MapFeature
import edu.aub.helpagent.core.location.PlaceLookup
import edu.aub.helpagent.ui.StreetMapData
import kotlinx.coroutines.runBlocking
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import kotlin.math.cos

/**
 * Reads names from the offline Lebanon map (the same file the map screen draws): streets and
 * landmarks within a few hundred metres, area and city names from further out. English names where
 * the map has them, otherwise the local (usually Arabic) name. No network.
 */
class MapPlaceLookup(private val context: Context) : PlaceLookup {
    private var map: MapFile? = null
    private var unavailable = false

    @Synchronized
    override fun featuresNear(lat: Double, lng: Double, radiusM: Double): List<MapFeature> {
        val mf = open() ?: return emptyList()
        val out = ArrayList<MapFeature>()
        // Streets and landmarks: detailed tiles close by.
        for (tile in tiles(lat, lng, radiusM, 16)) {
            val r = mf.readNamedItems(tile) ?: continue
            for (p in r.pois) feature(p.tags, listOf(p.position), lat, lng, pointOnly = true)?.takeIf { it.kind != MapFeature.Kind.PLACE }?.let(out::add)
            for (w in r.ways) feature(w.tags, w.latLongs.flatMap { it.toList() }, lat, lng, pointOnly = false)?.let(out::add)
        }
        // Area and city names are sparse points: look further out on coarser tiles.
        for ((radius, zoom) in listOf(PLACE_RADIUS_M to 14.toByte(), CITY_RADIUS_M to 12.toByte())) for (tile in tiles(lat, lng, radius, zoom)) {
            val r = mf.readNamedItems(tile) ?: continue
            for (p in r.pois) feature(p.tags, listOf(p.position), lat, lng, pointOnly = true)?.takeIf { it.kind == MapFeature.Kind.PLACE }?.let(out::add)
        }
        return out.distinctBy { Triple(it.name, it.kind, it.type) to (it.lat * 1e4).toLong() }
    }

    private fun open(): MapFile? {
        map?.let { return it }
        if (unavailable || !StreetMapData.available(context)) { unavailable = true; return null }
        val file = runBlocking { StreetMapData.file(context) } ?: return null
        return runCatching { MapFile(file, "en") }.getOrNull()?.also { map = it }
    }

    private fun tiles(lat: Double, lng: Double, radiusM: Double, zoom: Byte): List<Tile> {
        val dLat = radiusM / 111_320.0
        val dLng = radiusM / (111_320.0 * cos(Math.toRadians(lat)))
        val x0 = MercatorProjection.longitudeToTileX(lng - dLng, zoom); val x1 = MercatorProjection.longitudeToTileX(lng + dLng, zoom)
        val y0 = MercatorProjection.latitudeToTileY(lat + dLat, zoom); val y1 = MercatorProjection.latitudeToTileY(lat - dLat, zoom)
        return (x0..x1).flatMap { x -> (y0..y1).map { y -> Tile(x, y, zoom, 256) } }
    }

    /** Classifies one map item; for lines (streets) the point closest to the person is used. */
    private fun feature(tags: List<Tag>, points: List<LatLong>, lat: Double, lng: Double, pointOnly: Boolean): MapFeature? {
        val name = tags.firstOrNull { it.key == "name" }?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        fun tag(k: String) = tags.firstOrNull { it.key == k }?.value
        val near = if (pointOnly || points.size < 2) points.firstOrNull() ?: return null else closestPoint(points, lat, lng)
        tag("place")?.let { return MapFeature(name, MapFeature.Kind.PLACE, it, near.latitude, near.longitude) }
        tag("highway")?.takeIf { !pointOnly }?.let { return MapFeature(name, MapFeature.Kind.STREET, it, near.latitude, near.longitude) }
        val type = tag("amenity")?.let { if (it == "place_of_worship") tag("religion")?.let { r -> mapOf("muslim" to "mosque", "christian" to "church")[r] } ?: it else it }
            ?: tag("shop") ?: tag("tourism") ?: tag("leisure") ?: tag("historic")
            ?: tag("building")?.takeIf { it in setOf("mosque", "church", "hospital", "school", "university", "college") }
            ?: return null
        return MapFeature(name, MapFeature.Kind.LANDMARK, type, near.latitude, near.longitude)
    }

    /** Nearest point on a polyline, in a local flat projection (fine at street scale). */
    private fun closestPoint(points: List<LatLong>, lat: Double, lng: Double): LatLong {
        val k = cos(Math.toRadians(lat))
        var best = points.first(); var bestD = Double.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val a = points[i]; val b = points[i + 1]
            val ax = (a.longitude - lng) * k; val ay = a.latitude - lat
            val bx = (b.longitude - lng) * k; val by = b.latitude - lat
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = px * px + py * py
            if (d < bestD) { bestD = d; best = LatLong(lat + py, lng + px / k) }
        }
        return best
    }

    companion object { const val PLACE_RADIUS_M = 2_500.0; const val CITY_RADIUS_M = 15_000.0 }
}
