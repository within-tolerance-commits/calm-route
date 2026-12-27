package calmroute.app

import android.content.Context
import android.location.Address
import android.location.Geocoder
import calmroute.router.Box
import calmroute.router.Geo
import calmroute.router.GoogleMaps
import calmroute.router.LatLng
import calmroute.router.MapArea
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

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
        val hit = search(context, query, near, 1).firstOrNull() ?: throw IOException("Couldn't find \"$query\" nearby. Try adding the suburb, or use the pin button.")
        return Place(label?.lines()?.first() ?: query, hit.pos)
    }

    /** Addresses matching what has been typed so far, nearest first. Empty if the lookup fails. */
    fun suggest(context: Context, query: String, near: LatLng?): List<Place> =
        runCatching { search(context, query, near, 5) }.getOrDefault(emptyList())

    /**
     * Looks close by first, then across the country. The phone's lookup is worldwide and happily offers
     * the other side of the planet, so anywhere that couldn't be driven to is dropped.
     */
    private fun search(context: Context, query: String, near: LatLng?, max: Int): List<Place> {
        val country = Locator.country(context, near)
        val local = near?.let { lookup(context, query, Box.around(it).padded(100_000.0), max) }.orEmpty()
        val national = if (local.size >= max) emptyList()
            else lookup(context, "$query, ${Locale("", country).getDisplayCountry(Locale.ENGLISH)}", null, max)
        return (local + national)
            .filter { it.hasLatitude() && it.hasLongitude() }
            .map { it to LatLng(it.latitude, it.longitude) }
            .filter { (a, p) -> a.countryCode.equals(country, ignoreCase = true) || (near != null && Geo.distance(near, p) < MapArea.MAX_KM * 1000) }
            // The whole country is a valid match for "nonsense, Australia", but not a useful one.
            .filter { (a, _) -> a.locality != null || a.thoroughfare != null || a.subLocality != null || a.postalCode != null }
            .sortedBy { (_, p) -> if (near == null) 0.0 else Geo.distance(near, p) }
            .map { (a, p) -> Place(a.getAddressLine(0) ?: query, p) }
            .distinctBy { it.name }.take(max)
    }

    /** The phone's own address lookup. Replaceable for tests. */
    @Suppress("DEPRECATION") // The replacement needs API 33, and this already runs in the background.
    internal var lookup: (Context, String, Box?, Int) -> List<Address> = { context, query, box, max ->
        val g = Geocoder(context)
        (if (box == null) g.getFromLocationName(query, max)
        else g.getFromLocationName(query, max, box.south, box.west, box.north, box.east)).orEmpty()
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
