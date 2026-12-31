package calmroute.router

import java.io.StringReader
import kotlin.test.*

/** Small hand-made towns. Coordinates are grid units of ~222 m; y grows north. */
class Town {
    private val nodes = LinkedHashMap<String, Pair<Double, Double>>()
    private val nodeTags = HashMap<String, String>()
    private val ways = ArrayList<String>()
    private val rels = ArrayList<String>()
    private fun nid(n: String) = nodes.keys.indexOf(n) + 1

    fun node(n: String, x: Double, y: Double, tags: String = "") = apply { nodes[n] = x to y; nodeTags[n] = tags }
    fun way(id: Int, path: String, kind: String = "secondary", extra: String = "") = apply {
        ways += """{"type":"way","id":$id,"nodes":[${path.split(" ").joinToString(",") { nid(it).toString() }}],"tags":{"highway":"$kind","name":"W$id"${if (extra.isEmpty()) "" else ",$extra"}}}"""
    }
    fun ban(from: Int, via: String, to: Int, kind: String) = apply {
        rels += """{"type":"relation","id":1,"members":[{"type":"way","ref":$from,"role":"from"},{"type":"node","ref":${nid(via)},"role":"via"},{"type":"way","ref":$to,"role":"to"}],"tags":{"type":"restriction","restriction":"$kind"}}"""
    }
    fun at(x: Double, y: Double) = LatLng(y * U, x * U)
    fun json(): String {
        val ns = nodes.map { (k, v) -> """{"type":"node","id":${nid(k)},"lat":${v.second * U},"lon":${v.first * U}${nodeTags[k]!!.let { if (it.isEmpty()) "" else ",\"tags\":{$it}" }}}""" }
        return """{"version":0.6,"elements":[${(ways + ns + rels).joinToString(",")}]}"""
    }
    fun graph() = RoadGraph.build(OsmData.parse(StringReader(json())))
    companion object { const val U = 0.002; const val LIGHTS = "\"highway\":\"traffic_signals\"" }
}

/** n x n grid of two-way streets. [jitter] shifts junctions so no two routes tie exactly. */
fun grid(n: Int, lights: Set<Pair<Int, Int>> = emptySet(), jitter: java.util.Random? = null, kind: String = "secondary") = Town().apply {
    fun j() = (jitter?.nextDouble() ?: 0.5) * 0.2 - 0.1
    for (x in 0 until n) for (y in 0 until n)
        node("$x-$y", x + j(), y + j(), if (x to y in lights) Town.LIGHTS else "")
    for (i in 0 until n) {
        way(100 + i, (0 until n).joinToString(" ") { "$it-$i" }, kind)
        way(200 + i, (0 until n).joinToString(" ") { "$i-$it" }, kind)
    }
}

class RouterTest {
    private val noLimit = Preferences(smallRoads = 0, maxExtraMinutes = 60)
    private val off = Preferences(crossTraffic = 0, trafficLights = 0, roundabouts = 0, uTurns = 0, smallRoads = 0, motorways = 0)

    @Test fun `turn across traffic depends on the side of the road`() {
        val t = grid(3); val g = t.graph()
        // North up the middle, then east: a right turn.
        fun crossings(side: DriveSide) = Planner(g, side).plan(t.at(1.0, 0.5), t.at(1.5, 1.0), off, heading = 0.0).chosen.crossings.size
        assertEquals(1, crossings(DriveSide.LEFT))
        assertEquals(0, crossings(DriveSide.RIGHT))
    }

    @Test fun `goes round the block instead of crossing traffic`() {
        val t = grid(5); val g = t.graph()
        for ((side, x) in listOf(DriveSide.LEFT to 2.5, DriveSide.RIGHT to 1.5)) {
            val plan = Planner(g, side).plan(t.at(2.0, 1.5), t.at(x, 2.0), noLimit.copy(crossTraffic = 3), heading = 0.0)
            assertEquals(1, plan.fastest.crossings.size, "$side")
            assertEquals(0, plan.chosen.crossings.size, "$side")
            assertTrue(plan.extraSeconds > 0)
            assertTrue(plan.waypoints.isNotEmpty())
        }
    }

