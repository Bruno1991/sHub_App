package com.saile.shub.core.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapStyleTest {
    private val base = File("/dados/padrao_ro.pmtiles")
    private val sat = File("/dados/satelite_ro.pmtiles")
    private val det = File("/dados/detalhe_ro.pmtiles")

    private fun style(mode: BaseMode, basemap: File? = base, satellite: File? = sat, detail: File? = det, names: Boolean = true) =
        JSONObject(MapStyle.build(mode, basemap, satellite, detail, names))

    private fun JSONObject.layerIds() = getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
    private fun JSONObject.layer(id: String) = getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("id") == id } }

    @Test
    fun `satellite detail goes above sentinel, street names above both, network on top`() {
        val s = style(BaseMode.SATELLITE)
        val src = s.getJSONObject("sources")
        assertEquals("pmtiles://file://" + sat.absolutePath, src.getJSONObject("sat").getString("url"))
        assertEquals("pmtiles://file://" + det.absolutePath, src.getJSONObject("satdet").getString("url"))
        assertEquals(256, src.getJSONObject("satdet").getInt("tileSize"))
        assertEquals("raster", src.getJSONObject("satdet").getString("type"))
        assertEquals("vector", src.getJSONObject("base").getString("type"))
        val ids = s.layerIds()
        assertTrue(ids.indexOf("satelite") < ids.indexOf("satelite-detalhe"))
        assertTrue(ids.indexOf("satelite-detalhe") < ids.indexOf("nome-via"))
        assertTrue(ids.indexOf("nome-via") < ids.indexOf(MapStyle.L_NET_LINE))
        assertTrue(ids.indexOf("bairro") < ids.indexOf(MapStyle.L_NET_POINT))
        // só rótulos do mapa padrão: nada de preenchimento nem vias desenhadas sobre a imagem
        val baseLayers = (0 until s.getJSONArray("layers").length()).map { s.getJSONArray("layers").getJSONObject(it) }.filter { it.optString("source") == "base" }
        assertTrue(baseLayers.isNotEmpty())
        assertTrue(baseLayers.all { it.getString("type") == "symbol" })
        // legível sobre imagem: texto branco, halo escuro
        val via = s.layer("nome-via").getJSONObject("paint")
        assertEquals("#ffffff", via.getString("text-color"))
        assertEquals("#000000", via.getString("text-halo-color"))
    }

    @Test
    fun `street names can be turned off and need the basemap`() {
        assertFalse(style(BaseMode.SATELLITE, names = false).getJSONObject("sources").has("base"))
        assertFalse(style(BaseMode.SATELLITE, basemap = null).getJSONObject("sources").has("base"))
        assertFalse(style(BaseMode.SATELLITE, names = false).layerIds().contains("nome-via"))
    }

    @Test
    fun `without detail only sentinel is used`() {
        val s = style(BaseMode.SATELLITE, detail = null)
        assertFalse(s.getJSONObject("sources").has("satdet"))
        assertTrue(s.layerIds().contains("satelite"))
    }

    @Test
    fun `standard mode keeps dark labels and ignores satellite sources`() {
        val s = style(BaseMode.STANDARD)
        val src = s.getJSONObject("sources")
        assertFalse(src.has("sat"))
        assertFalse(src.has("satdet"))
        assertTrue(s.layerIds().containsAll(listOf("terra", "via-local", "nome-via")))
        assertEquals("#3d3a35", s.layer("nome-via").getJSONObject("paint").getString("text-color"))
    }
}
