package com.saile.shub.data.packages

import java.io.Closeable
import java.io.File

data class Uc(
    val id: Long, val cdc: String, val cliente: String, val medidor: String,
    val livro: String, val rota: String, val conta: String, val seq: Int,
    val lat: Double?, val lon: Double?, val precisao: Double?,
)

data class RouteSummary(val livro: String, val rota: String, val total: Int, val withCoords: Int, val bounds: Viewport?)

/** Leitura da base de clientes (clientes_<uf>.sqlite): busca e rotas de leitura. Thread-safe. */
class ClientsDb(file: File) : Closeable {
    private val db = ReadOnlyDb(file)

    private fun uc(r: ReadOnlyDb.Row) = Uc(
        r.long(0), r.text(1), r.text(2), r.text(3), r.text(4), r.text(5), r.text(6), r.int(7),
        r.doubleOrNull(8), r.doubleOrNull(9), r.doubleOrNull(10),
    )

    private val cols = "u.id, u.cdc, u.cliente, u.medidor, u.livro, u.rota, u.conta, u.seq, u.lat, u.lon, u.precisao"

    /** UC/CDC, medidor ou nome (prefixo, sem acento). Códigos exatos aparecem primeiro. */
    fun search(text: String, limit: Int = 30): List<Uc> {
        val exact = text.trim()
        val q = Codec.ftsQuery(text) ?: return emptyList()
        val hits = LinkedHashMap<Long, Uc>()
        if (exact.isNotEmpty()) db.query("SELECT $cols FROM uc u WHERE u.cdc = ? OR u.medidor = ? LIMIT 10", exact, exact, row = ::uc).forEach { hits[it.id] = it }
        db.query("SELECT $cols FROM uc_fts JOIN uc u ON u.id = uc_fts.docid WHERE uc_fts MATCH ? LIMIT $limit", q, row = ::uc)
            .forEach { if (hits.size < limit) hits.putIfAbsent(it.id, it) }
        return hits.values.toList()
    }

    fun books(): List<String> = db.query("SELECT DISTINCT livro FROM route") { it.text(0) }.sortedWith(naturalOrder)

    fun routes(livro: String? = null): List<RouteSummary> = db.query(
        "SELECT livro, rota, total, with_coords, min_lon, min_lat, max_lon, max_lat FROM route" + if (livro != null) " WHERE livro = ?" else "",
        *(if (livro != null) arrayOf<Any?>(livro) else emptyArray()),
    ) { r ->
        RouteSummary(r.text(0), r.text(1), r.int(2), r.int(3),
            r.doubleOrNull(4)?.let { Viewport(it, r.double(5), r.double(6), r.double(7)) })
    }.sortedWith(Comparator<RouteSummary> { a, b -> naturalOrder.compare(a.livro, b.livro) }.thenComparing { a, b -> naturalOrder.compare(a.rota, b.rota) })

    /** UCs da rota na sequência de leitura. */
    fun route(livro: String, rota: String): List<Uc> =
        db.query("SELECT $cols FROM uc u WHERE u.livro = ? AND u.rota = ? ORDER BY u.seq", livro, rota, row = ::uc)

    fun byId(id: Long): Uc? = db.firstOf("SELECT $cols FROM uc u WHERE u.id = ?", id, row = ::uc)

    /** UCs com coordenada dentro da área (desenho no mapa em zoom de rua). */
    fun inArea(v: Viewport, limit: Int = 3000): List<Uc> = db.query(
        "SELECT $cols FROM uc u WHERE u.lon BETWEEN ? AND ? AND u.lat BETWEEN ? AND ? LIMIT $limit",
        v.minLon, v.maxLon, v.minLat, v.maxLat, row = ::uc,
    )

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
