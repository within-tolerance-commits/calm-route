package calmroute.router

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.Reader

class OsmNode(val id: Long, val pos: LatLng, val tags: Map<String, String>)

class OsmWay(val id: Long, val nodes: LongArray, val tags: Map<String, String>)

class OsmRestriction(val fromWay: Long, val viaNode: Long, val toWay: Long, val kind: String)

class OsmData(
    val nodes: Map<Long, OsmNode>,
    val ways: List<OsmWay>,
    val restrictions: List<OsmRestriction>,
) {
    companion object {
        /** Streams Overpass JSON, keeping only what routing needs. */
        fun parse(input: Reader): OsmData {
            val nodes = HashMap<Long, OsmNode>()
            val ways = ArrayList<OsmWay>()
            val restrictions = ArrayList<OsmRestriction>()
            val r = JsonReader(input)
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "elements" -> {
                        r.beginArray()
                        while (r.hasNext()) readElement(r, nodes, ways, restrictions)
                        r.endArray()
                    }
                    // Overpass reports timeouts and memory limits here with HTTP 200.
                    "remark" -> {
                        val remark = r.nextString()
                        if ("error" in remark) throw MapDataException("Map server: $remark")
                    }
                    else -> r.skipValue()
                }
            }
            return OsmData(nodes, ways, restrictions)
        }

        private class Member(val type: String, val ref: Long, val role: String)

        private fun readElement(
            r: JsonReader,
            nodes: HashMap<Long, OsmNode>,
            ways: ArrayList<OsmWay>,
            restrictions: ArrayList<OsmRestriction>,
        ) {
            var type = ""; var id = 0L; var lat = 0.0; var lon = 0.0
            var refs = LongArray(0)
            var tags: Map<String, String> = emptyMap()
            val members = ArrayList<Member>(0)
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "type" -> type = r.nextString()
                    "id" -> id = r.nextLong()
                    "lat" -> lat = r.nextDouble()
                    "lon" -> lon = r.nextDouble()
                    "nodes" -> {
                        val list = ArrayList<Long>()
                        r.beginArray(); while (r.hasNext()) list.add(r.nextLong()); r.endArray()
                        refs = list.toLongArray()
                    }
                    "tags" -> tags = readTags(r)
                    "members" -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            var t = ""; var ref = 0L; var role = ""
                            r.beginObject()
                            while (r.hasNext()) when (r.nextName()) {
                                "type" -> t = r.nextString()
                                "ref" -> ref = r.nextLong()
                                "role" -> role = r.nextString()
                                else -> r.skipValue()
                            }
                            r.endObject()
                            members.add(Member(t, ref, role))
                        }
                        r.endArray()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            when (type) {
                "node" -> nodes[id] = OsmNode(id, LatLng(lat, lon), tags)
                "way" -> ways.add(OsmWay(id, refs, tags))
                "relation" -> {
                    val kind = tags["restriction:motorcar"] ?: tags["restriction"] ?: return
                    if ("motorcar" in tags["except"].orEmpty()) return
                    val via = members.singleOrNull { it.role == "via" && it.type == "node" } ?: return
                    for (f in members) if (f.role == "from")
                        for (t in members) if (t.role == "to")
                            restrictions.add(OsmRestriction(f.ref, via.ref, t.ref, kind))
                }
            }
        }

        /** Tags routing uses; everything else is dropped. */
        val kept = setOf(
            "highway", "name", "ref", "oneway", "junction", "maxspeed", "toll", "access", "vehicle",
            "motor_vehicle", "motorcar", "crossing", "crossing:signals", "traffic_signals:direction",
            "direction", "restriction", "restriction:motorcar", "except",
        )

        private fun readTags(r: JsonReader): Map<String, String> {
            var out: HashMap<String, String>? = null
            r.beginObject()
            while (r.hasNext()) {
                val k = r.nextName()
                if (k in kept && r.peek() == JsonToken.STRING) {
                    if (out == null) out = HashMap(8)
                    out[k] = r.nextString()
                } else r.skipValue()
            }
            r.endObject()
            return out ?: emptyMap()
        }
    }
}

class MapDataException(message: String) : Exception(message)
