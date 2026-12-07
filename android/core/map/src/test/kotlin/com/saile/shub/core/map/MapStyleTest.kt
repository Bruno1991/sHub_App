package com.saile.shub.core.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapStyleTest {
    private val base = File("/dados/padrao_ro.pmtiles")

    private fun JSONObject.layerIds() = getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
    private fun JSONObject.layer(id: String) = getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("id") == id } }

    @Test
    fun `standard map is the vector basemap with dark labels and the network on top`() {
        val s = JSONObject(MapStyle.build(base))
        val src = s.getJSONObject("sources")
        assertEquals("vector", src.getJSONObject(MapStyle.SRC_BASE).getString("type"))
        assertEquals("pmtiles://file://" + base.absolutePath, src.getJSONObject(MapStyle.SRC_BASE).getString("url"))
        val ids = s.layerIds()
        assertTrue(ids.containsAll(listOf("terra", "via-local", "nome-via", "bairro", "cidade")))
        assertEquals("#3d3a35", s.layer("nome-via").getJSONObject("paint").getString("text-color"))
        assertEquals("#ffffff", s.layer("nome-via").getJSONObject("paint").getString("text-halo-color"))
        // rede elétrica e seleção sempre por cima do mapa
        val lastBase = ids.indexOfLast { id -> s.layer(id).optString("source") == MapStyle.SRC_BASE }
        assertTrue(lastBase < ids.indexOf(MapStyle.L_NET_LINE))
        assertTrue(ids.indexOf(MapStyle.L_NET_LINE) < ids.indexOf(MapStyle.L_NET_POINT))
        assertEquals("selection", ids.last())
    }

    @Test
    fun `no satellite or raster source is ever produced`() {
        val s = JSONObject(MapStyle.build(base))
        val src = s.getJSONObject("sources")
        val types = src.keys().asSequence().map { src.getJSONObject(it).getString("type") }.toSet()
        assertEquals(setOf("vector", "geojson"), types)
        assertFalse(s.layerIds().any { it.startsWith("satelite") || it == "padrao" })
    }

    @Test
    fun `without the basemap only the background and the network are drawn`() {
        val s = JSONObject(MapStyle.build(null))
        assertFalse(s.getJSONObject("sources").has(MapStyle.SRC_BASE))
        assertEquals(listOf("fundo", MapStyle.L_NET_LINE, MapStyle.L_NET_POINT, "selection-line", "selection"), s.layerIds())
    }
}
