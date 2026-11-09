package com.saile.shub.core.geo

/**
 * Reconhece coordenadas digitadas na busca:
 *  - UTM: "20L 669378 8736729", "20 L 669378,12 8736729", "669378 8736729" (usa a zona padrão)
 *  - Decimal: "-11.4236, -61.4474", "-11,4236 -61,4474"
 *  - GMS: "11°25'24.9\"S 61°26'50.8\"W", "11 25 24.9 S 61 26 50.8 W"
 */
object CoordinateParser {
    private val UTM_FULL = Regex("""^\s*(\d{1,2})\s*([C-HJ-NP-Xc-hj-np-x])\s+(\d{5,7}(?:[.,]\d+)?)\s*[\s,;]\s*(\d{6,8}(?:[.,]\d+)?)\s*$""")
    private val UTM_BARE = Regex("""^\s*(\d{6}(?:[.,]\d+)?)\s*[\s,;]\s*(\d{7}(?:[.,]\d+)?)\s*$""")
    private val DECIMAL = Regex("""^\s*(-?\d{1,2}(?:[.,]\d+))\s*[\s;]\s*,?\s*(-?\d{1,3}(?:[.,]\d+))\s*$|^\s*(-?\d{1,2}(?:\.\d+))\s*,\s*(-?\d{1,3}(?:\.\d+))\s*$""")
    private val DMS = Regex(
        """^\s*(\d{1,2})\D+(\d{1,2})\D+(\d{1,2}(?:[.,]\d+)?)\D*?([NSns])\s*[,;]?\s*(\d{1,3})\D+(\d{1,2})\D+(\d{1,2}(?:[.,]\d+)?)\D*?([EeWwLlOo])\s*$"""
    )

    private fun num(s: String) = s.replace(',', '.').toDouble()

    fun parse(text: String, defaultZone: Int = 20, defaultSouth: Boolean = true): LatLon? = runCatching {
        UTM_FULL.matchEntire(text)?.let { m ->
            val zone = m.groupValues[1].toInt()
            if (zone !in 1..60) return null
            return valid(UtmConverter.toLatLon(Utm(zone, m.groupValues[2].uppercase()[0], num(m.groupValues[3]), num(m.groupValues[4]))))
        }
        UTM_BARE.matchEntire(text)?.let { m ->
            val band = if (defaultSouth) 'L' else 'N'
            return valid(UtmConverter.toLatLon(Utm(defaultZone, band, num(m.groupValues[1]), num(m.groupValues[2]))))
        }
        DMS.matchEntire(text)?.let { m ->
            val g = m.groupValues
            var lat = g[1].toDouble() + g[2].toDouble() / 60 + num(g[3]) / 3600
            var lon = g[5].toDouble() + g[6].toDouble() / 60 + num(g[7]) / 3600
            if (g[4].equals("S", true)) lat = -lat
            if (g[8].uppercase() in setOf("W", "O")) lon = -lon
            return valid(LatLon(lat, lon))
        }
        DECIMAL.matchEntire(text)?.let { m ->
            val g = m.groupValues
            val (a, b) = if (g[1].isNotEmpty()) g[1] to g[2] else g[3] to g[4]
            return valid(LatLon(num(a), num(b)))
        }
        null
    }.getOrNull()

    private fun valid(p: LatLon): LatLon? = p.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
}
