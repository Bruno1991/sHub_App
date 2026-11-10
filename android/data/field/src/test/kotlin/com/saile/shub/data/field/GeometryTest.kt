package com.saile.shub.data.field

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {

    @Test
    fun `straight line collapses to its ends, corners are kept`() {
        // 100 pontos em linha reta (~1 m de passo) e depois uma curva de 90°
        val straight = (0..99).map { -11.4 + it * 0.000009 to -61.4 }
        val turn = (1..50).map { -11.4 + 99 * 0.000009 to -61.4 + it * 0.000009 }
        val kept = Geometry.simplify(straight + turn, 2.0)
        assertEquals(listOf(0, 99, 149), kept)
    }

    @Test
    fun `zigzag above tolerance is preserved`() {
        val zig = (0..10).map { i -> -11.4 + i * 0.0001 to -61.4 + (if (i % 2 == 0) 0.0 else 0.0001) }
        assertEquals(zig.size, Geometry.simplify(zig, 2.0).size)
    }

    @Test
    fun `polygon ring is closed and coordinates are lon-lat`() {
        val g = JSONObject(Geometry.toGeoJson(SurveyGeometry.POLYGON, listOf(-11.0 to -61.0, -11.0 to -60.0, -12.0 to -60.0)))
        val ring = g.getJSONArray("coordinates").getJSONArray(0)
        assertEquals("Polygon", g.getString("type"))
        assertEquals(4, ring.length())
        assertEquals(-61.0, ring.getJSONArray(0).getDouble(0), 0.0)
        assertEquals(ring.getJSONArray(0).toString(), ring.getJSONArray(3).toString())
    }

    @Test
    fun `distance between Cacoal points`() {
        val d = Geometry.distance(-11.423588, -61.447459, -11.433588, -61.447459)
        assertTrue(d in 1100.0..1120.0)
    }
}
