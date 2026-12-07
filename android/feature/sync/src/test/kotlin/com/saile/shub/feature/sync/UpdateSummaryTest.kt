package com.saile.shub.feature.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSummaryTest {
    private fun row(installed: String?, pending: Long, remote: String = "2026.12.01.0800") =
        RegionRow("RO", "Rondônia", remote, installed, pending, active = installed != null)

    @Test
    fun `everything up to date`() {
        assertEquals("Tudo em dia: você já tem os arquivos mais recentes.", UpdateSummary.message(listOf(row("2026.12.01.0800", 0)), null))
    }

    @Test
    fun `newer data than installed is announced with sizes`() {
        val r = row("2026.11.10.2100", 5L * 1024 * 1024)
        assertTrue(UpdateSummary.isNewer(r))
        val m = UpdateSummary.message(listOf(r), null)
        assertEquals("Dados de Rondônia mais recentes: versão 2026.12.01.0800 (você tem 2026.11.10.2100, 5,0 MB a baixar).", m)
    }

    @Test
    fun `same version with missing files is incomplete, not newer`() {
        val r = row("2026.12.01.0800", 2L * 1024 * 1024)
        assertFalse(UpdateSummary.isNewer(r))
        assertEquals("Dados de Rondônia incompletos: faltam 2,0 MB da versão 2026.12.01.0800.", UpdateSummary.message(listOf(r), null))
    }

    @Test
    fun `first use lists what can be downloaded and new app version`() {
        val m = UpdateSummary.message(listOf(row(null, 900L * 1024 * 1024)), "2.2.0")
        assertEquals("Nenhuma região instalada: Rondônia 2026.12.01.0800 disponível para baixar. Nova versão do app: 2.2.0.", m)
    }

    @Test
    fun `new data label is only the newer region version`() {
        assertEquals("2026.12.01.0800", UpdateSummary.newDataLabel(row("2026.11.12.1500", 0)))
        assertNull("incompleto não é versão nova", UpdateSummary.newDataLabel(row("2026.12.01.0800", 1024)))
        assertNull(UpdateSummary.newDataLabel(null))
    }

    @Test
    fun `failures are not reported as up to date`() {
        assertEquals("Nenhuma região publicada no servidor.", UpdateSummary.message(emptyList(), null))
        assertEquals("Não foi possível conferir a versão do app.", UpdateSummary.message(listOf(row("2026.12.01.0800", 0)), null, appCheckFailed = true))
    }

    @Test
    fun `home warning only for what the download button can fetch`() {
        val ro = row("2026.12.01.0800", 0)
        val mt = RegionRow("MT", "Mato Grosso", "2", "1", 5, active = false)
        fun pendingActive(rows: List<RegionRow>, uf: String?) =
            UpdateSummary.activeRow(rows, uf)?.takeIf { UpdateSummary.hasUpdates(listOf(it)) }
        assertNull("atualização de outra UF não acende o aviso", pendingActive(listOf(ro, mt), "RO"))
        assertEquals("MT", pendingActive(listOf(ro, mt), "mt")?.uf)
        assertNull("sem região ativa, nada de dados (só o app, que a Home trata à parte)", pendingActive(listOf(mt), null))
    }

    @Test
    fun `newer manifest that only removes files is an update with nothing to download`() {
        val r = row(installed = "2026.11.12.1105", pending = 0, remote = "2026.11.12.1940")
        assertTrue(UpdateSummary.isNewer(r))
        assertTrue(UpdateSummary.hasUpdates(listOf(r)))
        assertTrue(UpdateSummary.message(listOf(r), null).contains("nada a baixar"))
        // mais velho que o instalado (catálogo antigo): nunca é atualização
        val old = row(installed = "2026.11.12.1940", pending = 0, remote = "2026.11.12.1105")
        assertFalse(UpdateSummary.isNewer(old))
        assertFalse(UpdateSummary.hasUpdates(listOf(old)))
    }
}
