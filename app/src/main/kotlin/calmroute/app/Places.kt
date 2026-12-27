package calmroute.app

import android.content.Context
import android.location.Geocoder
import calmroute.router.GoogleMaps
import calmroute.router.LatLng
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Somewhere to start or finish. Until it has been looked up, [pos] is null and [source] says what to look up. */
class Place(val name: String, val pos: LatLng?, val source: String = name) {
    override fun toString() = name

    companion object {
        /** A place from shared text or a link, named properly once it is looked up. */
        fun shared(text: String) = Place(text.lines().first().trim().takeUnless { it.isEmpty() || ':' in it.substringBefore(' ') } ?: "Shared place", null, text)
    }
}

/** Turns typed text, shared links and geo: addresses into a point. Blocking; call off the main thread. */
object Places {
    fun resolve(context: Context, place: Place, near: LatLng?): Place {
        if (place.pos != null) return place
        val text = place.source
        val link = GoogleMaps.findLink(text)
        // Google Maps shares "Name\nhttps://…", sometimes with an address in between.
        val label = text.replace(link.orEmpty(), "").trim().takeUnless { it.isEmpty() || GoogleMaps.parsePoint(it) != null || ':' in it.substringBefore(' ') }
        val full = link?.let { follow(it) } ?: text
        val linkName = GoogleMaps.parseName(full)?.takeIf { GoogleMaps.parsePoint(it) == null }
        GoogleMaps.parsePoint(full)?.let { return Place(label?.lines()?.first() ?: linkName ?: "%.5f, %.5f".format(it.lat, it.lng), it) }
        val query = linkName ?: label?.replace('\n', ' ')
            ?: throw IOException("Couldn't find a place in that link. Try typing the address.")
        val hit = search(context, query, near, 1).firstOrNull() ?: throw IOException("Couldn't find \"$query\".")
        return Place(label?.lines()?.first() ?: query, hit.pos)
    }

    /** Addresses matching what has been typed so far, nearest region first. Empty if the lookup fails. */
    fun suggest(context: Context, query: String): List<Place> =
        runCatching { search(context, query, Locator.lastKnown(context), 5) }.getOrDefault(emptyList())

    @Suppress("DEPRECATION") // The replacement needs API 33, and this already runs in the background.
    private fun search(context: Context, query: String, near: LatLng?, max: Int): List<Place> {
        val geocoder = Geocoder(context)
        val local = near?.let {
            geocoder.getFromLocationName(query, max, it.lat - 1, maxOf(it.lng - 1.5, -180.0), it.lat + 1, minOf(it.lng + 1.5, 180.0))
        }.orEmpty()
        val hits = local.ifEmpty { geocoder.getFromLocationName(query, max).orEmpty() }
        return hits.map { Place(it.getAddressLine(0) ?: query, LatLng(it.latitude, it.longitude)) }
    }

    /** Expands a short link by reading its redirects, stopping as soon as one holds coordinates. */
    private fun follow(start: String): String {
        var url = start
        repeat(6) {
            if (GoogleMaps.parsePoint(url) != null) return url
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            val next = try {
                if (c.responseCode in 300..399) c.getHeaderField("Location") else null
            } finally { c.disconnect() } ?: return url
            val absolute = URL(URL(url), next).toString()
            if (!GoogleMaps.isGoogle(absolute)) return url
            url = absolute
        }
        return url
    }
}
