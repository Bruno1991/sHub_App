package com.saile.shub.feature.sync

import com.saile.shub.data.device.NetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsTest {
    private val gb = MobileData.LIMIT_BYTES

    @Test fun `mobile data asks only above 1 GB on a metered network`() {
        assertFalse("no Wi-Fi nunca pergunta", MobileData.askBeforeStart(NetKind.WIFI, 5 * gb))
        assertFalse("até 1 GB vai direto", MobileData.askBeforeStart(NetKind.MOBILE, gb))
        assertTrue(MobileData.askBeforeStart(NetKind.MOBILE, gb + 1))
        assertTrue("Wi-Fi com cobrança conta como dados", MobileData.askBeforeStart(NetKind.METERED, 2 * gb))
        assertFalse("sem rede: espera a conexão, nada a perguntar agora", MobileData.askBeforeStart(NetKind.NONE, 5 * gb))
    }

    @Test fun `remaining counts only what the user asked and what is still missing`() {
        val rows = listOf(
            DownloadRow("a", "Cacoal", 800L shl 20, running = true, progress = 0.5f),
            DownloadRow("b", "Vilhena", 600L shl 20),
            DownloadRow("c", "Dados de RO", 5 * gb, running = true, auto = true),
        )
        assertEquals((400L shl 20) + (600L shl 20), MobileData.remaining(rows))
        assertTrue("1000 MB cabem no limite: se o Wi-Fi cair, segue pelos dados", MobileData.allowedWithoutAsking(MobileData.remaining(rows)))
        assertFalse(MobileData.allowedWithoutAsking(gb + 1))
    }

    @Test fun `overall progress is weighted by size`() {
        assertNull(DownloadText.progress(listOf(DownloadRow("a", "A", 100))))
        val rows = listOf(DownloadRow("a", "A", 300, running = true, progress = 1f), DownloadRow("b", "B", 100))
        assertEquals(0.75f, DownloadText.progress(rows)!!, 0.001f)
        assertEquals("Baixando 2 itens · 75%", DownloadText.summary(rows))
        assertEquals("Baixando A", DownloadText.summary(listOf(DownloadRow("a", "A", 300))))
        assertNull(DownloadText.summary(emptyList()))
    }

    @Test fun `final message lists done, failed and interrupted`() {
        assertNull(DownloadText.finished(emptyList()))
        assertEquals("Cacoal baixado (versão 1)." to false, DownloadText.finished(listOf(DownloadOutcome("Cacoal", "Cacoal baixado (versão 1)."))))
        assertEquals(DownloadText.INTERRUPTED to false, DownloadText.finished(listOf(DownloadOutcome("Cacoal", "x", cancelled = true))))
        val (msg, err) = DownloadText.finished(listOf(
            DownloadOutcome("Cacoal", "ok"), DownloadOutcome("Vilhena", "ok"), DownloadOutcome("Jaru", "ok"),
            DownloadOutcome("Ariquemes", "Sem espaço no aparelho.", error = true), DownloadOutcome("Cujubim", "x", cancelled = true),
        ))!!
        assertEquals(
            "Concluído: Cacoal, Vilhena e Jaru. Falhou: Ariquemes (Sem espaço no aparelho). " +
                "Interrompido: Cujubim (o que já foi baixado é aproveitado na próxima vez).",
            msg,
        )
        assertTrue(err)
    }

    @Test fun `targets have one format wherever they are asked for`() {
        val cacoal = AreaRow("RO", "cacoal", "1100049", "Cacoal", "2", "1", 100, 10)
        val ro = RegionRow("RO", "Rondônia", "2", "1", 50, active = true, areas = listOf(cacoal))
        assertEquals(DownloadTarget.Area("RO", "cacoal", "Cacoal", 10), DownloadTarget.of(cacoal))
        assertEquals("area:ro:cacoal", DownloadTarget.of(cacoal).key)
        assertEquals(DownloadTarget.Region("RO", "Dados de Rondônia", 50), DownloadTarget.of(ro))
        assertEquals("regiao:ro", DownloadTarget.of(ro).key)
        assertEquals("app", DownloadTarget.app("2.6.0", 5).key)
        // a lista de atualizações pede os mesmos pacotes (mesma chave = "Na fila" certo na tela)
        val m = UpdatesModel.from(SyncState(regions = listOf(ro), lastCheck = 1L), "RO", "2.5.0")
        assertEquals(listOf(DownloadTarget.of(ro), DownloadTarget.of(cacoal)), m.updates.map { it.target })
    }

    @Test fun `downloaded data of any region gets updates, not only the active one`() {
        val vilhena = AreaRow("RO", "vilhena", "1100304", "Vilhena", "2", "1", 100, 10)
        val comodoro = AreaRow("MT", "comodoro", "5103304", "Comodoro", "2", "1", 100, 20)
        val ro = RegionRow("RO", "Rondônia", "1", "1", 0, active = true, areas = listOf(vilhena))
        val mt = RegionRow("MT", "Mato Grosso", "1", "1", 0, active = false, areas = listOf(comodoro))
        val m = UpdatesModel.from(SyncState(regions = listOf(mt, ro), lastCheck = 1L), "RO", "2.6.0")
        assertEquals(listOf("Vilhena", "Comodoro"), m.updates.map { it.title })
        assertEquals(30L, m.totalBytes)
        assertTrue(m.manyRegions)
        assertNull("APK pronto não baixa nada", UpdatesModel.from(
            SyncState(appUpdate = null, lastCheck = 1L), null, "2.6.0").updates.firstOrNull()?.target)
    }

    @Test fun `waiting text says what will resume the download`() {
        assertTrue(DownloadText.waiting(auto = true, mobileAllowed = false).contains("Wi-Fi voltar"))
        assertTrue(DownloadText.waiting(auto = false, mobileAllowed = false).contains("liberar os dados móveis"))
        assertTrue(DownloadText.waiting(auto = false, mobileAllowed = true).contains("conexão voltar"))
        assertEquals("Wi-Fi", DownloadText.network(NetKind.WIFI))
        assertTrue(DownloadText.network(NetKind.MOBILE).startsWith("Dados móveis"))
    }
}
