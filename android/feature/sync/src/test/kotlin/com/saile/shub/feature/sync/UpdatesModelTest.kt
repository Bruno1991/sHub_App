package com.saile.shub.feature.sync

import com.saile.shub.data.packages.AppManifest
import com.saile.shub.data.packages.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdatesModelTest {
    private val mb = 1024L * 1024
    private fun area(name: String, installed: String?, remote: String?, pending: Long) =
        AreaRow("RO", name.lowercase(), "1100049", name, remote, installed, 100 * mb, pending)

    private val ro = RegionRow(
        "RO", "Rondônia", "2026.11.13.0800", "2026.11.12.1940", 0, active = true,
        areas = listOf(
            area("Cacoal", "2026.11.12.1247", "2026.11.13.0900", 3 * mb),   // baixado, mais novo → atualização
            area("Vilhena", "2026.11.12.1937", "2026.11.12.1937", 0),       // baixado, em dia
            area("Ji-Paraná", null, "2026.11.12.2342", 180 * mb),          // não baixado → disponível
        ),
    )
    private val app = AppUpdate(AppManifest(20500, "2.5.0", 30 * mb, "0".repeat(64)), "/download/abcdefghij12")

    @Test fun `store sections from state`() {
        val m = UpdatesModel.from(SyncState(regions = listOf(ro), appUpdate = app, lastCheck = 1L), "ro", "2.4.1")
        assertEquals(listOf(UpdateItem.Kind.APP, UpdateItem.Kind.REGION, UpdateItem.Kind.AREA), m.updates.map { it.kind })
        assertEquals("3 atualizações disponíveis", m.headline)
        assertEquals(33 * mb, m.totalBytes)
        assertEquals("2.4.1 → 2.5.0 · 30,0 MB", m.updates[0].subtitle)
        assertEquals("2026.11.12.1940 → 2026.11.13.0800 · nada a baixar", m.updates[1].subtitle)
        assertEquals(listOf("Cacoal", "Vilhena"), m.installedAreas.map { it.name })
        assertEquals(listOf("Ji-Paraná"), m.availableAreas.map { it.name })
        assertEquals(ro, m.activeRegion)
    }

    @Test fun `apk already downloaded is ready to install and costs nothing`() {
        val m = UpdatesModel.from(SyncState(appUpdate = app, apkReady = File("x.apk"), lastCheck = 1L), null, "2.4.1")
        assertTrue(m.updates.single().readyToInstall)
        assertEquals(0L, m.totalBytes)
        assertTrue(m.updates.single().subtitle.endsWith("pronto para instalar"))
    }

    @Test fun `headlines`() {
        assertEquals("Ainda não verificado", UpdatesModel.from(SyncState(), null, "2.5.0").headline)
        val emDia = ro.copy(remoteVersion = ro.installedVersion!!, areas = listOf(area("Vilhena", "1", "1", 0)))
        val m = UpdatesModel.from(SyncState(regions = listOf(emDia), lastCheck = 1L), "ro", "2.5.0")
        assertEquals("Tudo atualizado", m.headline)
        assertFalse(m.hasUpdates)
        val semRegiao = ro.copy(installedVersion = null, active = false, areas = emptyList())
        assertEquals("Nenhuma região instalada", UpdatesModel.from(SyncState(regions = listOf(semRegiao), lastCheck = 1L), null, "2.5.0").headline)
        // RO instalada e o servidor sem regiões: o problema é o servidor, não o aparelho
        assertEquals("Nada publicado no servidor", UpdatesModel.from(SyncState(regions = emptyList(), lastCheck = 1L), "ro", "2.8.0").headline)
    }

    @Test fun `municipality search ignores accents and case`() {
        assertTrue(UpdatesModel.matches("Ji-Paraná", "jiparana".take(2)))
        assertTrue(UpdatesModel.matches("Ji-Paraná", "PARANA"))
        assertTrue(UpdatesModel.matches("Espigão d'Oeste", "espigao"))
        assertFalse(UpdatesModel.matches("Cacoal", "vilhena"))
        assertTrue(UpdatesModel.matches("Cacoal", "  "))
    }

    // ---------- 2.7.0: mapa padrão mundial e camada satélite opcional ----------

    private val world = MapRow("Mapa padrão (mundo)", "2026.11.15.1500", "2026.11.14.1000", 400 * mb, 400 * mb)

    @Test fun `new world map version is an update right after the app`() {
        val m = UpdatesModel.from(SyncState(regions = listOf(ro), map = world, appUpdate = app, lastCheck = 1L), "ro", "2.4.1")
        assertEquals(listOf(UpdateItem.Kind.APP, UpdateItem.Kind.MAP, UpdateItem.Kind.REGION, UpdateItem.Kind.AREA), m.updates.map { it.kind })
        assertEquals("mapa:mundi", m.updates[1].target!!.key)
        assertEquals("2026.11.14.1000 → 2026.11.15.1500 · 400,0 MB", m.updates[1].subtitle)
        // não instalado: não é atualização (aparece em "Disponível para baixar")
        val fresh = world.copy(installedVersion = null)
        assertFalse(UpdatesModel.from(SyncState(map = fresh, lastCheck = 1L), null, "2.7.0").updates.any { it.kind == UpdateItem.Kind.MAP })
        assertTrue(UpdateSummary.message(listOf(ro), null, map = world).contains("Mapa padrão mais recente: versão 2026.11.15.1500"))
    }

    @Test fun `satellite request is the region package with the same queue key`() {
        val sat = SatelliteRow(size = 15L * 1024 * mb, wanted = false, installed = false, pendingBytes = 15L * 1024 * mb)
        val t = DownloadTarget.satellite(ro.copy(satellite = sat), sat)
        assertEquals(DownloadTarget.of(ro).key, t.key)
        assertEquals("Satélite de Rondônia", t.title)
        assertTrue((t as DownloadTarget.Region).satellite)
        assertEquals(15L * 1024 * mb, t.bytes)
    }

    @Test fun `satellite already asked for is not counted twice and an old one is announced`() {
        val gb = 1024L * mb
        val wanted = SatelliteRow(size = 14 * gb, wanted = true, installed = false, pendingBytes = 14 * gb)
        val withSat = ro.copy(pendingBytes = 14 * gb, satellite = wanted)   // pendente da região já inclui o satélite
        assertEquals(14 * gb, DownloadTarget.satellite(withSat, wanted).bytes)
        val old = SatelliteRow(size = 14 * gb, wanted = false, installed = true, pendingBytes = 14 * gb, outdated = true)
        val msg = UpdateSummary.message(listOf(ro.copy(satellite = old)), null)
        assertTrue(msg, msg.contains("Camada satélite de Rondônia tem versão nova (14,00 GB)"))
        assertFalse(UpdateSummary.message(listOf(ro.copy(satellite = old.copy(wanted = true))), null).contains("Camada satélite"))
    }
}
