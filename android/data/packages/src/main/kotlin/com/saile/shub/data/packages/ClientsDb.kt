package com.saile.shub.data.packages

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File

data class Uc(
    val id: Long, val cdc: String, val cliente: String, val medidor: String,
    val livro: String, val rota: String, val conta: String, val seq: Int,
    val lat: Double?, val lon: Double?, val precisao: Double?,
)

data class RouteSummary(val livro: String, val rota: String, val total: Int, val withCoords: Int, val bounds: Viewport?)

/** Leitura da base de clientes (clientes_<uf>.sqlite): busca e rotas de leitura. */
class ClientsDb(file: File) : Closeable {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    private fun Cursor.uc() = Uc(
        getLong(0), getString(1) ?: "", getString(2) ?: "", getString(3) ?: "", getString(4) ?: "", getString(5) ?: "",
        getString(6) ?: "", getInt(7), if (isNull(8)) null else getDouble(8), if (isNull(9)) null else getDouble(9),
        if (isNull(10)) null else getDouble(10)
    )

    private val cols = "u.id, u.cdc, u.cliente, u.medidor, u.livro, u.rota, u.conta, u.seq, u.lat, u.lon, u.precisao"

    /** UC/CDC, medidor ou nome (prefixo, sem acento). Códigos exatos aparecem primeiro. */
    fun search(text: String, limit: Int = 30): List<Uc> {
        val exact = text.trim()
        val q = Codec.ftsQuery(text) ?: return emptyList()
        val hits = LinkedHashMap<Long, Uc>()
        if (exact.isNotEmpty()) db.rawQuery("SELECT $cols FROM uc u WHERE u.cdc = ? OR u.medidor = ? LIMIT 10", arrayOf(exact, exact)).use { c ->
            while (c.moveToNext()) c.uc().let { hits[it.id] = it }
        }
        db.rawQuery("SELECT $cols FROM uc_fts JOIN uc u ON u.id = uc_fts.docid WHERE uc_fts MATCH ? LIMIT $limit", arrayOf(q)).use { c ->
            while (c.moveToNext() && hits.size < limit) c.uc().let { hits.putIfAbsent(it.id, it) }
        }
        return hits.values.toList()
    }

    fun books(): List<String> = db.rawQuery("SELECT DISTINCT livro FROM route", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }.sortedWith(naturalOrder)

    fun routes(livro: String? = null): List<RouteSummary> = db.rawQuery(
        "SELECT livro, rota, total, with_coords, min_lon, min_lat, max_lon, max_lat FROM route" + if (livro != null) " WHERE livro = ?" else "",
        if (livro != null) arrayOf(livro) else null
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(RouteSummary(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3),
                if (c.isNull(4)) null else Viewport(c.getDouble(4), c.getDouble(5), c.getDouble(6), c.getDouble(7))))
        }
    }.sortedWith(Comparator<RouteSummary> { a, b -> naturalOrder.compare(a.livro, b.livro) }.thenComparing { a, b -> naturalOrder.compare(a.rota, b.rota) })

    /** UCs da rota na sequência de leitura. */
    fun route(livro: String, rota: String): List<Uc> =
        db.rawQuery("SELECT $cols FROM uc u WHERE u.livro = ? AND u.rota = ? ORDER BY u.seq", arrayOf(livro, rota)).use { c ->
            buildList { while (c.moveToNext()) add(c.uc()) }
        }

    fun byId(id: Long): Uc? = db.rawQuery("SELECT $cols FROM uc u WHERE u.id = ?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.uc() else null }

    /** UCs com coordenada dentro da área (desenho no mapa em zoom de rua). */
    fun inArea(v: Viewport, limit: Int = 3000): List<Uc> = db.rawQuery(
        "SELECT $cols FROM uc u WHERE u.lon BETWEEN ? AND ? AND u.lat BETWEEN ? AND ? LIMIT $limit",
        arrayOf(v.minLon.toString(), v.maxLon.toString(), v.minLat.toString(), v.maxLat.toString())
    ).use { c -> buildList { while (c.moveToNext()) add(c.uc()) } }

    override fun close() = db.close()

    companion object {
        /** Ordem natural: "2" < "10"; textos depois dos números. */
        val naturalOrder = Comparator<String> { a, b ->
            val x = a.toLongOrNull(); val y = b.toLongOrNull()
            when {
                x != null && y != null -> x.compareTo(y)
                x != null -> -1
                y != null -> 1
                else -> a.compareTo(b)
            }
        }
    }
}