    @Test fun `avoids lights when a parallel road has none`() {
        val t = grid(5, lights = setOf(1 to 2, 2 to 2, 3 to 2)); val g = t.graph()
        val prefs = off.copy(trafficLights = 3, maxExtraMinutes = 60)
        val plan = Planner(g, DriveSide.LEFT).plan(t.at(0.2, 2.0), t.at(3.8, 2.0), prefs)
        assertEquals(3, plan.fastest.lights)
        assertEquals(0, plan.chosen.lights)
    }

    @Test fun `respects extra time limit`() {
        val t = grid(5); val g = t.graph()
        val plan = Planner(g, DriveSide.LEFT).plan(t.at(2.0, 1.5), t.at(2.5, 2.0), noLimit.copy(maxExtraMinutes = 0), 0.0)
        assertTrue(plan.extraSeconds <= 0.001)
        assertTrue(plan.relaxed)
    }

    @Test fun `a cluster of signals at one junction counts once`() {
        val t = Town().node("a", 0.0, 0.0).node("s1", 0.95, 0.0, Town.LIGHTS).node("j", 1.0, 0.0, Town.LIGHTS)
            .node("s2", 1.05, 0.0, Town.LIGHTS).node("b", 2.0, 0.0).node("c", 1.0, 1.0)
            .way(1, "a s1 j s2 b").way(2, "j c")
        assertEquals(1, Planner(t.graph(), DriveSide.LEFT).plan(t.at(0.1, 0.0), t.at(1.9, 0.0), off).chosen.lights)
    }

    @Test fun `signals facing the other way are ignored`() {
        val t = Town().node("a", 0.0, 0.0).node("s", 0.5, 0.0, Town.LIGHTS + ",\"traffic_signals:direction\":\"backward\"")
            .node("b", 1.0, 0.0).way(1, "a s b")
        val p = Planner(t.graph(), DriveSide.LEFT)
        assertEquals(0, p.plan(t.at(0.1, 0.0), t.at(0.9, 0.0), off).chosen.lights)
        assertEquals(1, p.plan(t.at(0.9, 0.0), t.at(0.1, 0.0), off).chosen.lights)
    }

    @Test fun `bends and one-way junctions are not crossings`() {
        // A right-hand bend with nothing else there.
        val bend = Town().node("a", 0.0, 0.0).node("b", 0.0, 1.0).node("c", 1.0, 1.0).way(1, "a b").way(2, "b c")
        assertEquals(0, Planner(bend.graph(), DriveSide.LEFT).plan(bend.at(0.0, 0.2), bend.at(0.8, 1.0), off).chosen.crossings.size)
        // One-way onto one-way: nobody is coming.
        val ow = Town().node("a", 0.0, 0.0).node("j", 0.0, 1.0).node("n", 0.0, 2.0).node("c", 1.0, 1.0)
            .way(1, "a j n", extra = "\"oneway\":\"yes\"").way(2, "j c", extra = "\"oneway\":\"yes\"")
            .way(3, "n c", extra = "\"oneway\":\"yes\"").way(4, "c a", extra = "\"oneway\":\"yes\"")
        assertEquals(0, Planner(ow.graph(), DriveSide.LEFT).plan(ow.at(0.0, 0.2), ow.at(0.4, 1.0), off).chosen.crossings.size)
    }

    @Test fun `driving straight over a bigger road is a crossing`() {
        fun town(kind: String) = Town().node("a", 0.0, 0.0).node("j", 1.0, 0.0).node("b", 2.0, 0.0).node("n", 1.0, 1.0).node("s", 1.0, -1.0)
            .way(1, "a j b", "residential").way(2, "n j s", kind)
        fun crossings(t: Town) = Planner(t.graph(), DriveSide.LEFT).plan(t.at(0.1, 0.0), t.at(1.9, 0.0), off).chosen.crossings.size
        assertEquals(1, crossings(town("primary")))
        assertEquals(0, crossings(town("residential")))
    }

