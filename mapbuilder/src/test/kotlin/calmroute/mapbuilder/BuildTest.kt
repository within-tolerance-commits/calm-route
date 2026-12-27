package calmroute.mapbuilder

import calmroute.router.*
import java.io.File
import java.io.IOException
import kotlin.test.*

class BuildTest {
    // A road and a side road straddling a tile edge at 144.9 E, with lights and a banned turn.
    // Nodes 3 and 5 sit at the same position without being joined.
    private val opl = """
        n1 T x144.8900000 y-37.8000000
        n2 Thighway=traffic_signals,foo=bar x144.8990000 y-37.8000000
        n3 T x144.9100000 y-37.8000000
        n4 T x144.8990000 y-37.7950000
        n5 T x144.9100000 y-37.8000000
        n6 T x144.9100000 y-37.7950000
        w10 Thighway=primary,name=Big%20%Rd%2c%%20%East,surface=paved Nn1,n2,n3
        w11 Thighway=residential,name=Side Nn2,n4
        w12 Thighway=residential Nn5,n6
        w13 Thighway=footway Nn1,n4
        r20 Ttype=restriction,restriction=no_left_turn Mw10@from,n2@via,w11@to
    """.trimIndent()

    private fun map(use: (File) -> Unit) {
        val f = File.createTempFile("test", ".calmmap")
        try { f.outputStream().use { build(opl.reader().buffered(), it, "2026-12-01") }; use(f) } finally { f.delete() }
    }

    @Test fun `round trip`() = map { f ->
        OfflineMap.open(f).use { m ->
            assertEquals("2026-12-01", m.date)
            assertTrue(m.covers(LatLng(-37.8, 144.89)))
            assertFalse(m.covers(LatLng(-36.0, 144.89)))
            val d = m.load(MapArea(LatLng(-37.8, 144.891), LatLng(-37.8, 144.909)))
            assertEquals(setOf(10L, 11L, 12L), d.ways.map { it.id }.toSet())
            assertEquals(3, d.ways.size)
            val big = d.ways.first { it.id == 10L }
            assertEquals(mapOf("highway" to "primary", "name" to "Big Rd, East"), big.tags)
            assertEquals(LatLng(-37.8, 144.89), d.nodes.getValue(big.nodes[0]).pos)
            assertEquals("traffic_signals", d.nodes.getValue(big.nodes[1]).tags["highway"])
            assertEquals(6, d.nodes.size, "stacked nodes stay separate")
            assertEquals(big.nodes[1], d.restrictions.single().viaNode)
            val plan = Planner(RoadGraph.build(d), DriveSide.LEFT).plan(LatLng(-37.8, 144.891), LatLng(-37.8, 144.905), Preferences())
            assertEquals(1, plan.chosen.lights)
        }
    }

    @Test fun `partial downloads are rejected`() = map { f ->
        f.writeBytes(f.readBytes().dropLast(5).toByteArray())
        assertFailsWith<IOException> { OfflineMap.open(f) }
    }
}
