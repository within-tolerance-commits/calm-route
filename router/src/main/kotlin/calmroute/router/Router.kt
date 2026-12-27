package calmroute.router

import java.util.PriorityQueue
import kotlin.math.abs

/** Levels run 0 (don't care) to 3 (avoid hard). */
data class Preferences(
    val crossTraffic: Int = 2,
    val trafficLights: Int = 2,
    val roundabouts: Int = 0,
    /** U-turns, including via a median gap or right round a roundabout, and doubling back on yourself. */
    val uTurns: Int = 2,
    val smallRoads: Int = 1,
    val motorways: Int = 0,
    val avoidTolls: Boolean = false,
    /** Lights usually hold oncoming traffic, so a turn across it there is much less of a problem. */
    val easierAtLights: Boolean = true,
    val maxExtraMinutes: Int = 10,
) {
    internal fun weights(scale: Double = 1.0) = Weights(
        cross = scale * doubleArrayOf(0.0, 60.0, 150.0, 400.0)[crossTraffic],
        light = scale * doubleArrayOf(0.0, 12.0, 30.0, 75.0)[trafficLights],
        roundabout = scale * doubleArrayOf(0.0, 20.0, 60.0, 150.0)[roundabouts],
        uTurn = scale * doubleArrayOf(0.0, 60.0, 200.0, 600.0)[uTurns],
        small = scale * doubleArrayOf(0.0, 0.3, 1.0, 3.0)[smallRoads],
        motorway = scale * doubleArrayOf(0.0, 0.3, 1.0, 5.0)[motorways],
        toll = if (avoidTolls) 1200.0 else 0.0,
        crossAtLights = if (easierAtLights) 0.35 else 1.0,
    )
}

/** Extra seconds the driver would accept to avoid one of each thing (or, for roads, per second driven). */
internal class Weights(
    val cross: Double, val light: Double, val roundabout: Double, val uTurn: Double,
    val small: Double, val motorway: Double, val toll: Double, val crossAtLights: Double,
) {
    companion object { val NONE = Weights(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0) }
}

class Path(
    val edges: List<Edge>,
    val start: Spot,
    val end: Spot,
    val seconds: Double,
    val metres: Double,
    val crossings: List<LatLng>,
    val lights: Int,
    val roundabouts: Int,
    val uTurns: Int,
) {
    /** Stretches driven again in the opposite direction, as the edges of the second pass. */
    val retraced: List<Edge> by lazy {
        val seen = HashSet<Int>()
        edges.filter { seen.add(it.id); it.reverse?.id in seen }
    }

    val points: List<LatLng> by lazy {
        val all = ArrayList<LatLng>()
        for ((i, e) in edges.withIndex()) {
            val lo = if (i == 0) start.offset else 0.0
            val hi = if (i == edges.lastIndex) end.offset else e.length
            all.add(Geo.along(e.points, lo))
            var run = 0.0
            for (k in 1 until e.points.size) {
                run += Geo.distance(e.points[k - 1], e.points[k])
                if (run > lo && run < hi) all.add(e.points[k])
            }
            all.add(Geo.along(e.points, hi))
        }
        all
    }
}

/**
 * A* over road segments rather than junctions, so the cost of each turn can depend on where you
 * came from.
 */
class Router(private val graph: RoadGraph, private val side: DriveSide) {

    /** State on reaching the end of [edge]. */
    private class Label(
        val edge: Edge, val prev: Label?, val cost: Double, val seconds: Double,
        val lastSignal: Int, val sinceSignal: Double, val sinceCross: Double,
        val crossed: Boolean, val lights: Int, val enteredRoundabout: Boolean, val goal: Spot?,
        /** Heading before the current run of closely spaced turns, or null when not in one. */
        val before: Double?, val uTurned: Boolean,
    )

    private class Queued(val label: Label, val estimate: Double)

    internal fun route(starts: List<Spot>, goals: List<Spot>, w: Weights, heading: Double? = null, avoid: Set<Int> = emptySet()): Path? {
        if (starts.isEmpty() || goals.isEmpty()) return null
        val target = goals.first().pos
        val goalsByEdge = goals.groupBy { it.edge.id }
        val done = BooleanArray(graph.edges.size)
        val best = DoubleArray(graph.edges.size) { Double.POSITIVE_INFINITY }
        val queue = PriorityQueue<Queued>(1024) { a, b -> a.estimate.compareTo(b.estimate) }

        fun push(l: Label) {
            if (l.goal == null) {
                if (l.cost >= best[l.edge.id]) return
                best[l.edge.id] = l.cost
            }
            val h = if (l.goal != null) 0.0 else Geo.distance(l.edge.points.last(), target) / Road.TOP_SPEED
            queue.add(Queued(l, l.cost + h))
        }

        for (s in starts) {
            // When already moving, starting the other way would mean an immediate U-turn.
            val wrongWay = heading != null && !Geo.turn(heading, s.edge.startBearing).within(100.0) &&
                !Geo.turn(heading, s.edge.endBearing).within(100.0)
            val base = if (wrongWay) 300.0 else 0.0
            goalsByEdge[s.edge.id]?.filter { it.offset >= s.offset }?.forEach { push(drive(null, s.edge, s.offset, it, w, base)) }
            push(drive(null, s.edge, s.offset, null, w, base))
        }

        while (true) {
            val l = (queue.poll() ?: return null).label
            if (l.goal != null) return finish(l, starts)
            if (done[l.edge.id]) continue
            done[l.edge.id] = true
            val exits = graph.out[l.edge.to]
            for (next in exits) {
                if (next === l.edge.reverse && exits.size > 1) continue
                if (graph.isBanned(l.edge, next)) continue
                val extra = if (next.id in avoid) w.uTurn else 0.0
                goalsByEdge[next.id]?.forEach { push(drive(l, next, 0.0, it, w, extra)) }
                if (!done[next.id]) push(drive(l, next, 0.0, null, w, extra))
            }
        }
    }

