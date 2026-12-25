package calmroute.router

class Plan(
    val chosen: Path,
    val fastest: Path,
    /** Points that steer Google Maps onto [chosen], in order. */
    val waypoints: List<LatLng>,
    /** More points were needed than Google Maps accepts, so the last stretch is Google's choice. */
    val truncated: Boolean,
    /** Preferences had to be relaxed to respect the extra-time limit. */
    val relaxed: Boolean,
) {
    val extraSeconds get() = chosen.seconds - fastest.seconds
}

class Planner(private val graph: RoadGraph, side: DriveSide) {
    private val router = Router(graph, side)

    fun plan(from: LatLng, to: LatLng, prefs: Preferences, heading: Double? = null): Plan {
        val starts = graph.snap(from)
        val goals = graph.snap(to)
        if (starts.isEmpty()) throw MapDataException("No road found near your location.")
        if (goals.isEmpty()) throw MapDataException("No road found near the destination.")
        val fastest = router.route(starts, goals, Weights.NONE, heading)
            ?: throw MapDataException("No driveable route found.")

        val limit = fastest.seconds + prefs.maxExtraMinutes * 60
        var chosen = fastest
        var relaxed = true
        for (scale in doubleArrayOf(1.0, 0.5, 0.25, 0.1)) {
            val p = router.route(starts, goals, prefs.weights(scale), heading) ?: continue
            if (p.seconds <= limit) { chosen = p; relaxed = scale < 1.0; break }
        }
        val points = steer(chosen)
        return Plan(chosen, fastest, points.take(MAX_WAYPOINTS), points.size > MAX_WAYPOINTS, relaxed)
    }

    /**
     * Fewest points that make a plain fastest-route planner reproduce [path]. From each point, drive
     * along the path as far as it is still the fastest way to get there, then pin it down.
     */
    internal fun steer(path: Path): List<LatLng> {
        val e = path.edges
        val pins = ArrayList<LatLng>()
        var at = 0
        var spot = path.start
        fun mid(i: Int) = Spot(e[i], e[i].length / 2)
        /** Google may arrive from either side, so our direction has to be the one it would pick. */
        fun eitherWay(s: Spot) = listOfNotNull(s, s.edge.reverse?.let { Spot(it, it.length - s.offset) })
        fun natural(goal: Spot, i: Int) =
            router.route(listOf(spot), eitherWay(goal), Weights.NONE)?.edges == e.subList(at, i + 1)
        while (pins.size <= MAX_WAYPOINTS) {
            if (natural(path.end, e.lastIndex)) break
            if (at >= e.lastIndex - 1) break // Only the arrival direction is left, which a pin can't fix.
            var lo = at + 1; var hi = e.lastIndex - 1
            while (lo < hi) {
                val m = (lo + hi + 1) / 2
                if (natural(mid(m), m)) lo = m else hi = m - 1
            }
            // A pin on a very short segment could snap to the wrong road, so prefer a longer one nearby.
            val pick = (lo downTo maxOf(at + 1, lo - 3)).firstOrNull { e[it].length >= 40 } ?: lo
            at = pick
            spot = mid(pick)
            pins.add(spot.pos)
        }
        return pins
    }

    companion object {
        /** Documented limit for Google Maps URLs. */
        const val MAX_WAYPOINTS = 9
    }
}
