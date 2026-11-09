package com.saile.shub.core.geo

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Medidas no terreno (raio médio da Terra; erro < 0,5% — adequado para campo). */
object Geodesy {
    const val EARTH_RADIUS_M = 6_371_008.8

    fun distance(a: LatLon, b: LatLon): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Rumo inicial de [a] para [b], 0–360° a partir do norte verdadeiro. */
    fun bearing(a: LatLon, b: LatLon): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    fun cardinal(bearing: Double): String {
        val names = arrayOf("N", "NE", "L", "SE", "S", "SO", "O", "NO")
        return names[(((bearing % 360) + 360) % 360 / 45 + 0.5).toInt() % 8]
    }

    fun pathLength(points: List<LatLon>): Double = points.zipWithNext { a, b -> distance(a, b) }.sum()

    /** Área de polígono (m²) por excesso esférico; independe do sentido dos vértices. */
    fun area(ring: List<LatLon>): Double {
        if (ring.size < 3) return 0.0
        var total = 0.0
        val pts = if (ring.first() == ring.last()) ring.dropLast(1) else ring
        for (i in pts.indices) {
            val p1 = pts[i]
            val p2 = pts[(i + 1) % pts.size]
            total += Math.toRadians(p2.lon - p1.lon) * (2 + sin(Math.toRadians(p1.lat)) + sin(Math.toRadians(p2.lat)))
        }
        return abs(total * EARTH_RADIUS_M * EARTH_RADIUS_M / 2)
    }

    /** Ponto dentro de anel (ray casting) — coordenadas como (lon, lat). */
    fun contains(ring: DoubleArray, lon: Double, lat: Double): Boolean {
        var inside = false
        var j = ring.size - 2
        var i = 0
        while (i < ring.size) {
            val xi = ring[i]; val yi = ring[i + 1]
            val xj = ring[j]; val yj = ring[j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
            i += 2
        }
        return inside
    }
}
