package calmroute.app

import android.content.Context
import calmroute.router.LatLng
import org.json.JSONArray
import org.json.JSONObject

/** The last few places planned to or from, kept on the phone. */
class Recents(context: Context) {
    private val store = context.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun all(): List<Place> = runCatching {
        val a = JSONArray(store.getString("places", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Place(it.getString("name"), LatLng(it.getDouble("lat"), it.getDouble("lng"))) }
    }.getOrDefault(emptyList())

    fun add(places: List<Place>) {
        val a = JSONArray()
        for (p in (places.filter { it.pos != null } + all()).distinctBy { it.name }.take(12))
            a.put(JSONObject().put("name", p.name).put("lat", p.pos!!.lat).put("lng", p.pos.lng))
        store.edit().putString("places", a.toString()).apply()
    }
}
