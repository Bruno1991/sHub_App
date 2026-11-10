package com.saile.shub.data.packages

import com.saile.shub.core.geo.Geodesy
import java.io.Closeable
import java.io.File

/** Município de uma coordenada, offline (municipios_<uf>.sqlite, malha IBGE). */
class MunicipalityDb(file: File, private val uf: String) : Closeable {
    private val db = ReadOnlyDb(file)

    /** Ex.: "Cacoal - RO"; null fora do estado. */
    fun locate(lat: Double, lon: Double): String? = name(lat, lon)?.let { "$it - ${uf.uppercase()}" }

    /** Só o nome do município (ex.: "Cacoal"); null fora do estado. */
    fun name(lat: Double, lon: Double): String? = db.firstOf(
        "SELECT m.name, m.geom FROM municipality_rtree r JOIN municipality m ON m.id = r.id " +
            "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
        lon, lon, lat, lat,
    ) { r ->
        val geom = r.blobOrNull(1) ?: return@firstOf null
        if (Codec.decodeParts(geom).any { ring -> Geodesy.contains(ring, lon, lat) }) r.text(0) else null
    }

    override fun close() = db.close()
}
