package calmroute.router

import java.io.*
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** A point in millionths of a degree (about 10 cm), packed so it can also serve as a node id. */
object Packed {
    fun of(latE6: Int, lngE6: Int): Long = (latE6.toLong() shl 32) or (lngE6.toLong() and 0xFFFFFFFFL)
    fun lat(p: Long) = (p shr 32).toInt()
    fun lng(p: Long) = p.toInt()
    fun toLatLng(p: Long) = LatLng(lat(p) / 1e6, lng(p) / 1e6)
    fun of(p: LatLng) = of(Math.round(p.lat * 1e6).toInt(), Math.round(p.lng * 1e6).toInt())
}

/**
 * A region's roads in one file, for planning without a connection.
 *
 * Layout: header, tile index, then for each 0.1 degree tile one deflated block per [RoadLayer] and one
 * for turn restrictions. A road appears in every tile it touches. Nodes have no ids of their own:
 * their position identifies them, and [OfflineMapWriter] is given positions that are already unique.
 */
class OfflineMap private constructor(private val file: RandomAccessFile, val date: String, private val tiles: Map<Int, Tile>) : Closeable {
    private class Tile(val offset: Long, val sizes: IntArray)

    /** True if there are roads within about a kilometre of [p]. */
    fun covers(p: LatLng) = keys(Box.around(p).padded(1000.0)).any { it in tiles }

    fun load(area: MapArea): OsmData {
        val nodes = HashMap<Long, OsmNode>()
        val ways = HashMap<Long, OsmWay>()
        val rules = ArrayList<OsmRestriction>()
        // Boxes overlap, so work out the most detail wanted in each tile first.
        val wanted = HashMap<Int, RoadLayer>()
        for ((box, least) in area.parts) for (k in keys(box)) if (k in tiles) wanted.merge(k, least) { a, b -> maxOf(a, b) }
        for ((k, least) in wanted) {
            val tile = tiles.getValue(k)
            var at = tile.offset
            for ((i, size) in tile.sizes.withIndex()) {
                if (size > 0 && (i == RULES || i <= least.ordinal)) {
                    val raw = ByteArray(size)
                    synchronized(file) { file.seek(at); file.readFully(raw) }
                    val inflater = Inflater()
                    try {
                        val input = DataInputStream(BufferedInputStream(InflaterInputStream(ByteArrayInputStream(raw), inflater)))
                        if (i == RULES) readRules(input, rules) else readRoads(input, nodes, ways)
                    } finally { inflater.end() }
                }
                at += size
            }
        }
        return OsmData(nodes, ways.values.toList(), rules)
    }

    override fun close() = file.close()