    private fun drive(prev: Label?, e: Edge, startOffset: Double, goal: Spot?, w: Weights, base: Double): Label {
        val metres = (goal?.offset ?: e.length) - startOffset
        var seconds = metres / e.road.metresPerSecond
        var penalty = base
        if (e.road.small) penalty += seconds * w.small
        if (e.road.motorway) penalty += seconds * w.motorway
        if (e.road.localOnly) penalty += 90
        if (e.road.toll && prev?.edge?.road?.toll != true) penalty += w.toll

        var crossed = false
        var entered = false
        var before: Double? = null
        var uTurned = false
        var sinceCross = prev?.sinceCross ?: FAR
        if (prev != null) {
            val delta = Geo.turn(prev.edge.endBearing, e.startBearing)
            val atLights = prev.sinceSignal < NEAR_M
            if (!delta.within(TURN_DEG)) seconds += 3
            if (e === prev.edge.reverse) { seconds += 20; penalty += 120 }
            // Crossing a dual carriageway passes two junction nodes; that is one manoeuvre.
            if (sinceCross > NEAR_M && crossesTraffic(prev.edge, e, delta)) {
                crossed = true
                sinceCross = 0.0
                seconds += if (atLights) 5 else 10
                penalty += w.cross * if (atLights) w.crossAtLights else 1.0
            }
            entered = e.road.roundabout && !prev.edge.road.roundabout || graph.isMiniRoundabout(e.from)
            if (entered) { seconds += 4; penalty += w.roundabout }

            // Follow the heading through closely spaced turns, so that turning back through a gap in
            // the median or right round a roundabout counts, not just reversing on the spot.
            val close = prev.edge.road.roundabout || prev.edge.length < U_TURN_M
            before = prev.before.takeIf { close } ?: prev.edge.endBearing.takeIf { !delta.within(TURN_DEG) || e.road.roundabout }
            if (!e.road.roundabout && before != null && (e === prev.edge.reverse || !Geo.turn(before, e.startBearing).within(150.0))) {
                uTurned = true
                penalty += w.uTurn
                before = null
            }
        }

        var lastSignal = prev?.lastSignal ?: -1
        var sinceSignal = (prev?.sinceSignal ?: FAR) + metres
        var lights = 0
        for (s in e.signals) {
            val at = e.length - s.metresToEnd
            if (at < startOffset || (goal != null && at > goal.offset)) continue
            sinceSignal = if (s.pedestrianOnly) sinceSignal else s.metresToEnd
            if (s.cluster == lastSignal) continue
            lastSignal = s.cluster
            if (s.pedestrianOnly) { seconds += 4; penalty += w.light * 0.4 }
            else { seconds += 12; penalty += w.light; lights++ }
        }
        return Label(
            e, prev, (prev?.cost ?: 0.0) + seconds + penalty, (prev?.seconds ?: 0.0) + seconds,
            lastSignal, sinceSignal, sinceCross + metres, crossed, lights, entered, goal, before, uTurned,
        )
    }

    private fun crossesTraffic(a: Edge, b: Edge, delta: Double): Boolean {
        if (a.road.roundabout || b.road.roundabout || graph.isMiniRoundabout(a.to)) return false
        val others = graph.into[a.to].filter { it !== a && it !== b.reverse }
        val exits = graph.out[a.to].filter { it !== a.reverse && it !== b }
        if (others.isEmpty() && exits.isEmpty()) return false // Just a bend.
        fun bearingOf(e: Edge) = Geo.turn(a.endBearing, e.endBearing + 180) * side.crossSign
        val s = delta * side.crossSign

        if (delta.within(TURN_DEG)) {
            // Straight over a bigger road, or over the far carriageway while completing a turn.
            return others.any {
                abs(bearingOf(it)) in 45.0..135.0 && !it.road.link &&
                    (it.road.rank > maxOf(a.road.rank, b.road.rank) ||
                        (it.reverse == null && a.length < NEAR_M && it.road.rank >= a.road.rank))
            }
        }
        if (s < TURN_DEG) return false

        val straighter = exits.any { abs(Geo.turn(a.endBearing, it.startBearing)) < abs(delta) }
        if (!straighter && s < 80 && a.road.sameRoadAs(b.road)) return false // The main road bends.

        // Conflicts come from anyone approaching between straight ahead and the road we turn into.
        return graph.into[a.to].any { it !== a && bearingOf(it) in -TURN_DEG..(s + TURN_DEG) }
    }

    private fun finish(last: Label, starts: List<Spot>): Path {
        val labels = generateSequence(last) { it.prev }.toList().asReversed()
        val start = starts.first { it.edge === labels.first().edge }
        val end = last.goal!!
        return Path(
            labels.map { it.edge }, start, end, last.seconds,
            labels.sumOf { it.edge.length } - start.offset - (end.edge.length - end.offset),
            labels.filter { it.crossed }.map { it.edge.points.first() },
            labels.sumOf { it.lights }, labels.count { it.enteredRoundabout },
            labels.count { it.uTurned },
        )
    }

    private companion object {
        const val FAR = 1e9
        const val NEAR_M = 45.0
        const val U_TURN_M = 60.0
        const val TURN_DEG = 35.0
    }
}
