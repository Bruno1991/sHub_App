package com.saile.shub.feature.gis

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import com.saile.shub.data.field.FieldRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class ExportFormat(val label: String, val ext: String, val mime: String) {
    GEOJSON("GeoJSON", "geojson", "application/geo+json"),
    KML("KML (Google Earth)", "kml", "application/vnd.google-earth.kml+xml"),
    CSV("CSV (planilha)", "csv", "text/csv"),
}

/** Exporta os registros de campo para arquivos abertos em qualquer GIS/planilha e compartilha sem internet. */
object Exporter {
    /** BOM UTF-8: faz o Excel abrir o CSV com acentos corretos. */
    private val BOM = Char(0xFEFF).toString()

    private fun iso(t: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).apply { timeZone = TimeZone.getDefault() }.format(Date(t))

    private fun geometry(r: FieldRecord): JSONObject? = r.geometryJson?.let { JSONObject(it) }
        ?: if (r.lat != null && r.lon != null) JSONObject().put("type", "Point").put("coordinates", JSONArray().put(r.lon).put(r.lat)) else null

    private fun props(r: FieldRecord): JSONObject {
        val p = JSONObject()
            .put("uuid", r.uuid).put("tipo", r.type).put("titulo", r.title).put("criado", iso(r.createdAt))
            .put("enviado", r.sentAt != null).put("ativo", r.targetCode).put("camada", r.targetLayer)
            .put("precisao_m", r.accuracyM)
        val data = runCatching { JSONObject(r.payloadJson) }.getOrNull()
        data?.keys()?.forEach { k -> if (k != "stamp") p.put(k, data.get(k)) }
        val photos = runCatching { JSONArray(r.photoUris) }.getOrNull()
        if (photos != null && photos.length() > 0) p.put("fotos", photos)
        if (r.lat != null && r.lon != null) p.put("utm", UtmConverter.toUtm(LatLon(r.lat!!, r.lon!!)).format())
        return p
    }

    fun geoJson(records: List<FieldRecord>): String {
        val features = JSONArray()
        for (r in records) {
            val g = geometry(r) ?: continue
            features.put(JSONObject().put("type", "Feature").put("geometry", g).put("properties", props(r)))
        }
        return JSONObject().put("type", "FeatureCollection").put("name", "sHub registros").put("features", features).toString(1)
    }

    fun kml(records: List<FieldRecord>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>sHub registros</name>\n")
        for (r in records) {
            val g = geometry(r) ?: continue
            val p = props(r)
            append("<Placemark><name>").append(xml(r.title)).append("</name><ExtendedData>")
            p.keys().forEach { k -> append("<Data name=\"").append(xml(k)).append("\"><value>").append(xml(p.opt(k)?.toString() ?: "")).append("</value></Data>") }
            append("</ExtendedData>")
            val c = g.getJSONArray("coordinates")
            when (g.getString("type")) {
                "Point" -> append("<Point><coordinates>").append(coord(c)).append("</coordinates></Point>")
                "LineString" -> append("<LineString><coordinates>").append(coords(c)).append("</coordinates></LineString>")
                "Polygon" -> append("<Polygon><outerBoundaryIs><LinearRing><coordinates>").append(coords(c.getJSONArray(0)))
                    .append("</coordinates></LinearRing></outerBoundaryIs></Polygon>")
            }
            append("</Placemark>\n")
        }
        append("</Document></kml>\n")
    }

    fun csv(records: List<FieldRecord>): String = buildString {
        val cols = listOf("uuid", "tipo", "titulo", "criado", "enviado", "latitude", "longitude", "utm", "precisao_m", "ativo", "camada", "detalhes", "geometria_wkt")
        append(cols.joinToString(";")).append("\r\n")
        for (r in records) {
            val p = props(r)
            val details = listOf("anomaly", "severity", "category", "notes", "note", "lengthM", "durationS")
                .mapNotNull { k -> p.opt(k)?.takeIf { it.toString().isNotBlank() && it != JSONObject.NULL }?.let { "$k=$it" } }.joinToString(" | ")
            val row = listOf(
                r.uuid, r.type, r.title, iso(r.createdAt), if (r.sentAt != null) "sim" else "não",
                r.lat?.toString() ?: "", r.lon?.toString() ?: "", p.optString("utm"), r.accuracyM?.toString() ?: "",
                r.targetCode ?: "", r.targetLayer ?: "", details, geometry(r)?.let(::wkt) ?: "",
            )
            append(row.joinToString(";") { csvCell(it) }).append("\r\n")
        }
    }

    /** Grava os arquivos em cache/exports e abre "compartilhar" (Bluetooth, cabo, e-mail, apps). */
    fun share(context: Context, records: List<FieldRecord>, formats: Set<ExportFormat>) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(Date())
        val files = formats.map { f ->
            File(dir, "sHub_registros_$stamp.${f.ext}").apply {
                writeText(when (f) { ExportFormat.GEOJSON -> geoJson(records); ExportFormat.KML -> kml(records); ExportFormat.CSV -> BOM + csv(records) })
            }
        }
        val authority = context.packageName + ".files"
        val uris = ArrayList(files.map { FileProvider.getUriForFile(context, authority, it) })
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = if (uris.size == 1) formats.first().mime else "*/*"
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "sHub — registros de campo")
            clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Exportar registros").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun coord(c: JSONArray) = "${c.getDouble(0)},${c.getDouble(1)}" + if (c.length() > 2) ",${c.getDouble(2)}" else ""
    private fun coords(a: JSONArray) = (0 until a.length()).joinToString(" ") { coord(a.getJSONArray(it)) }

    internal fun wkt(g: JSONObject): String {
        val c = g.getJSONArray("coordinates")
        fun xy(p: JSONArray) = "${p.getDouble(0)} ${p.getDouble(1)}"
        fun list(a: JSONArray) = (0 until a.length()).joinToString(", ") { xy(a.getJSONArray(it)) }
        return when (g.getString("type")) {
            "Point" -> "POINT (${xy(c)})"
            "LineString" -> "LINESTRING (${list(c)})"
            "Polygon" -> "POLYGON ((${list(c.getJSONArray(0))}))"
            else -> ""
        }
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun csvCell(s: String) = if (s.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
