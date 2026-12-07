package com.saile.shub.core.map

import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.packages.NetworkFeature
import com.saile.shub.data.packages.NetworkLayer

/** Montagem direta de GeoJSON em texto (rápido, sem objetos intermediários). */
object GeoJson {
    const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    /**
     * Rede elétrica com as propriedades usadas pelo estilo do sGis original:
     * pontos → "icon", "prio", "label"; linhas e contornos → "color", "width".
     * Áreas (subestação) viram contorno + ícone no ponto de referência.
     */
    fun network(features: List<NetworkFeature>, layers: Map<Int, NetworkLayer>): String = collection { sb ->
        var first = true
        fun sep() { if (!first) sb.append(','); first = false }
        for (f in features) {
            val layer = layers[f.layerId] ?: continue
            val symbol = NetworkSymbols.kindOf(f.kind)
            val parts = f.parts
            val isPoint = parts == null || layer.geomType.contains("POINT")
            if (!isPoint) {
                sep()
                sb.append("{\"type\":\"Feature\",\"id\":").append(f.id).append(",\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":")
                parts(sb, if (layer.geomType.contains("POLYGON")) parts!!.map(::closeRing) else parts!!)
                sb.append("},\"properties\":{\"id\":").append(f.id).append(",\"k\":").str(f.kind)
                    .append(",\"color\":").str(NetworkSymbols.lineColor(f.kind))
                    .append(",\"width\":").append(NetworkSymbols.lineWidth(f.kind)).append("}}")
            }
            if (isPoint || symbol == NetworkSymbols.Kind.SUBSTATION) {
                sep()
                sb.append("{\"type\":\"Feature\",\"id\":").append(f.id).append(",\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
                    .num(f.lon).append(',').num(f.lat).append("]},\"properties\":{\"id\":").append(f.id)
                    .append(",\"k\":").str(f.kind)
                    .append(",\"icon\":").str(symbol.iconId)
                    .append(",\"prio\":").append(symbol.priority)
                    .append(",\"label\":").str(if (symbol == NetworkSymbols.Kind.POLE) "" else f.label)
                    .append("}}")
            }
        }
    }

    fun selection(f: NetworkFeature?, layer: NetworkLayer?, point: LatLon?): String = collection { sb ->
        val parts = f?.parts
        when {
            f != null && layer != null && parts != null && !layer.geomType.contains("POINT") -> {
                sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":")
                parts(sb, if (layer.geomType.contains("POLYGON")) parts.map(::closeRing) else parts)
                sb.append("},\"properties\":{}}")
            }
            point != null -> sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[").num(point.lon).append(',').num(point.lat).append("]},\"properties\":{}}")
        }
    }

    private fun closeRing(ring: DoubleArray): DoubleArray =
        if (ring.size >= 4 && (ring[0] != ring[ring.size - 2] || ring[1] != ring[ring.size - 1])) ring + doubleArrayOf(ring[0], ring[1]) else ring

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
        if (!v.isFinite()) return append("0.000000")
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
            ch < ' ' -> append(String.format(java.util.Locale.ROOT, "\\u%04x", ch.code))
            else -> append(ch)
        }
        return append('"')
    }
}
