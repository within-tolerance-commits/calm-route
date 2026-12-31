package calmroute.router

class Plan(
    /** What we expect Google Maps to drive when given [waypoints]. */
    val chosen: Path,
    val fastest: Path,
    /** Stops that steer Google Maps, in order. */
    val waypoints: List<LatLng>,
    /** More stops were needed than Google Maps accepts, so the last stretch is Google's choice. */
    val truncated: Boolean,
    /** Preferences had to be relaxed to respect the extra-time limit. */
    val relaxed: Boolean,
) {
    val extraSeconds get() = chosen.seconds - fastest.seconds
}

/**
 * Google Maps does its own routing between the stops we give it, so the best route on paper is no use
 * unless it survives that. Several routes are proposed, each is "driven" the way Google might, and the
 * one that comes out calmest as driven wins. Fewer stops are better, so any that don't earn their
 * place are dropped.
 */
class Planner(private val graph: RoadGraph, side: DriveSide, private val budgetMs: Long = 5000) {
    private val router = Router(graph, side)

    fun plan(from: LatLng, to: LatLng, prefs: Preferences, heading: Double? = null): Plan {
        val starts = graph.snap(from)
        val goals = graph.snap(to)
        if (starts.isEmpty()) throw MapDataException("No road found near the start.")
        if (goals.isEmpty()) throw MapDataException("No road found near the destination.")
        val fastest = router.route(starts, goals, Weights.NONE, heading)
            ?: throw MapDataException("No driveable route found.")
        val limit = fastest.seconds + prefs.maxExtraMinutes * 60
        val trial = Trial(starts, goals, heading, prefs.weights())
        val deadline = System.nanoTime() + budgetMs * 1_000_000

        var best = trial.drive(emptyList())!!
        var truncated = false
        var relaxed = false
        val tried = HashSet<List<Edge>>()
        for (scale in doubleArrayOf(1.0, 0.5, 0.25, 0.1)) {
            val w = prefs.weights(scale)
            val found = router.route(starts, goals, w, heading) ?: continue
            if (found.seconds > limit) { relaxed = true; continue }
            val path = withoutRetracing(found, starts, goals, w, heading, limit)
            if (!tried.add(path.edges)) continue
            for (habits in listOf(listOf(Habits.OURS), Habits.PLAUSIBLE)) {
                val pins = steer(path, habits, deadline)
                var option = trial.drive(pins.take(MAX_WAYPOINTS)) ?: continue
                val certain = option.certain
                while (option.pins.isNotEmpty() && System.nanoTime() < deadline) {
                    val simpler = option.pins.indices.mapNotNull { i -> trial.drive(option.pins.filterIndexed { k, _ -> k != i }) }
                        .minByOrNull { it.score } ?: break
                    if (simpler.score > option.score) break
                    option = simpler
                }
                if (option.score < best.score && option.path.seconds <= limit) {
                    best = option
                    truncated = pins.size > MAX_WAYPOINTS && option.pins.size == MAX_WAYPOINTS
                }
                if (certain) break // Every kind of planner already agrees on this route.
            }
            if (System.nanoTime() > deadline) break
        }
        return Plan(best.path, fastest, best.pins.map { it.pos }, truncated, relaxed)
    }

    private class Driven(val pins: List<Spot>, val path: Path, val score: Double, val certain: Boolean)

    /** Drives lists of stops as Google might, and scores the results by the driver's preferences. */
    private inner class Trial(val starts: List<Spot>, val goals: List<Spot>, val heading: Double?, val wants: Weights) {
        private inner class Leg(val path: Path, val cost: Double)
        private val legs = HashMap<Triple<Edge?, Edge?, Habits>, Leg?>()

        private fun leg(from: Spot?, to: Spot?, habits: Habits) = legs.getOrPut(Triple(from?.edge, to?.edge, habits)) {
            router.route(from?.let(::eitherWay) ?: starts, to?.let(::eitherWay) ?: goals, Weights.fastest(habits), heading.takeIf { from == null })
                ?.let { p -> router.replay(p, wants).let { (same, cost) -> Leg(same, cost) } }
        }

        fun drive(pins: List<Spot>): Driven? {
            var shown: Path? = null
            var certain = true
            val costs = Habits.PLAUSIBLE.map { habits ->
                val stops = listOf(null) + pins + null
                val driven = (1 until stops.size).map { leg(stops[it - 1], stops[it], habits) ?: return null }
                val turnBacks = (1 until driven.size).count { driven[it].path.start.edge === driven[it - 1].path.end.edge.reverse }
                val whole = join(driven.map { it.path }, turnBacks)
                // Our own habits come first in the list, so the rest are compared with them.
                if (habits === Habits.OURS) shown = whole else if (whole.edges != shown!!.edges) certain = false
                driven.sumOf { it.cost } + turnBacks * maxOf(wants.uTurn, TURN_BACK_S) + if (whole.retraced.isEmpty()) 0.0 else wants.uTurn
            }
            // Leans towards the worst case: being sent the wrong way once is worse than a small gain.
            val score = (costs.average() + costs.max()) / 2 + pins.size * STOP_S
            return Driven(pins, shown!!, score, certain)
        }

        private fun join(parts: List<Path>, turnBacks: Int): Path {
            val edges = ArrayList<Edge>()
            for (p in parts) for ((i, e) in p.edges.withIndex()) if (i > 0 || edges.lastOrNull() !== e) edges.add(e)
            return Path(
                edges, parts.first().start, parts.last().end, parts.sumOf { it.seconds }, parts.sumOf { it.metres },
                parts.flatMap { it.crossings }, parts.sumOf { it.busyCrossings }, parts.sumOf { it.lights }, parts.sumOf { it.roundabouts },
                parts.sumOf { it.uTurns } + turnBacks,
            )
        }
    }

    /** Google can arrive at a stop, and leave it, in either direction. */
    private fun eitherWay(s: Spot) = listOfNotNull(s, s.edge.reverse?.let { Spot(it, it.length - s.offset) })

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
     * Fewest stops that make fastest-route planners with all of these [habits] reproduce [path]. From
     * each stop, follow the path as far as it is still the fastest way to get there, then pin it down.
     */
    private fun steer(path: Path, habits: List<Habits>, deadline: Long): List<Spot> {
        val e = path.edges
        val pins = ArrayList<Spot>()
        var at = 0
        var spot = path.start
        fun mid(i: Int) = Spot(e[i], e[i].length / 2)
        fun natural(goal: Spot, i: Int) = habits.all {
            router.route(eitherWay(spot), eitherWay(goal), Weights.fastest(it))?.edges == e.subList(at, i + 1)
        }
        // Out of time, a partial list is still safe: it gets test driven like any other.
        while (pins.size <= MAX_WAYPOINTS && System.nanoTime() < deadline) {
            if (natural(path.end, e.lastIndex)) break
            if (at >= e.lastIndex - 1) break // Only the arrival direction is left, which a stop can't fix.
            // Look close first and double the distance each time: short searches are much quicker.
            var lo = at + 1; var hi = e.lastIndex - 1; var step = 4
            while (lo < hi) {
                val m = minOf(at + step, hi)
                if (!natural(mid(m), m)) { hi = m - 1; break }
                lo = m; step *= 2
            }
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
            pins.add(spot)
        }
        return pins
    }

    companion object {
        /** Documented limit for Google Maps URLs. */
        const val MAX_WAYPOINTS = 9
        /** What each stop must save, in seconds: Google announces every one. */
        private const val STOP_S = 40.0
        /** Least cost of turning round at a stop, even for drivers who don't mind U-turns. */
        private const val TURN_BACK_S = 120.0
    }
}
