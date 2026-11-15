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

    private fun area(installed: String?, remote: String?, pending: Long, name: String = "Cacoal") =
        AreaRow("RO", name.lowercase(), "1100049", name, remote, installed, 100L * 1024 * 1024, pending)

    @Test
    fun `downloaded municipality with a newer version is an update`() {
        val r = row("2026.12.01.0800", 0).copy(areas = listOf(area("2026.11.12.1500", "2026.12.02.0900", 3L * 1024 * 1024)))
        assertTrue(UpdateSummary.hasUpdates(listOf(r)))
        assertEquals("Cacoal 2026.12.02.0900", UpdateSummary.newDataLabel(r))
        assertEquals("Cacoal mais recente: versão 2026.12.02.0900 (você tem 2026.11.12.1500, 3,0 MB a baixar).", UpdateSummary.message(listOf(r), null))
    }

    @Test
    fun `municipality not downloaded or gone from the server is never an update`() {
        val r = row("2026.12.01.0800", 0).copy(areas = listOf(
            area(null, "2026.12.02.0900", 100L * 1024 * 1024, "Vilhena"),
            area("2026.11.12.1500", null, 0, "Ariquemes"),
        ))
        assertFalse(UpdateSummary.hasUpdates(listOf(r)))
        assertEquals(null, UpdateSummary.newDataLabel(r))
        assertEquals("Tudo em dia: você já tem os arquivos mais recentes.", UpdateSummary.message(listOf(r), null))
    }

    @Test
    fun `region and municipality updates are listed together`() {
        val r = row("2026.11.10.2100", 5L * 1024 * 1024).copy(areas = listOf(area("2026.11.12.1500", "2026.11.12.1500", 1024 * 1024)))
        assertTrue(UpdateSummary.hasUpdates(listOf(r)))
        assertEquals("2026.12.01.0800", UpdateSummary.newDataLabel(r))   // município incompleto não é versão nova
        assertEquals(
            "Dados de Rondônia mais recentes: versão 2026.12.01.0800 (você tem 2026.11.10.2100, 5,0 MB a baixar). " +
                "Cacoal incompleto: faltam 1,0 MB da versão 2026.11.12.1500.",
            UpdateSummary.message(listOf(r), null),
        )
    }

    @Test
    fun `municipality rows in the store screen`() {
        // a tela 2.5.0 mostra: não baixado → "Baixar municípios"; baixado com versão nova ou incompleto → atualização
        val r = RegionRow("RO", "Rondônia", "1", "1", 0, active = true, areas = listOf(
            area(null, "2026.12.02.0900", 100L * 1024 * 1024, "Ji-Paraná"),
            area("1", "1", 0, "Vilhena"),
            area("1", "2", 2L * 1024 * 1024, "Cacoal"),
            area("1", "1", 2L * 1024 * 1024, "Ariquemes"),
            area("1", null, 0, "Porto Velho"),
        ))
        val m = UpdatesModel.from(SyncState(regions = listOf(r), lastCheck = 1L), "RO", "2.5.0")
        assertEquals(listOf("Ji-Paraná"), m.availableAreas.map { it.name })
        assertEquals(listOf("Cacoal", "Ariquemes"), m.updates.map { it.title })
        assertEquals("1 → 2 · 2,0 MB", m.updates[0].subtitle)
        // municípios de todas as regiões instaladas juntos, em ordem de nome (2.6.0)
        assertEquals(listOf("Ariquemes", "Cacoal", "Porto Velho", "Vilhena"), m.installedAreas.map { it.name })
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
        fun data(rows: List<RegionRow>, uf: String?) = UpdateSummary.downloadableData(UpdateSummary.activeRow(rows, uf))
        assertNull("atualização de outra UF não acende o aviso", data(listOf(ro, mt), "RO"))
        assertEquals("MT", data(listOf(ro, mt), "mt")?.uf)
        assertNull("sem região ativa, nada de dados (só o app, que a Home trata à parte)", data(listOf(mt), null))
        val roArea = ro.copy(areas = listOf(area("2026.11.12.1500", "2026.12.02.0900", 1)))
        assertEquals("município baixado da região ativa", "RO", data(listOf(roArea, mt), "RO")?.uf)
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
