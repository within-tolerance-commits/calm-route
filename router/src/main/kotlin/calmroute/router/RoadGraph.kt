package calmroute.router

import kotlin.math.abs
import kotlin.math.floor

/** One direction of travel along a road between two junctions. */
class Edge(
    val id: Int,
    val from: Int,
    val to: Int,
    val road: Road,
    val points: List<LatLng>,
    val signals: List<SignalAt>,
) {
    val length = (1 until points.size).sumOf { Geo.distance(points[it - 1], points[it]) }
    val seconds = length / road.metresPerSecond
    /** Headings sampled ~15 m from each junction, to ignore kinks drawn right at the node. */
    val startBearing = Geo.bearing(points.first(), Geo.along(points, 15.0))
    val endBearing = Geo.bearing(Geo.along(points.asReversed(), 15.0), points.last())
    /** The same stretch in the other direction, if traffic runs that way. */
    var reverse: Edge? = null
        internal set
}

/** A signal passed on an edge. Signals at one physical junction share a [cluster]. */
class SignalAt(val cluster: Int, val metresToEnd: Double, val pedestrianOnly: Boolean)

class Road(val wayId: Long, tags: Map<String, String>) {
    val name: String? = tags["name"]
    val ref: String? = tags["ref"]
    private val highway = tags["highway"].orEmpty()
    val link = highway.endsWith("_link")
    val kind = highway.removeSuffix("_link")
    /** Higher is more important. */
    val rank = RANKS.indexOf(kind).coerceAtLeast(0)
    val motorway = kind == "motorway"
    val small = rank <= RANKS.indexOf("unclassified")
    /** How much traffic to expect, from 0.15 on back streets to 1 on main roads. */
    val busyness = when (kind) {
        "motorway", "trunk", "primary" -> 1.0
        "secondary" -> 0.8
        "tertiary" -> 0.4
        else -> 0.15
    }
    val roundabout = tags["junction"] == "roundabout" || tags["junction"] == "circular"
    val toll = tags["toll"] == "yes"
    val oneway = when (tags["oneway"]) {
        "yes", "1", "true" -> 1
        "-1", "reverse" -> -1
        "no" -> 0
        else -> if (roundabout || motorway) 1 else 0
    }
    private val access = tags["motorcar"] ?: tags["motor_vehicle"] ?: tags["vehicle"] ?: tags["access"]
    val open = access !in CLOSED && tags["oneway"] != "reversible"
    val localOnly = access == "destination"
    val metresPerSecond = (parseSpeed(tags["maxspeed"]) ?: DEFAULT_KMH[rank] * if (link) 0.6 else 1.0) *
        (if (small) 0.7 else 0.85) / 3.6

    fun sameRoadAs(o: Road) = wayId == o.wayId || (name != null && name == o.name) || (ref != null && ref == o.ref)

    companion object {
        private val RANKS = listOf(
            "living_street", "road", "residential", "unclassified", "tertiary", "secondary", "primary", "trunk", "motorway",
        )
        private val DEFAULT_KMH = doubleArrayOf(15.0, 40.0, 45.0, 55.0, 60.0, 70.0, 75.0, 95.0, 112.0)
        private val CLOSED = setOf("no", "private", "agricultural", "forestry", "delivery", "customers", "permit", "military")

        private fun parseSpeed(s: String?): Double? {
            val n = s?.takeWhile { it.isDigit() }?.toDoubleOrNull()?.takeIf { it >= 5 } ?: return null
            return (if ("mph" in s) n * 1.609 else n).coerceAtMost(130.0)
        }
    }
}

/** A place on the network: [edge] at [offset] metres from its start. */
class Spot(val edge: Edge, val offset: Double) {
    val pos get() = Geo.along(edge.points, offset)
}

