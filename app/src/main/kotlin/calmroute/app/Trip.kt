package calmroute.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import calmroute.router.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** A chosen starting point and the text it was looked up from. */
class Start(val text: String, val pos: LatLng)

/** The current trip, shared by the app screen and the overlay. Touch only from the main thread. */
object Trip {
    var destination: Destination? = null
        private set
    /** Where the plan starts, or null for the current location. */
    var origin: Start? = null
        private set
    var plan: Plan? = null
        private set
    var status: String = ""
        private set
    var busy = false
        private set

    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var job = 0
    private var lastStart: Start? = null

    // Worker thread only.
    private var graph: RoadGraph? = null
    private var area: MapArea? = null

    fun listen(l: () -> Unit) { listeners.add(l); l() }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = listeners.toList().forEach { it() }

    /**
     * Plans to [query], or to the existing destination when null, then calls [then] if it worked.
     * Starts at [startText], or the current location when null.
     */
    fun plan(context: Context, query: String? = null, startText: String? = null, then: () -> Unit = {}) {
        val app = context.applicationContext
        val known = destination
        val knownStart = lastStart?.takeIf { it.text == startText }
        if (query == null && known == null) return
        val id = ++job
        val settings = Settings(app)
        val prefs = settings.preferences
        val chosenSide = settings.side
        busy = true; plan = null
        if (query != null) destination = null
        fun say(text: String) = main.post { if (id == job) { status = text; changed() } }
        say(if (startText == null) "Finding your location…" else "Looking up the start…")
        worker.execute {
            val result = runCatching {
                val here = if (startText == null) Locator.current(app) else null
                val start = startText?.let { knownStart ?: Start(it, Places.resolve(app, it, Locator.lastKnown(app)).pos) }
                val from = start?.pos ?: LatLng(here!!.latitude, here.longitude)
                val to = if (query == null) known!! else {
                    say("Looking up the destination…")
                    Places.resolve(app, query, from)
                }
                main.post { if (id == job) { destination = to; origin = start; if (start != null) lastStart = start } }
                val g = roads(from, to.pos, onTheWay = start == null, ::say)
                say("Planning…")
                val heading = if (here != null && here.hasBearing() && here.speed > 2) here.bearing.toDouble() else null
                Planner(g, chosenSide ?: Locator.driveSide(app, from)).plan(from, to.pos, prefs, heading)
            }
            main.post {
                if (id != job) return@post // Superseded by a newer request.
                busy = false
                plan = result.getOrNull()
                status = result.exceptionOrNull()?.let { explain(it) }.orEmpty()
                changed()
                if (result.isSuccess) then()
            }
        }
    }

    private fun explain(e: Throwable) = when (e) {
        is OutOfMemoryError -> "That area has too many roads for this phone. Try a shorter trip."
        is java.net.UnknownHostException -> "No internet connection."
        is java.net.SocketTimeoutException -> "The map server took too long. Try again shortly."
        else -> e.message ?: "Something went wrong (${e.javaClass.simpleName})."
    }

    private fun roads(from: LatLng, to: LatLng, onTheWay: Boolean, say: (String) -> Unit): RoadGraph {
        val old = area
        graph?.let { if (old != null && old.covers(from, onTheWay) && Geo.distance(old.to, to) < 50) return it }
        graph = null // Free the old map before loading another.
        val next = MapArea(from, to)
        say("Downloading roads…")
        val c = URL("https://overpass-api.de/api/interpreter").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 100_000
            c.setRequestProperty("User-Agent", "CalmRoute/0.1 (Android)")
            c.doOutput = true
            c.outputStream.use { it.write(("data=" + URLEncoder.encode(next.query, "UTF-8")).toByteArray()) }
            when (val code = c.responseCode) {
                200 -> Unit
                429, 503, 504 -> throw IOException("The free map server is busy. Try again in a minute.")
                else -> throw IOException("Map server error ($code).")
            }
            val g = RoadGraph.build(c.inputStream.bufferedReader().use { OsmData.parse(it) })
            graph = g; area = next
            return g
        } finally { c.disconnect() }
    }

    /** Hands the route to Google Maps. Returns an error message, or null on success. */
    fun openInGoogleMaps(context: Context): String? {
        val p = plan ?: return "Plan a route first."
        val d = destination ?: return "Plan a route first."
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GoogleMaps.directionsUrl(d.pos, p.waypoints, origin?.pos)))
            .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(intent); null } catch (_: ActivityNotFoundException) { "Google Maps isn't installed." }
    }

    fun summary(): String {
        if (busy || status.isNotEmpty()) return status
        val p = plan ?: return ""
        fun row(label: String, x: Path) =
            "$label: ${Math.round(x.seconds / 60)} min, ${"%.1f".format(x.metres / 1000)} km\n" +
                "    ${x.crossings.size} across traffic · ${x.lights} lights · ${x.roundabouts} roundabouts"
        return listOfNotNull(
            origin?.let { "From ${it.text.lines().first()}" },
            row("Calm", p.chosen),
            row("Fastest", p.fastest),
            "Times ignore live traffic.",
            "Eased off your options to stay within the extra-time limit.".takeIf { p.relaxed },
            "Too intricate for Google Maps' 9 stops: re-route once you're past the last one.".takeIf { p.truncated },
        ).joinToString("\n")
    }
}