    @Test fun `turning across a dual carriageway counts once`() {
        val t = Town().node("w0", 0.0, 0.0).node("w1", 0.0, 1.0).node("w2", 0.0, 2.0)
            .node("e0", 0.08, 0.0).node("e1", 0.08, 1.0).node("e2", 0.08, 2.0).node("x", 1.0, 1.0)
            .way(1, "w0 w1 w2", "primary", "\"oneway\":\"yes\"").way(2, "e2 e1 e0", "primary", "\"oneway\":\"yes\"")
            .way(3, "w1 e1 x", "tertiary").way(4, "w2 e2", "primary").way(5, "e0 w0", "primary")
        val p = Planner(t.graph(), DriveSide.LEFT).plan(t.at(0.0, 0.3), t.at(0.8, 1.0), off)
        assertEquals(1, p.fastest.crossings.size)
    }

    @Test fun `obeys turn restrictions`() {
        val t = grid(3).ban(201, "1-1", 101, "no_right_turn")
        val p = Planner(t.graph(), DriveSide.LEFT).plan(t.at(1.0, 0.5), t.at(1.5, 1.0), off, 0.0)
        assertTrue(p.chosen.metres > 500)
        val t2 = grid(3).ban(201, "1-1", 201, "only_straight_on")
        val p2 = Planner(t2.graph(), DriveSide.LEFT).plan(t2.at(1.0, 0.5), t2.at(1.5, 1.0), off, 0.0)
        assertTrue(p2.chosen.metres > 500)
    }

    @Test fun `no waypoints when already the fastest route`() {
        val t = grid(5); val g = t.graph()
        val p = Planner(g, DriveSide.LEFT).plan(t.at(0.2, 2.0), t.at(3.8, 2.0), Preferences())
        assertEquals(emptyList(), p.waypoints)
    }

    @Test fun `waypoints reproduce the chosen route on the fastest-only router`() {
        val rnd = java.util.Random(7)
        var exact = 0; var total = 0; var crossOurs = 0; var crossDriven = 0; var crossFast = 0
        repeat(100) {
            val lights = (0 until 60).map { rnd.nextInt(12) to rnd.nextInt(12) }.toSet()
            val t = grid(12, lights, rnd); val g = t.graph()
            val from = t.at(rnd.nextInt(11) + 0.4, rnd.nextInt(12).toDouble())
            val to = t.at(rnd.nextInt(12).toDouble(), rnd.nextInt(11) + 0.6)
            val plan = Planner(g, DriveSide.LEFT).plan(from, to, noLimit)
            if (plan.truncated) return@repeat
            // Drive leg by leg as Google would, free to turn round at each waypoint.
            val r = Router(g, DriveSide.LEFT)
            var leaving = g.snap(from)
            val driven = ArrayList<Edge>()
            for (stop in plan.waypoints + to) {
                val leg = r.route(leaving, g.snap(stop), Weights.NONE)!!
                driven += if (driven.isEmpty()) leg.edges else if (leg.edges.first() === driven.last()) leg.edges.drop(1) else leg.edges
                leaving = g.snap(stop)
                crossDriven += leg.crossings.size
            }
            total++
            if (plan.chosen.edges == driven) exact++
            crossOurs += plan.chosen.crossings.size; crossFast += plan.fastest.crossings.size
        }
        println("steering: $exact/$total exact; crossings fastest=$crossFast planned=$crossOurs driven=$crossDriven")
        // Not every arrival side can be forced, so a few differ at the very end.
        assertTrue(total >= 80 && exact >= total * 0.8)
        assertTrue(crossDriven < crossFast / 2)
    }

