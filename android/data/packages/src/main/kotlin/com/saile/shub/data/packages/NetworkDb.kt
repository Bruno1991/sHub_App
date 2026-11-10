package com.saile.shub.data.packages

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.io.Closeable
import java.io.File

data class NetworkLayer(
    val id: Int, val name: String, val kind: String, val geomType: String,
    val count: Long, val minZoom: Double, val color: String, val columns: List<String>,
)

/** Elemento para desenho: ponto (lon/lat) ou linhas/polígonos ([parts] intercalados lon,lat). */
data class NetworkFeature(
    val id: Long, val layerId: Int, val kind: String, val code: String?, val label: String,
    val lon: Double, val lat: Double, val parts: List<DoubleArray>?,
)

data class FeatureDetail(val feature: NetworkFeature, val layer: NetworkLayer, val attributes: List<Pair<String, String>>)

data class Viewport(val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double)

/** Leitura somente da rede elétrica (rede_<uf>.sqlite). Thread-safe para leitura. */
class NetworkDb(file: File) : Closeable {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    val layers: List<NetworkLayer> = db.rawQuery("SELECT id, name, kind, geom_type, count, min_zoom, color, columns FROM layer ORDER BY min_zoom, id", null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val cols = JSONArray(c.getString(7) ?: "[]").let { a -> List(a.length()) { a.getString(it) } }
                add(NetworkLayer(c.getInt(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getDouble(5), c.getString(6), cols))
            }
        }
    }
    private val byId = layers.associateBy { it.id }

    /**
     * Elementos visíveis numa área, só das camadas habilitadas e cujo zoom mínimo foi atingido.
     * [limitPerLayer] protege o desenho em zooms afastados.
     */
    fun query(v: Viewport, zoom: Double, enabled: Set<Int>, limitPerLayer: Int = 6000, cancelled: () -> Boolean = { false }): List<NetworkFeature> {
        val out = ArrayList<NetworkFeature>()
        for (layer in layers) {
            if (layer.id !in enabled || zoom < layer.minZoom || cancelled()) continue
            db.rawQuery(
                "SELECT f.id, f.kind, f.code, f.label, f.lon, f.lat, f.geom FROM rtree_${layer.id} r JOIN feature f ON f.id = r.id " +
                    "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ? LIMIT $limitPerLayer",
                arrayOf(v.maxLon.toString(), v.minLon.toString(), v.maxLat.toString(), v.minLat.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    out += NetworkFeature(
                        c.getLong(0), layer.id, c.getString(1), c.getString(2), c.getString(3) ?: "",
                        c.getDouble(4), c.getDouble(5), c.getBlob(6)?.let(Codec::decodeParts)
                    )
                }
            }
        }
        return out
    }

    fun detail(id: Long): FeatureDetail? = db.rawQuery(
        "SELECT id, layer_id, kind, code, label, lon, lat, geom, props FROM feature WHERE id = ?", arrayOf(id.toString())
    ).use { c ->
        if (!c.moveToFirst()) return null
        val layer = byId[c.getInt(1)] ?: return null
        val f = NetworkFeature(c.getLong(0), layer.id, c.getString(2), c.getString(3), c.getString(4) ?: "", c.getDouble(5), c.getDouble(6), c.getBlob(7)?.let(Codec::decodeParts))
        val values = JSONArray(c.getString(8) ?: "[]")
        val attrs = layer.columns.indices.mapNotNull { i ->
            val v = values.opt(i)?.toString()?.trim()
            if (v.isNullOrEmpty() || v == "null") null else readableKey(layer.columns[i]) to v
        }
        FeatureDetail(f, layer, attrs)
    }

    /** Busca por código de ativo (prefixo, sem acento). */
    fun search(text: String, limit: Int = 30): List<NetworkFeature> {
        val q = Codec.ftsQuery(text) ?: return emptyList()
        return db.rawQuery(
            "SELECT f.id, f.layer_id, f.kind, f.code, f.label, f.lon, f.lat FROM feature_fts JOIN feature f ON f.id = feature_fts.docid " +
                "WHERE feature_fts MATCH ? LIMIT $limit", arrayOf(q)
        ).use { c ->
            buildList { while (c.moveToNext()) add(NetworkFeature(c.getLong(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4) ?: "", c.getDouble(5), c.getDouble(6), null)) }
        }
    }

    fun layer(id: Int) = byId[id]

    override fun close() = db.close()

    companion object {
        /** "TENSÃO_PRI" → "Tensão pri"; "NUMERO_OPERATIVO" → "Numero operativo". */
        fun readableKey(k: String): String = k.replace('_', ' ').trim().lowercase().replaceFirstChar { it.uppercase() }
    }
}
