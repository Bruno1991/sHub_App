package com.saile.shub.feature.gis

import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.OfflineAddress
import com.saile.shub.data.packages.Street
import com.saile.shub.data.packages.Viewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GisRulesTest {
    @Test fun `point panel shows street, district and zone only when the address layer knows them`() {
        assertEquals(
            listOf("Logradouro" to "Avenida Sete de Setembro", "Bairro" to "Centro", "Zona" to "Urbana"),
            AddressText.pointAttributes(OfflineAddress("Avenida Sete de Setembro", "Centro", true)),
        )
        assertEquals(listOf("Logradouro" to "Linha 184", "Zona" to "Rural"), AddressText.pointAttributes(OfflineAddress("Linha 184", null, false)))
        assertEquals(emptyList<Pair<String, String>>(), AddressText.pointAttributes(null))
        assertEquals(emptyList<Pair<String, String>>(), AddressText.pointAttributes(OfflineAddress(null, null, null)))
    }

    @Test fun `street hit lists district and municipality when present`() {
        val st = Street("Rua João Pessoa", "Princesa Isabel", "Cacoal", -11.43, -61.44)
        assertEquals(listOf("Bairro" to "Princesa Isabel", "Município" to "Cacoal"), AddressText.streetAttributes(st))
        assertEquals(listOf("Município" to "Cacoal"), AddressText.streetAttributes(st.copy(district = " ")))
        assertEquals("Princesa Isabel · Cacoal", st.place)
    }

    @Test fun `small pans inside the loaded area are covered`() {
        val loaded = Viewport(-61.50, -11.50, -61.40, -11.40)
        assertTrue(ViewportCache.covers(loaded, Viewport(-61.48, -11.48, -61.42, -11.42)))
        assertFalse(ViewportCache.covers(loaded, Viewport(-61.52, -11.48, -61.44, -11.42)))
    }

    @Test fun `uc coordinate needs both values in range`() {
        assertEquals(-11.4, UcCoordinate.of(-11.4, -61.4)!!.lat, 0.0)
        assertNull(UcCoordinate.of(-11.4, null))
        assertNull(UcCoordinate.of(null, -61.4))
        assertNull(UcCoordinate.of(8736729.0, 669378.0))   // UTM gravado no lugar de grau não derruba o app
        assertNull(UcCoordinate.of(0.0, 0.0))
        assertNull(UcCoordinate.of(Double.NaN, -61.4))
    }

    @Test fun `scale is robust near powers of ten and only changes by more than 1 percent`() {
        assertEquals(500.0, Scale.nice(999.9999999999999), 0.0)
        assertEquals(1000.0, Scale.nice(1000.0), 0.0)
        assertEquals(200.0, Scale.nice(450.0), 0.0)
        assertEquals(5.0, Scale.nice(7.5), 0.0)
        for (m in generateSequence(0.0001) { it * 1.37 }.takeWhile { it < 1e7 }) assertTrue(Scale.nice(m) <= m)
        assertTrue(Scale.changed(0.0, 3.0))
        assertFalse(Scale.changed(3.0, 3.02))
        assertTrue(Scale.changed(3.0, 3.1))
    }

    private fun layer(id: Int, key: String) = NetworkLayer(id, key, key, "POINT", 1, 0.0, "#000", emptyList(), key)

    @Test fun `legacy enabled ids become disabled keys of the installed database`() {
        val installed = listOf(layer(1, "capacitor"), layer(2, "switch"), layer(4, "pole"))
        assertEquals(setOf("pole"), LayerChoice.migrate("1,2", installed))
        assertEquals(setOf("capacitor", "switch", "pole"), LayerChoice.migrate("", installed))   // tudo desligado
        assertEquals("layers", LayerChoice.legacyKey("RO"))
        assertEquals("layers_MT", LayerChoice.legacyKey("MT"))
    }

    @Test fun `choice survives a package whose ids shifted and new layers start enabled`() {
        val off = setOf("pole")
        // pacote novo: tabela "chave fusível" entrou antes e deslocou os ids; camada nova "regulator"
        val next = listOf(layer(1, "capacitor"), layer(2, "fuse"), layer(3, "switch"), layer(5, "pole"), layer(6, "regulator"))
        assertEquals(setOf(1, 2, 3, 6), LayerChoice.enabledIds(next, off))
    }

    @Test fun `toggling keeps choices of layers absent from this package`() {
        val db = listOf(layer(1, "capacitor"), layer(2, "switch"))
        val off = LayerChoice.offAfter(db, enabledIds = setOf(2), previousOff = setOf("tower"))
        assertEquals(setOf("capacitor", "tower"), off)
        assertEquals(off, LayerChoice.parse(LayerChoice.format(off)))
        assertEquals(emptySet<String>(), LayerChoice.parse(""))
        assertNull(LayerChoice.parse(null))
    }
}