    @Test fun `does not loop round the block to avoid a quiet turn`() {
        fun crossings(kind: String): Pair<Int, Int> {
            val t = grid(5, kind = kind)
            val p = Planner(t.graph(), DriveSide.LEFT).plan(t.at(2.0, 1.5), t.at(2.5, 2.0), noLimit.copy(crossTraffic = 3), 0.0)
            return p.chosen.crossings.size to p.waypoints.size
        }
        assertEquals(1 to 0, crossings("residential"))
        assertEquals(0, crossings("primary").first)
    }

    @Test fun `planners with other habits are not sent back on themselves`() {
        val rnd = java.util.Random(3)
        var turnBacks = 0; var drives = 0
        repeat(40) {
            val lights = (0 until 40).map { rnd.nextInt(10) to rnd.nextInt(10) }.toSet()
            val t = grid(10, lights, rnd, "primary"); val g = t.graph()
            val from = t.at(rnd.nextInt(9) + 0.4, rnd.nextInt(10).toDouble()); val to = t.at(rnd.nextInt(10).toDouble(), rnd.nextInt(9) + 0.6)
            val stops = listOf(from) + Planner(g, DriveSide.LEFT).plan(from, to, noLimit).waypoints + to
            // None of these are among the habits the planner checks against.
            for (seed in 10..13) {
                val w = Weights.fastest(Habits(signal = 6.0 + seed % 4 * 6, cross = 5.0 + seed % 3 * 8, noise = 0.15, seed = seed))
                val legs = stops.zipWithNext { a, b -> Router(g, DriveSide.LEFT).route(g.snap(a), g.snap(b), w)!! }
                turnBacks += legs.zipWithNext().count { (a, b) -> b.start.edge === a.end.edge.reverse }; drives++
            }
        }
        assertTrue(turnBacks <= drives / 40, "$turnBacks turn-backs in $drives drives")
    }

    @Test fun `counts and avoids U-turns through a median gap`() {
        // Divided north-south road: heading north on the west side, the finish is on the southbound side.
        val t = Town().node("w0", 0.0, 0.0).node("w1", 0.0, 2.0).node("w2", 0.0, 4.0)
            .node("e0", 0.08, 0.0).node("e1", 0.08, 2.0).node("e2", 0.08, 4.0).node("a", 1.0, 4.0).node("b", 1.0, 1.0).node("c", 0.08, 1.9)
            .way(1, "w0 w1 w2", "primary", "\"oneway\":\"yes\"").way(2, "e2 e1 c e0", "primary", "\"oneway\":\"yes\"")
            .way(3, "w1 e1", "primary").way(4, "w2 e2 a", "primary").way(5, "a b c", "primary").way(6, "e0 w0", "primary")
        val p = Planner(t.graph(), DriveSide.LEFT)
        fun go(level: Int) = p.plan(t.at(0.0, 1.0), t.at(0.08, 1.0), off.copy(uTurns = level, maxExtraMinutes = 60)).chosen
        assertEquals(1, go(0).uTurns)
        assertEquals(0, go(3).uTurns)
    }

    @Test fun `going right round a roundabout is a U-turn, going across is not`() {
        val t = Town().node("w", -2.0, 0.0).node("e", 2.0, 0.0).node("rw", -0.1, 0.0).node("rn", 0.0, 0.1).node("re", 0.1, 0.0).node("rs", 0.0, -0.1).node("n", 0.0, 2.0)
            .way(1, "w rw").way(2, "e re").way(3, "n rn").way(4, "rw rn re rs rw", extra = "\"junction\":\"roundabout\"").way(5, "w n")
        val g = t.graph()
        fun uTurns(to: LatLng, back: Boolean): Int {
            val gr = g; val router = Router(gr, DriveSide.LEFT)
            val start = gr.snap(t.at(-1.0, 0.0)).first { Geo.turn(90.0, it.edge.endBearing).let { d -> d in -20.0..20.0 } }
            val goals = gr.snap(to).filter { !back || Geo.turn(270.0, it.edge.endBearing).let { d -> d in -20.0..20.0 } }
            return router.route(listOf(start), goals, Weights.NONE)!!.uTurns
        }
        assertEquals(0, uTurns(t.at(1.0, 0.0), back = false))
        assertEquals(1, uTurns(t.at(-0.5, 0.0), back = true))
    }

