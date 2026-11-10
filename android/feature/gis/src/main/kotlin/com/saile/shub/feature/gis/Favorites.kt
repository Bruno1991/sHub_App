package com.saile.shub.feature.gis

import android.content.Context
import com.saile.shub.core.geo.LatLon
import org.json.JSONArray
import org.json.JSONObject

data class Favorite(val name: String, val point: LatLon, val zoom: Double, val createdAt: Long)

/** Locais favoritos (como os "bookmarks" do QField), guardados no aparelho. */
class FavoritesStore(context: Context) {
    private val prefs = context.getSharedPreferences("gis_favorites", Context.MODE_PRIVATE)

    fun all(): List<Favorite> = runCatching {
        val a = JSONArray(prefs.getString("items", "[]"))
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            Favorite(o.getString("name"), LatLon(o.getDouble("lat"), o.getDouble("lon")), o.optDouble("zoom", 17.0), o.optLong("at"))
        }
    }.getOrDefault(emptyList())

    fun add(f: Favorite) = save(all().filterNot { it.name == f.name } + f)

    fun remove(name: String) = save(all().filterNot { it.name == name })

    private fun save(list: List<Favorite>) {
        val a = JSONArray()
        list.sortedByDescending { it.createdAt }.take(200).forEach {
            a.put(JSONObject().put("name", it.name).put("lat", it.point.lat).put("lon", it.point.lon).put("zoom", it.zoom).put("at", it.createdAt))
        }
        prefs.edit().putString("items", a.toString()).apply()
    }
}
