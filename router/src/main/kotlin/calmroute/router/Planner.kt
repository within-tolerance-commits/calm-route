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
        if (starts.isEmpty()) throw MapDataException("No road found near the start.")
        if (goals.isEmpty()) throw MapDataException("No road found near the destination.")
        val fastest = router.route(starts, goals, Weights.NONE, heading)
            ?: throw MapDataException("No driveable route found.")

        val limit = fastest.seconds + prefs.maxExtraMinutes * 60
        var chosen = fastest
        var relaxed = true
        for (scale in doubleArrayOf(1.0, 0.5, 0.25, 0.1)) {
            val w = prefs.weights(scale)
            val p = router.route(starts, goals, w, heading) ?: continue
            if (p.seconds <= limit) { chosen = withoutRetracing(p, starts, goals, w, heading, limit); relaxed = scale < 1.0; break }
        }
        val points = steer(chosen)
        return Plan(chosen, fastest, points.take(MAX_WAYPOINTS), points.size > MAX_WAYPOINTS, relaxed)
    }

    /**
     * The search can't see that it is driving back along a road it already used, for example after going
     * round a block. So look for that afterwards and discourage the return leg.
     */
    private fun withoutRetracing(first: Path, starts: List<Spot>, goals: List<Spot>, w: Weights, heading: Double?, limit: Double): Path {
        if (w.uTurn == 0.0) return first
        var best = first; var current = first
        val avoid = HashSet<Int>()
        repeat(4) {
            if (current.retraced.isEmpty()) return best
            // Either pass could be the one to drop, so discourage both directions.
            for (e in current.retraced) { avoid.add(e.id); e.reverse?.let { avoid.add(it.id) } }
            current = router.route(starts, goals, w, heading, avoid) ?: return best
            if (current.seconds <= limit && current.retraced.sumOf { it.length } < best.retraced.sumOf { it.length }) best = current
        }
        return best
    }

    /**
     * Fewest points that make a plain fastest-route planner reproduce [path]. From each point, drive
     * along the path as far as it is still the fastest way to get there, then pin it down.
     *
     * Google Maps treats each point as a stop and will happily turn round there, so continuing along the
     * path has to be the fastest option even when free to leave in either direction.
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
            router.route(eitherWay(spot), eitherWay(goal), Weights.NONE)?.edges == e.subList(at, i + 1)
        while (pins.size <= MAX_WAYPOINTS) {
            if (natural(path.end, e.lastIndex)) break
            if (at >= e.lastIndex - 1) break // Only the arrival direction is left, which a pin can't fix.
            var lo = at + 1; var hi = e.lastIndex - 1
            while (lo < hi) {
                val m = (lo + hi + 1) / 2
                if (natural(mid(m), m)) lo = m else hi = m - 1
            }
            // Google snaps the point to a road. On a short segment or beside a parallel road that could be the
            // wrong one, and it would then double back to reach it, so prefer a clear spot nearby.
            val near = (lo downTo maxOf(at + 1, lo - 5)).toList()
            val pick = near.firstOrNull { e[it].length >= 60 && graph.clearance(mid(it).pos, e[it]) >= 25 }
                ?: near.firstOrNull { e[it].length >= 40 } ?: lo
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
