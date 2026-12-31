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

/** The current trip, shared by the app screen and the overlay. Touch only from the main thread. */
object Trip {
    /** Where to start, or null for the current location. */
    var start: Place? = null
        private set
    var finish: Place? = null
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

    // Worker thread only.
    private var graph: RoadGraph? = null
    private var area: MapArea? = null

    fun listen(l: () -> Unit) { listeners.add(l); l() }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = listeners.toList().forEach { it() }

    /** Changes either end, dropping any plan made for the old ones. */
    fun set(start: Place? = this.start, finish: Place? = this.finish) {
        if (start === this.start && finish === this.finish) return
        this.start = start; this.finish = finish
        job++; busy = false; plan = null; status = ""
        changed()
    }

    /** Plans the trip, from the current location if [fromHere], then calls [then] if it worked. */
    fun plan(context: Context, fromHere: Boolean = false, then: () -> Unit = {}) {
        val app = context.applicationContext
        if (fromHere) set(start = null)
        val wantedStart = start
        val wantedFinish = finish ?: return
        val id = ++job
        val settings = Settings(app)
        val prefs = settings.preferences
        val chosenSide = settings.side
        busy = true; plan = null
        fun say(text: String) = main.post { if (id == job) { status = text; changed() } }
        say(if (wantedStart == null) "Finding your location…" else "Looking up the start…")
        worker.execute {
            val result = runCatching {
                val here = if (wantedStart == null) Locator.current(app) else null
                val a = wantedStart?.let { Places.resolve(app, it, Locator.lastKnown(app)) }
                val from = a?.pos ?: LatLng(here!!.latitude, here.longitude)
                if (wantedFinish.pos == null) say("Looking up the destination…")
                val b = Places.resolve(app, wantedFinish, from)
                val to = b.pos!!
                Recents(app).add(listOfNotNull(b, a))
                main.post { if (id == job) { start = a; finish = b; changed() } }
                val g = roads(app, from, to, onTheWay = a == null, ::say)
                say("Planning…")
                val heading = if (here != null && here.hasBearing() && here.speed > 2) here.bearing.toDouble() else null
                Planner(g, chosenSide ?: Locator.driveSide(app, from)).plan(from, to, prefs, heading)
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

    private fun roads(context: Context, from: LatLng, to: LatLng, onTheWay: Boolean, say: (String) -> Unit): RoadGraph {
        val old = area
        graph?.let { if (old != null && old.covers(from, onTheWay) && Geo.distance(old.to, to) < 50) return it }
        graph = null // Free the old map before loading another.
        val next = MapArea(from, to)
        SavedMap.get(context)?.takeIf { it.covers(from) && it.covers(to) }?.let { saved ->
            say("Reading the saved map…")
            // If the file turns out to be damaged, fall through to downloading.
            runCatching { RoadGraph.build(saved.load(next)) }.onSuccess { graph = it; area = next; return it }
        }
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
        val to = finish?.pos ?: return "Plan a route first."
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GoogleMaps.directionsUrl(to, p.waypoints, start?.pos)))
            .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(intent); null } catch (_: ActivityNotFoundException) { "Google Maps isn't installed." }
    }

    fun summary(): String {
        if (busy || status.isNotEmpty()) return status
        val p = plan ?: return ""
        fun row(label: String, x: Path) =
            "$label: ${Math.round(x.seconds / 60)} min, ${"%.1f".format(x.metres / 1000)} km\n" +
                "    ${x.crossings.size} across traffic (${x.busyCrossings} busy) · ${x.lights} lights · ${x.roundabouts} roundabout${if (x.roundabouts == 1) "" else "s"}" +
                (if (x.uTurns > 0) " · ${x.uTurns} U-turn${if (x.uTurns == 1) "" else "s"}" else "")
        return listOfNotNull(
            row("Calm", p.chosen),
            row("Fastest", p.fastest),
            "Times ignore live traffic.",
            "Eased off your options to stay within the extra-time limit.".takeIf { p.relaxed },
            "Too intricate for Google Maps' 9 stops: re-route once you're past the last one.".takeIf { p.truncated },
        ).joinToString("\n")
    }
}
