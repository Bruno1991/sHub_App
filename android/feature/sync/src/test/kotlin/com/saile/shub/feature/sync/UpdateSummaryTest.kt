package com.saile.shub.feature.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSummaryTest {
    private fun row(installed: String?, pending: Long) =
        RegionRow("RO", "Rondônia", "2026.12.01.0800", installed, pending, active = installed != null)

    @Test
    fun `everything up to date`() {
        assertEquals("Tudo em dia: você já tem os arquivos mais recentes.", UpdateSummary.message(listOf(row("2026.12.01.0800", 0)), null))
    }

    @Test
    fun `newer data than installed is announced with sizes`() {
        val m = UpdateSummary.message(listOf(row("2026.11.10.2100", 5L * 1024 * 1024)), null)
        assertTrue(m, m.startsWith("Dados de Rondônia mais recentes: versão 2026.12.01.0800 (você tem 2026.11.10.2100, 5,0 MB a baixar)."))
    }

    @Test
    fun `first use lists what can be downloaded and new app version`() {
        val m = UpdateSummary.message(listOf(row(null, 900L * 1024 * 1024)), "2.2.0")
        assertEquals("Nenhuma região instalada: Rondônia 2026.12.01.0800 disponível para baixar. Nova versão do app: 2.2.0.", m)
    }
}