class RoadGraph private constructor(
    val edges: List<Edge>,
    val out: Array<List<Edge>>,
    val into: Array<List<Edge>>,
    private val miniRoundabout: BooleanArray,
    private val restrictions: Map<Int, List<OsmRestriction>>,
    private val mainland: BooleanArray,
) {
    /** No planner thinks it can go faster than this here, whatever its [Habits]. Keeps searches short. */
    internal val topSpeed = (edges.maxOfOrNull { it.road.metresPerSecond } ?: 1.0) * Habits.MAX_SPEED_UP

    fun isMiniRoundabout(node: Int) = miniRoundabout[node]

    fun isBanned(a: Edge, b: Edge): Boolean {
        val uTurn = b === a.reverse
        val rules = restrictions[a.to]?.filter { it.fromWay == a.road.wayId } ?: return false
        if (rules.any { it.kind.startsWith("no_") && it.toWay == b.road.wayId && (it.fromWay != it.toWay || uTurn) }) return true
        val only = rules.filter { it.kind.startsWith("only_") }
        return only.isNotEmpty() && only.none { it.toWay == b.road.wayId }
    }

    /** Nearest road to [p]: one spot per permitted direction. */
    fun snap(p: LatLng): List<Spot> {
        var best: Spot? = null
        var bestD = MAX_SNAP_M
        for (e in edges) {
            if (!mainland[e.from] || !mainland[e.to]) continue
            // A two-way road appears twice with the same shape, so check it once.
            if (e.reverse.let { it != null && it.id < e.id }) continue
            var run = 0.0
            for (i in 1 until e.points.size) {
                val a = e.points[i - 1]; val b = e.points[i]
                val len = Geo.distance(a, b)
                val t = Geo.project(p, a, b)
                val d = Geo.distance(p, Geo.lerp(a, b, t))
                if (d < bestD) { bestD = d; best = Spot(e, run + len * t) }
                run += len
            }
        }
        val s = best ?: return emptyList()
        return listOfNotNull(s, s.edge.reverse?.let { Spot(it, it.length - s.offset) })
    }

    /** Distance from [p], a point on [on], to the nearest other road. */
    fun clearance(p: LatLng, on: Edge): Double {
        var best = MAX_SNAP_M
        val reach = Box.around(p).padded(CLEARANCE_SEARCH_M)
        for (e in edges) {
            if (e === on || e === on.reverse) continue
            for (i in 1 until e.points.size) {
                val a = e.points[i - 1]; val b = e.points[i]
                if (maxOf(a.lat, b.lat) < reach.south || minOf(a.lat, b.lat) > reach.north ||
                    maxOf(a.lng, b.lng) < reach.west || minOf(a.lng, b.lng) > reach.east) continue
                best = minOf(best, Geo.distance(p, Geo.lerp(a, b, Geo.project(p, a, b))))
            }
        }
        return best
    }

    companion object {
        private const val CLEARANCE_SEARCH_M = 60.0
        private const val MAX_SNAP_M = 1000.0
        private const val SIGNAL_CLUSTER_M = 40.0

        fun build(data: OsmData): RoadGraph {
            val roads = data.ways.map { it to Road(it.id, it.tags) }.filter { it.second.open }
            val uses = HashMap<Long, Int>()
            for ((w, _) in roads) for ((i, n) in w.nodes.withIndex())
                uses.merge(n, if (i == 0 || i == w.nodes.lastIndex) 2 else 1, Int::plus)

            val clusters = clusterSignals(data.nodes.values)
            val index = HashMap<Long, Int>()
            val edges = ArrayList<Edge>()

            for ((w, road) in roads) {
                val ns = w.nodes.toList().mapNotNull { data.nodes[it] }
                var start = 0
                for (i in 1 until ns.size) {
                    if (uses.getValue(ns[i].id) < 2 && i != ns.lastIndex) continue
                    val part = ns.subList(start, i + 1)
                    start = i
                    val a = index.getOrPut(part.first().id) { index.size }
                    val b = index.getOrPut(part.last().id) { index.size }
                    fun add(list: List<OsmNode>, f: Int, t: Int, forward: Boolean) =
                        Edge(edges.size, f, t, road, list.map { it.pos }, signalsOn(list, forward, clusters)).also { edges.add(it) }
                    val fwd = if (road.oneway >= 0) add(part, a, b, true) else null
                    val back = if (road.oneway <= 0) add(part.reversed(), b, a, false) else null
                    fwd?.reverse = back
                    back?.reverse = fwd
                }
            }

            val n = index.size
            val out = Array(n) { ArrayList<Edge>(4) }
            val into = Array(n) { ArrayList<Edge>(4) }
            for (e in edges) { out[e.from].add(e); into[e.to].add(e) }
            val mini = BooleanArray(n)
            for ((id, i) in index) mini[i] = data.nodes[id]?.tags?.get("highway") == "mini_roundabout"
            val rules = data.restrictions.filter { it.viaNode in index }.groupBy { index.getValue(it.viaNode) }
            @Suppress("UNCHECKED_CAST")
            return RoadGraph(edges, out as Array<List<Edge>>, into as Array<List<Edge>>, mini, rules, mainland(n, out, into))
        }

        /**
         * The largest set of junctions that can all reach each other, so a trip never starts or ends
         * on a fragment cut off by private roads or the edge of the map. (Kosaraju's algorithm.)
         */
        private fun mainland(n: Int, out: Array<out List<Edge>>, into: Array<out List<Edge>>): BooleanArray {
            val order = IntArray(n); var ordered = 0
            val seen = BooleanArray(n); val nextExit = IntArray(n)
            val stack = IntArray(n); var top: Int
            for (seed in 0 until n) {
                if (seen[seed]) continue
                seen[seed] = true; stack[0] = seed; top = 1
                while (top > 0) {
                    val v = stack[top - 1]
                    if (nextExit[v] == out[v].size) { order[ordered++] = v; top--; continue }
                    val t = out[v][nextExit[v]++].to
                    if (!seen[t]) { seen[t] = true; stack[top++] = t }
                }
            }
            val group = IntArray(n) { -1 }
            var best = -1; var bestSize = 0
            for (i in n - 1 downTo 0) {
                val seed = order[i]
                if (group[seed] >= 0) continue
                group[seed] = seed; stack[0] = seed; top = 1
                var size = 0
                while (top > 0) {
                    val v = stack[--top]; size++
                    for (e in into[v]) if (group[e.from] < 0) { group[e.from] = seed; stack[top++] = e.from }
                }
                if (size > bestSize) { bestSize = size; best = seed }
            }
            return BooleanArray(n) { group[it] == best }
        }

        private class Signal(val cluster: Int, val pedestrian: Boolean)

        private fun clusterSignals(nodes: Collection<OsmNode>): Map<Long, Signal> {
            val result = HashMap<Long, Signal>()
            val centres = ArrayList<LatLng>()
            val grid = HashMap<Pair<Int, Int>, MutableList<Int>>()
            val cell = 0.001 // At least ~40 m of longitude up to 68 degrees latitude.
            val found = nodes.mapNotNull { node ->
                val t = node.tags
                when {
                    t["highway"] == "traffic_signals" -> node to false
                    t["highway"] == "crossing" && (t["crossing"] == "traffic_signals" || t["crossing:signals"] == "yes") -> node to true
                    else -> null
                }
            }.sortedWith(compareBy({ it.second }, { it.first.id }))
            for ((node, ped) in found) {
                val gx = floor(node.pos.lng / cell).toInt(); val gy = floor(node.pos.lat / cell).toInt()
                var c = -1; var cd = SIGNAL_CLUSTER_M
                for (x in gx - 1..gx + 1) for (y in gy - 1..gy + 1) grid[x to y]?.forEach {
                    val d = Geo.distance(centres[it], node.pos)
                    if (d < cd) { cd = d; c = it }
                }
                if (c < 0) {
                    c = centres.size; centres.add(node.pos)
                    grid.getOrPut(gx to gy) { ArrayList() }.add(c)
                }
                result[node.id] = Signal(c, ped)
            }
            return result
        }

        private fun signalsOn(list: List<OsmNode>, forward: Boolean, all: Map<Long, Signal>): List<SignalAt> {
            var found: ArrayList<SignalAt>? = null
            var toEnd = 0.0
            // Excludes the first node: that signal was passed on the previous edge.
            for (i in list.lastIndex downTo 1) {
                val node = list[i]
                val s = all[node.id]
                val facing = node.tags["traffic_signals:direction"] ?: node.tags["direction"]
                if (s != null && facing != (if (forward) "backward" else "forward")) {
                    if (found == null) found = ArrayList(2)
                    found.add(SignalAt(s.cluster, toEnd, s.pedestrian))
                }
                toEnd += Geo.distance(list[i - 1].pos, node.pos)
            }
            return found?.asReversed() ?: emptyList()
        }
    }
}

internal fun Double.within(range: Double) = abs(this) < range
