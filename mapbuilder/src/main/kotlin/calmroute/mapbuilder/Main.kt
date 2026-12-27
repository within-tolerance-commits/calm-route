package calmroute.mapbuilder

import calmroute.router.*
import java.io.BufferedReader
import java.io.File
import kotlin.system.exitProcess

/** Usage: `osmium cat roads.osm.pbf -f opl | mapbuilder <output> <data date>` */
fun main(args: Array<String>) {
    if (args.size != 2) { System.err.println("Usage: mapbuilder <output> <data date>  (OPL on stdin)"); exitProcess(2) }
    val out = File(args[0])
    val stats = System.`in`.bufferedReader().use { input -> out.outputStream().use { build(input, it, args[1]) } }
    OfflineMap.open(out).close()
    println("$stats, ${out.length() / 1_000_000} MB")
}

/** Reads OSM data in OPL text form (nodes, then ways, then relations, each sorted by id). */
fun build(input: BufferedReader, out: java.io.OutputStream, date: String): String {
    val nodes = Nodes()
    val nodeTags = HashMap<Long, Map<String, String>>()
    val writer = OfflineMapWriter()
    val roads = HashSet<Long>()
    var rules = 0
    for (line in input.lineSequence()) {
        if (line.isEmpty()) continue
        val fields = line.split(' ')
        val id = fields[0].substring(1).toLong()
        fun field(c: Char) = fields.firstOrNull { it.isNotEmpty() && it[0] == c && it !== fields[0] }?.substring(1).orEmpty()
        when (line[0]) {
            'n' -> {
                val lat = field('y'); val lng = field('x')
                if (lat.isEmpty() || lng.isEmpty()) continue
                val p = nodes.add(id, Packed.of(LatLng(lat.toDouble(), lng.toDouble())))
                val tags = tags(field('T'))
                if (tags["highway"] in NODE_KINDS) nodeTags[p] = tags
            }
            'w' -> {
                val tags = tags(field('T'))
                if (RoadLayer.of(tags["highway"]) == null) continue
                val refs = field('N').split(',').filter { it.isNotEmpty() }
                    .map { nodes[it.substring(1).substringBefore('x').toLong()] }.filter { it != Nodes.MISSING }
                if (refs.size < 2) continue
                roads.add(id)
                writer.add(OsmWay(id, refs.toLongArray(), tags))
            }
            'r' -> {
                val tags = tags(field('T'))
                val kind = tags["restriction:motorcar"] ?: tags["restriction"] ?: continue
                if ("motorcar" in tags["except"].orEmpty()) continue
                val members = field('M').split(',').filter { it.isNotEmpty() }.map {
                    Triple(it[0], it.substring(1).substringBefore('@').toLong(), it.substringAfter('@'))
                }
                val via = members.singleOrNull { it.third == "via" && it.first == 'n' } ?: continue
                val at = nodes[via.second]
                if (at == Nodes.MISSING) continue
                fun role(r: String) = members.filter { it.third == r && it.first == 'w' && it.second in roads }
                for (f in role("from")) for (t in role("to")) { writer.add(OsmRestriction(f.second, at, t.second, kind)); rules++ }
            }
        }
    }
    writer.write(out, date, nodeTags)
    return "${roads.size} roads, ${nodes.size} points, $rules turn restrictions"
}

private val NODE_KINDS = setOf("traffic_signals", "crossing", "mini_roundabout")

private fun tags(s: String): Map<String, String> {
    if (s.isEmpty()) return emptyMap()
    val out = HashMap<String, String>()
    for (t in s.split(',')) {
        val k = unescape(t.substringBefore('='))
        if (k in OsmData.kept) out[k] = unescape(t.substringAfter('='))
    }
    return out
}

/** OPL writes awkward characters as %hex%. */
private fun unescape(s: String) =
    if ('%' !in s) s else Regex("%([0-9a-fA-F]+)%").replace(s) { String(Character.toChars(it.groupValues[1].toInt(16))) }

/** Node id to position. Each position is made unique, because it becomes the node's identity. */
private class Nodes {
    private var ids = LongArray(1 shl 20)
    private var at = LongArray(1 shl 20)
    private var taken = LongArray(1 shl 22) { MISSING }
    var size = 0
        private set

    fun add(id: Long, position: Long): Long {
        require(size == 0 || ids[size - 1] < id) { "Nodes must be sorted by id" }
        if (size == ids.size) { ids = ids.copyOf(size * 2); at = at.copyOf(size * 2) }
        if (size * 2 > taken.size) {
            taken = LongArray(taken.size * 2) { MISSING }
            for (i in 0 until size) claim(at[i])
        }
        var p = position
        while (!claim(p)) p = Packed.of(Packed.lat(p), Packed.lng(p) + 1)
        ids[size] = id; at[size] = p; size++
        return p
    }

    private fun claim(p: Long): Boolean {
        var i = ((p * -7046029254386353131L) ushr 20).toInt() and (taken.size - 1)
        while (taken[i] != MISSING) { if (taken[i] == p) return false; i = (i + 1) and (taken.size - 1) }
        taken[i] = p
        return true
    }

    operator fun get(id: Long): Long = ids.binarySearch(id, 0, size).let { if (it < 0) MISSING else at[it] }

    companion object { const val MISSING = Long.MIN_VALUE }
}
