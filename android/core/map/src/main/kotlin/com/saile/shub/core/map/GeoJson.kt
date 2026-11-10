package com.saile.shub.core.map

import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.field.FieldRecord
import com.saile.shub.data.packages.NetworkFeature
import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.Uc
import java.util.Locale

/** Montagem direta de GeoJSON em texto (rápido, sem objetos intermediários). */
object GeoJson {
    const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    fun network(features: List<NetworkFeature>, layers: Map<Int, NetworkLayer>): String = collection { sb ->
        var first = true
        for (f in features) {
            val layer = layers[f.layerId] ?: continue
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"id\":").append(f.id).append(",\"geometry\":")
            geometry(sb, f, layer.geomType)
            sb.append(",\"properties\":{\"id\":").append(f.id)
                .append(",\"k\":").str(f.kind)
                .append(",\"c\":").str(layer.color)
                .append(",\"l\":").str(f.label)
                .append("}}")
        }
    }

    fun ucs(ucs: List<Uc>): String = collection { sb ->
        var first = true
        for (u in ucs) {
            val lat = u.lat ?: continue
            val lon = u.lon ?: continue
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[").num(lon).append(',').num(lat)
                .append("]},\"properties\":{\"u\":").append(u.id).append(",\"l\":").str(u.cdc)
            sb.append("}}")
        }
    }

    /** Registros de campo: ponto, ou a geometria completa (linha/área/rastro) quando houver. */
    fun records(records: List<FieldRecord>): String = collection { sb ->
        var first = true
        for (r in records) {
            val g = r.geometryJson
            if (g == null && (r.lat == null || r.lon == null)) continue
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"geometry\":")
            if (g != null) sb.append(g)
            else sb.append("{\"type\":\"Point\",\"coordinates\":[").num(r.lon!!).append(',').num(r.lat!!).append("]}")
            sb.append(",\"properties\":{\"r\":").str(r.uuid).append(",\"t\":").str(r.type).append("}}")
        }
    }

    /** Linha simples (rastro ao vivo). */
    fun line(points: List<LatLon>): String = collection { sb ->
        if (points.size < 2) return@collection
        sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
        points.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append('[').num(p.lon).append(',').num(p.lat).append(']') }
        sb.append("]},\"properties\":{}}")
    }

    fun selection(f: NetworkFeature?, layer: NetworkLayer?, point: LatLon?): String = collection { sb ->
        when {
            f != null && layer != null && f.parts != null && !layer.geomType.contains("POINT") -> {
                sb.append("{\"type\":\"Feature\",\"geometry\":")
                // seleção desenhada como contorno (linhas), também para polígonos
                sb.append("{\"type\":\"MultiLineString\",\"coordinates\":")
                parts(sb, f.parts!!)
                sb.append("},\"properties\":{}}")
            }
            point != null -> sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[").num(point.lon).append(',').num(point.lat).append("]},\"properties\":{}}")
        }
    }

    fun measure(points: List<LatLon>, closed: Boolean): String = collection { sb ->
        points.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[").num(p.lon).append(',').num(p.lat).append("]},\"properties\":{}}")
        }
        if (points.size >= 2) {
            val ring = if (closed && points.size >= 3) points + points.first() else points
            sb.append(",{\"type\":\"Feature\",\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
            ring.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append('[').num(p.lon).append(',').num(p.lat).append(']') }
            sb.append("]},\"properties\":{}}")
            if (closed && points.size >= 3) {
                sb.append(",{\"type\":\"Feature\",\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[")
                ring.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append('[').num(p.lon).append(',').num(p.lat).append(']') }
                sb.append("]]},\"properties\":{}}")
            }
        }
    }

    private fun geometry(sb: StringBuilder, f: NetworkFeature, geomType: String) {
        val p = f.parts
        when {
            p == null || geomType.contains("POINT") ->
                sb.append("{\"type\":\"Point\",\"coordinates\":[").num(f.lon).append(',').num(f.lat).append("]}")
            geomType.contains("POLYGON") -> {
                // cada parte = um anel externo (as subestações não têm furos relevantes)
                sb.append("{\"type\":\"MultiPolygon\",\"coordinates\":[")
                p.forEachIndexed { i, ring ->
                    if (i > 0) sb.append(',')
                    sb.append("[["); coords(sb, ring); sb.append("]]")
                }
                sb.append("]}")
            }
            else -> {
                sb.append("{\"type\":\"MultiLineString\",\"coordinates\":")
                parts(sb, p)
                sb.append('}')
            }
        }
    }

    private fun parts(sb: StringBuilder, parts: List<DoubleArray>) {
        sb.append('[')
        parts.forEachIndexed { i, part -> if (i > 0) sb.append(','); sb.append('['); coords(sb, part); sb.append(']') }
        sb.append(']')
    }

    private fun coords(sb: StringBuilder, a: DoubleArray) {
        var i = 0
        while (i + 1 < a.size) {
            if (i > 0) sb.append(',')
            sb.append('[').num(a[i]).append(',').num(a[i + 1]).append(']')
            i += 2
        }
    }

    private inline fun collection(body: (StringBuilder) -> Unit): String {
        val sb = StringBuilder(64 * 1024)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
        body(sb)
        sb.append("]}")
        return sb.toString()
    }

    /** 6 casas decimais (~10 cm) sem String.format: milhares de vértices por quadro. */
    fun StringBuilder.num(v: Double): StringBuilder {
        var n = Math.round(v * 1_000_000.0)
        if (n < 0) { append('-'); n = -n }
        append(n / 1_000_000).append('.')
        val frac = (n % 1_000_000).toString()
        for (i in frac.length until 6) append('0')
        return append(frac)
    }

    private fun StringBuilder.str(s: String?): StringBuilder {
        if (s == null) return append("null")
        append('"')
        for (ch in s) when {
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch < ' ' -> append(String.format(Locale.ROOT, "\\u%04x", ch.code))
            else -> append(ch)
        }
        return append('"')
    }
}
