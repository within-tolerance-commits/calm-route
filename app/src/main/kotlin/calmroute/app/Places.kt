package calmroute.app

import android.content.Context
import android.location.Geocoder
import calmroute.router.GoogleMaps
import calmroute.router.LatLng
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class Destination(val name: String, val pos: LatLng)

/** Turns typed text, shared links and geo: addresses into a point. Blocking; call off the main thread. */
object Places {
    fun resolve(context: Context, text: String, near: LatLng?): Destination {
        val link = GoogleMaps.findLink(text)
        // Google Maps shares "Name\nhttps://…", sometimes with an address in between.
        val label = text.replace(link.orEmpty(), "").trim().takeUnless { it.isEmpty() || GoogleMaps.parsePoint(it) != null || ':' in it.substringBefore(' ') }
        val full = link?.let { follow(it) } ?: text
        val name = label?.lines()?.first() ?: GoogleMaps.parseName(full)?.takeIf { GoogleMaps.parsePoint(it) == null } ?: "Destination"
        GoogleMaps.parsePoint(full)?.let { return Destination(name, it) }
        val query = GoogleMaps.parseName(full) ?: label?.replace('\n', ' ')
            ?: throw IOException("Couldn't find a place in that link. Try typing the address.")
        return Destination(name.takeIf { it != "Destination" } ?: query, geocode(context, query, near))
    }

    @Suppress("DEPRECATION") // The replacement needs API 33, and this already runs in the background.
    private fun geocode(context: Context, query: String, near: LatLng?): LatLng {
        val geocoder = Geocoder(context)
        val local = near?.let {
            geocoder.getFromLocationName(query, 1, it.lat - 1, maxOf(it.lng - 1.5, -180.0), it.lat + 1, minOf(it.lng + 1.5, 180.0))
        }
        val hit = local?.firstOrNull() ?: geocoder.getFromLocationName(query, 1)?.firstOrNull()
            ?: throw IOException("Couldn't find \"$query\".")
        return LatLng(hit.latitude, hit.longitude)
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