    companion object {
        private const val MAGIC = 0x43414C4D // "CALM"
        private const val VERSION = 1
        private const val TILE_E6 = 100_000
        internal val RULES = RoadLayer.entries.size
        internal val BLOCKS = RULES + 1

        /** Opens [path], or throws [IOException] if it is damaged, incomplete or from another version. */
        fun open(path: File): OfflineMap {
            val file = RandomAccessFile(path, "r")
            try {
                val input = DataInputStream(BufferedInputStream(FileInputStream(file.fd), 1 shl 16))
                if (input.readInt() != MAGIC || input.readInt() != VERSION) throw IOException("Not a map this version can read.")
                if (input.readLong() != file.length()) throw IOException("The saved map is incomplete.")
                val date = input.readUTF()
                val count = input.readInt()
                val tiles = HashMap<Int, Tile>(count * 2)
                repeat(count) { tiles[input.readInt()] = Tile(input.readLong(), IntArray(BLOCKS) { input.readInt() }) }
                return OfflineMap(file, date, tiles)
            } catch (e: Throwable) { file.close(); throw e }
        }

        internal fun writeHeader(out: DataOutputStream, date: String, tiles: Map<Int, List<ByteArray>>) {
            val dateBytes = ByteArrayOutputStream().also { DataOutputStream(it).writeUTF(date) }.size()
            var at = 4L + 4 + 8 + dateBytes + 4 + tiles.size * (4L + 8 + 4 * BLOCKS)
            val length = at + tiles.values.sumOf { t -> t.sumOf { it.size.toLong() } }
            out.writeInt(MAGIC); out.writeInt(VERSION); out.writeLong(length); out.writeUTF(date); out.writeInt(tiles.size)
            for ((k, blocks) in tiles) {
                out.writeInt(k); out.writeLong(at)
                for (b in blocks) { out.writeInt(b.size); at += b.size }
            }
        }

        fun tileOf(p: Long) = key(Math.floorDiv(Packed.lat(p), TILE_E6), Math.floorDiv(Packed.lng(p), TILE_E6))
        private fun key(y: Int, x: Int) = (y + 900) * 3600 + (x + 1800)

        private fun keys(b: Box): List<Int> {
            fun cell(d: Double) = Math.floorDiv(Math.round(d * 1e6).toInt(), TILE_E6)
            return (cell(b.south)..cell(b.north)).flatMap { y -> (cell(b.west)..cell(b.east)).map { x -> key(y, x) } }
        }

        private fun readRoads(d: DataInputStream, nodes: HashMap<Long, OsmNode>, ways: HashMap<Long, OsmWay>) {
            val tagSets = Array(d.varint().toInt()) { tagsFrom(d.readUTF()) }
            var id = 0L; var firstLat = 0; var firstLng = 0
            repeat(d.varint().toInt()) {
                id += d.varint()
                val tags = tagSets[d.varint().toInt()]
                val n = d.varint().toInt()
                var lat = firstLat; var lng = firstLng
                val points = LongArray(n) { i ->
                    lat += d.zigzag(); lng += d.zigzag()
                    if (i == 0) { firstLat = lat; firstLng = lng }
                    Packed.of(lat, lng)
                }
                val tagged = HashMap<Int, Map<String, String>>(0)
                repeat(d.varint().toInt()) { tagged[d.varint().toInt()] = tagSets[d.varint().toInt()] }
                if (ways.containsKey(id)) return@repeat
                for ((i, p) in points.withIndex()) if (!nodes.containsKey(p))
                    nodes[p] = OsmNode(p, Packed.toLatLng(p), tagged[i] ?: emptyMap())
                ways[id] = OsmWay(id, points, tags)
            }
        }

        private fun readRules(d: DataInputStream, rules: ArrayList<OsmRestriction>) = repeat(d.varint().toInt()) {
            rules.add(OsmRestriction(d.varint(), d.readLong(), d.varint(), d.readUTF()))
        }

        internal fun tagsFrom(s: String): Map<String, String> =
            if (s.isEmpty()) emptyMap() else s.split('\u0001').associate { it.substringBefore('=') to it.substringAfter('=') }
        internal fun tagsTo(t: Map<String, String>) = t.toSortedMap().entries.joinToString("\u0001") { "${it.key}=${it.value}" }

        private fun DataInputStream.varint(): Long {
            var result = 0L; var shift = 0
            while (true) {
                val b = readUnsignedByte()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        private fun DataInputStream.zigzag(): Int { val v = varint().toInt(); return (v ushr 1) xor -(v and 1) }
    }
}

/** Collects roads and writes them as an [OfflineMap]. Ways refer to nodes by [Packed] position. */
class OfflineMapWriter {
    private class Tile { val roads = List(RoadLayer.entries.size) { ArrayList<OsmWay>() }; val rules = ArrayList<OsmRestriction>() }
    private val tiles = java.util.TreeMap<Int, Tile>()

    fun add(way: OsmWay) {
        val layer = RoadLayer.of(way.tags["highway"]) ?: return
        if (way.nodes.size < 2) return
        for (k in way.nodes.map { OfflineMap.tileOf(it) }.distinct()) tiles.getOrPut(k) { Tile() }.roads[layer.ordinal].add(way)
    }

    fun add(rule: OsmRestriction) { tiles.getOrPut(OfflineMap.tileOf(rule.viaNode)) { Tile() }.rules.add(rule) }

    fun write(out: OutputStream, date: String, nodeTags: Map<Long, Map<String, String>>) {
        val blocks = tiles.mapValues { (_, t) -> t.roads.map { roads(it, nodeTags) } + rules(t.rules) }
        val d = DataOutputStream(BufferedOutputStream(out, 1 shl 16))
        OfflineMap.writeHeader(d, date, blocks)
        for (t in blocks.values) for (b in t) d.write(b)
        d.flush()
    }

    private fun roads(ways: List<OsmWay>, nodeTags: Map<Long, Map<String, String>>): ByteArray {
        if (ways.isEmpty()) return ByteArray(0)
        val sets = LinkedHashMap<String, Int>()
        fun set(t: Map<String, String>) = sets.getOrPut(OfflineMap.tagsTo(t)) { sets.size }.toLong()
        val body = ByteArrayOutputStream(); val d = DataOutputStream(body)
        var lastId = 0L; var firstLat = 0; var firstLng = 0
        for (w in ways.sortedBy { it.id }) {
            d.varint(w.id - lastId); lastId = w.id
            d.varint(set(w.tags)); d.varint(w.nodes.size.toLong())
            var lat = firstLat; var lng = firstLng
            for ((i, p) in w.nodes.withIndex()) {
                d.zigzag(Packed.lat(p) - lat); d.zigzag(Packed.lng(p) - lng)
                lat = Packed.lat(p); lng = Packed.lng(p)
                if (i == 0) { firstLat = lat; firstLng = lng }
            }
            val tagged = w.nodes.indices.filter { w.nodes[it] in nodeTags }
            d.varint(tagged.size.toLong())
            for (i in tagged) { d.varint(i.toLong()); d.varint(set(nodeTags.getValue(w.nodes[i]))) }
        }
        return deflate { o ->
            o.varint(sets.size.toLong()); sets.keys.forEach { o.writeUTF(it) }
            o.varint(ways.size.toLong()); body.writeTo(o)
        }
    }

    private fun rules(rules: List<OsmRestriction>) = if (rules.isEmpty()) ByteArray(0) else deflate { o ->
        o.varint(rules.size.toLong())
        for (r in rules) { o.varint(r.fromWay); o.writeLong(r.viaNode); o.varint(r.toWay); o.writeUTF(r.kind) }
    }

    private fun deflate(fill: (DataOutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream(); val deflater = Deflater(9)
        DataOutputStream(DeflaterOutputStream(bytes, deflater)).use(fill)
        deflater.end()
        return bytes.toByteArray()
    }

    private fun DataOutputStream.varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { writeByte((v.toInt() and 0x7F) or 0x80); v = v ushr 7 }
        writeByte(v.toInt())
    }
    private fun DataOutputStream.zigzag(v: Int) = varint(((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL)
}
