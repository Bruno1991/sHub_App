package com.saile.shub.data.packages

import android.database.sqlite.SQLiteDatabase
import com.saile.shub.core.geo.Geodesy
import java.io.Closeable
import java.io.File

/** Município de uma coordenada, offline (municipios_<uf>.sqlite, malha IBGE). */
class MunicipalityDb(file: File, private val uf: String) : Closeable {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    /** Ex.: "Cacoal - RO"; null fora do estado. */
    fun locate(lat: Double, lon: Double): String? = db.rawQuery(
        "SELECT m.name, m.geom FROM municipality_rtree r JOIN municipality m ON m.id = r.id " +
            "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
        arrayOf(lon.toString(), lon.toString(), lat.toString(), lat.toString())
    ).use { c ->
        while (c.moveToNext()) {
            if (Codec.decodeParts(c.getBlob(1)).any { ring -> Geodesy.contains(ring, lon, lat) }) return "${c.getString(0)} - ${uf.uppercase()}"
        }
        null
    }

    override fun close() = db.close()
}
