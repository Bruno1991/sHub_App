package com.saile.shub.core.map

import com.saile.shub.core.map.GeoJson.num
import com.saile.shub.data.packages.NetworkFeature
import com.saile.shub.data.packages.NetworkLayer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GeoJsonTest {

    @Test
    fun `num formats finite values and sanitizes NaN or Infinity`() {
        assertEquals("0.000000", StringBuilder().num(Double.NaN).toString())
        assertEquals("0.000000", StringBuilder().num(Double.POSITIVE_INFINITY).toString())
        assertEquals("0.000000", StringBuilder().num(Double.NEGATIVE_INFINITY).toString())
        assertEquals("0.000000", StringBuilder().num(0.0).toString())
        assertEquals("-0.000001", StringBuilder().num(-0.000001).toString())
        assertEquals("-11.423588", StringBuilder().num(-11.423588).toString())
        assertEquals("61.447459", StringBuilder().num(61.447459).toString())
    }

    @Test
    fun `network geojson with non-finite feature coordinates stays valid json`() {
        val layer = NetworkLayer(1, "Poste", "pole", "POINT", 1, 12.0, "#000000", emptyList())
        val feature = NetworkFeature(1L, 1, "pole", "P1", "P1", Double.POSITIVE_INFINITY, Double.NaN, null)
        val json = GeoJson.network(listOf(feature), mapOf(1 to layer))
        val parsed = JSONObject(json)
        val coords = parsed.getJSONArray("features").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(0.0, coords.getDouble(0), 1e-9)
        assertEquals(0.0, coords.getDouble(1), 1e-9)
    }
}
