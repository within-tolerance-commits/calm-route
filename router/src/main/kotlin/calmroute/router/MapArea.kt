package calmroute.router

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

class Box(val south: Double, val west: Double, val north: Double, val east: Double) {
    operator fun contains(p: LatLng) = p.lat in south..north && p.lng in west..east

    fun padded(metres: Double): Box {
        val dLat = metres / 111_195
        val dLng = dLat / cos((south + north) / 2 * PI / 180)
        return Box(south - dLat, west - dLng, north + dLat, east + dLng)
    }

    override fun toString() = "%.5f,%.5f,%.5f,%.5f".format(java.util.Locale.ROOT, south, west, north, east)

    companion object {
        fun around(a: LatLng, b: LatLng = a) =
            Box(min(a.lat, b.lat), min(a.lng, b.lng), max(a.lat, b.lat), max(a.lng, b.lng))
    }
}

/** Road importance, most important first. */
enum class RoadLayer(val kinds: List<String>) {
    MAIN(listOf("motorway", "trunk", "primary", "secondary")),
    THROUGH(listOf("tertiary")),
    LOCAL(listOf("unclassified", "residential", "living_street", "road"));

    companion object {
        fun of(highway: String?): RoadLayer? = highway?.removeSuffix("_link")?.let { k -> entries.firstOrNull { k in it.kinds } }
    }
}

/**
 * Which roads to download for a trip. Short trips get every public road. Longer trips get every
 * road near each end and only through roads in between, so the download stays manageable.
 */
class MapArea(val from: LatLng, val to: LatLng) {
    private val km = Geo.distance(from, to) / 1000
    val bounds: Box = Box.around(from, to).padded(max(1500.0, km * 1000 * 0.2).coerceAtMost(8000.0))

    /** Whether this download is also good for a trip starting at [p]. */
    fun covers(p: LatLng, onTheWay: Boolean) =
        p in bounds && (km <= ALL_ROADS_KM || onTheWay || Geo.distance(p, from) < 2000)

    init {
        if (km > MAX_KM) throw MapDataException("That's ${km.toInt()} km away; the limit is $MAX_KM km.")
    }

    /** Boxes to load, each with the least important [RoadLayer] wanted there. */
    val parts: List<Pair<Box, RoadLayer>> = when {
        km <= ALL_ROADS_KM -> listOf(bounds to RoadLayer.LOCAL)
        else -> listOf(
            bounds to if (km <= 50) RoadLayer.THROUGH else RoadLayer.MAIN,
            Box.around(from).padded(3000.0) to RoadLayer.LOCAL,
            Box.around(to).padded(3000.0) to RoadLayer.LOCAL,
        )
    }

    /** The same request for the online map server. */
    val query: String
        get() {
            val ways = parts.joinToString("") { (box, least) ->
                val kinds = RoadLayer.entries.filter { it <= least }.flatMap { it.kinds }.joinToString("|")
                "way[highway~\"^($kinds)(_link)?$\"]($box);"
            }
            return "[out:json][timeout:90];($ways)->.w;.w out body qt;node(w.w);out body qt;" +
                "relation[~\"^restriction\"~\".\"](bw.w);out body qt;"
        }

    companion object {
        const val MAX_KM = 150
        private const val ALL_ROADS_KM = 12
    }
}
