package com.saile.shub.data.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressRulesTest {
    private val urbano = AddressRules.Area("Centro", urban = true)
    private val rural = AddressRules.Area(null, urban = false)

    @Test
    fun `urban street from the nearest address point and district from the census sector`() {
        // meio da quadra: o lote (CNEFE) decide, mesmo com outra rua um pouco mais perto
        val a = AddressRules.pick(urbano, AddressRules.Hit("Rua Padre Adolfo", 20.0), AddressRules.Hit("Avenida Dois de Junho", 28.0))
        assertEquals(OfflineAddress("Avenida Dois de Junho", "Centro", true), a)
    }

    @Test
    fun `named road is used when no address point is close`() {
        val a = AddressRules.pick(urbano, AddressRules.Hit("Avenida Porto Velho", 12.0), AddressRules.Hit("Rua Longe", 45.0))
        assertEquals("Avenida Porto Velho", a.street)
        assertNull(AddressRules.pick(urbano, AddressRules.Hit("Rua Longe", 31.0), null).street)
    }

    @Test
    fun `standing on a named street wins over a corner lot of another street`() {
        val a = AddressRules.pick(urbano, AddressRules.Hit("Rua A", 3.0), AddressRules.Hit("Rua B", 30.0))
        assertEquals("Rua A", a.street)
    }

    @Test
    fun `rural only when there is data nearby and never a district`() {
        assertEquals(OfflineAddress("Linha 184", null, false), AddressRules.pick(rural, AddressRules.Hit("Linha 184", 12.0), null))
        assertEquals(OfflineAddress(null, null, false), AddressRules.pick(rural, null, AddressRules.Hit("Linha 9", 400.0)))
    }

    @Test
    fun `without address database nothing is invented`() {
        val a = AddressRules.pick(null, null, null)
        assertNull(a.street); assertNull(a.district); assertNull(a.urban)
    }

    @Test
    fun `distance to a street line in meters`() {
        // rua leste-oeste em Cacoal; ponto ~22 m ao norte do meio do trecho
        val line = doubleArrayOf(-61.4400, -11.4300, -61.4390, -11.4300)
        val d = AddressRules.distanceToLineM(line, -61.4395, -11.4298)
        assertTrue("$d", d in 21.0..23.5)
        // além da ponta: distância até o vértice
        val e = AddressRules.distanceToLineM(line, -61.4380, -11.4300)
        assertTrue("$e", e in 100.0..112.0)
    }
}
