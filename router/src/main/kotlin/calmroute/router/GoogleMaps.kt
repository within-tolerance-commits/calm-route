package calmroute.router

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Reading places out of Google Maps links, and writing directions links. */
object GoogleMaps {
    /**
     * Without an [origin], navigation starts straight away from the current location. Google Maps can
     * only navigate from where you are, so with one it shows the route instead.
     */
    fun directionsUrl(destination: LatLng, waypoints: List<LatLng>, origin: LatLng? = null): String {
        val start = if (origin == null) "&dir_action=navigate" else "&origin=${fmt(origin)}"
        val via = if (waypoints.isEmpty()) "" else "&waypoints=" + waypoints.joinToString("%7C") { fmt(it) }
        return "https://www.google.com/maps/dir/?api=1&destination=${fmt(destination)}&travelmode=driving$start$via"
    }

    private fun fmt(p: LatLng) = "%.6f%%2C%.6f".format(Locale.ROOT, p.lat, p.lng)

    private const val NUM = """(-?\d{1,3}(?:\.\d+)?)"""
    // The pin itself, then explicit coordinates. The "@" pair is only the map view, so it comes last.
    private val patterns = listOf(
        Regex("""!3d$NUM!4d$NUM"""),
        Regex("""[?&](?:q|query|ll|destination|daddr)=(?:loc:)?$NUM,\s*\+?$NUM"""),
        Regex("""/(?:search|place)/$NUM,\s*\+?$NUM"""),
        Regex("""^(?:geo|google\.navigation):(?:q=)?$NUM,$NUM"""),
        Regex("""^\s*$NUM\s*,\s*$NUM\s*$"""),
        Regex("""@$NUM,$NUM"""),
    )

    fun parsePoint(text: String): LatLng? {
        val t = decode(text)
        for (p in patterns) {
            val hits = p.findAll(t).mapNotNull { m ->
                val lat = m.groupValues[1].toDouble(); val lng = m.groupValues[2].toDouble()
                LatLng(lat, lng).takeIf { lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0) }
            }.toList()
            // With several pins (a directions link) the destination is the last.
            if (hits.isNotEmpty()) return hits.last()
        }
        return null
    }

    /** A place name or address carried by a link, for geocoding. */
    fun parseName(text: String): String? {
        val m = Regex("""/place/([^/@?]+)""").find(text) ?: Regex("""[?&](?:q|query|destination|daddr)=([^&]+)""").find(text)
            ?: Regex("""^(?:geo|google\.navigation):q=([^&]+)""").find(text) ?: return null
        return decode(m.groupValues[1]).trim().ifEmpty { null }
    }

    fun findLink(text: String): String? =
        Regex("""https://\S+""").findAll(text).map { it.value }.firstOrNull { isGoogle(it) }

    /** Only ever follow links to Google itself. */
    fun isGoogle(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        return u.scheme == "https" &&
            (host == "goo.gl" || host.endsWith(".goo.gl") || Regex("""(.+\.)?google\.(com|[a-z]{2}|com?\.[a-z]{2})""").matches(host))
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