    @Test fun `never starts on a road that leads nowhere`() {
        // Hundreds of one-way stubs come first, one of them right by the start.
        val t = Town().node("p", 0.0, 0.0).node("q", 2.0, 0.0).node("r", 1.0, 2.0)
        for (i in 0 until 300) t.node("s$i", 0.5 + i * 0.001, 0.05).node("e$i", 0.5 + i * 0.001, 0.1).way(1000 + i, "s$i e$i", extra = "\"oneway\":\"yes\"")
        t.way(1, "p q").way(2, "q r").way(3, "r p")
        assertTrue(Planner(t.graph(), DriveSide.LEFT).plan(t.at(0.6, 0.06), t.at(1.2, 1.6), off).chosen.metres > 100)
    }

    @Test fun `map server errors are reported`() {
        assertFailsWith<MapDataException> { OsmData.parse(StringReader("""{"elements":[],"remark":"runtime error: Query timed out"}""")) }
    }
}

class GoogleMapsTest {
    @Test fun `reads points from links`() {
        val pin = LatLng(53.3498, -6.2603)
        for (s in listOf(
            "https://www.google.com/maps/place/The+Spire/@53.1,-6.1,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d53.3498!4d-6.2603",
            "https://maps.google.com/?q=53.3498,-6.2603", "https://www.google.com/maps/search/53.3498,+-6.2603",
            "https://consent.google.com/ml?continue=https://www.google.com/maps/place/X/data%3D!3d53.3498!4d-6.2603",
            "geo:53.3498,-6.2603", "geo:0,0?q=53.3498,-6.2603(The+Spire)", "google.navigation:q=53.3498,-6.2603", "53.3498, -6.2603",
        )) assertEquals(pin, GoogleMaps.parsePoint(s), s)
        assertNull(GoogleMaps.parsePoint("12 Main Street, Cork"))
    }

    @Test fun `reads names and rejects other hosts`() {
        assertEquals("The Spire", GoogleMaps.parseName("https://www.google.com/maps/place/The+Spire/data=x"))
        assertEquals("https://maps.app.goo.gl/abc", GoogleMaps.findLink("The Spire\nhttps://maps.app.goo.gl/abc"))
        assertNull(GoogleMaps.findLink("https://evil.example/google.com"))
        assertFalse(GoogleMaps.isGoogle("https://google.com.evil.example/"))
        assertTrue(GoogleMaps.isGoogle("https://www.google.co.uk/maps"))
    }

    @Test fun `a chosen start is shown rather than navigated`() = assertEquals(
        "https://www.google.com/maps/dir/?api=1&destination=1.500000%2C-2.000000&travelmode=driving&origin=1.000000%2C-1.000000",
        GoogleMaps.directionsUrl(LatLng(1.5, -2.0), emptyList(), LatLng(1.0, -1.0)),
    )

    @Test fun `a long trip's map is only reused for starts it has small streets for`() {
        val a = MapArea(LatLng(53.0, -6.0), LatLng(53.3, -6.0)); val halfway = LatLng(53.15, -6.0)
        assertTrue(a.covers(halfway, onTheWay = true))
        assertFalse(a.covers(halfway, onTheWay = false))
        assertTrue(a.covers(LatLng(53.001, -6.0), onTheWay = false))
    }

    @Test fun `writes directions links`() = assertEquals(
        "https://www.google.com/maps/dir/?api=1&destination=1.500000%2C-2.000000&travelmode=driving&dir_action=navigate&waypoints=1.000000%2C-1.000000%7C1.200000%2C-1.100000",
        GoogleMaps.directionsUrl(LatLng(1.5, -2.0), listOf(LatLng(1.0, -1.0), LatLng(1.2, -1.1))),
    )
}
