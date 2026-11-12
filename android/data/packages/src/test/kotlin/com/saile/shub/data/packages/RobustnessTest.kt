package com.saile.shub.data.packages

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Correções de robustez do 2.4.0: troca atômica, parciais órfãos, downloader, manifesto e reload. */
class RobustnessTest {

    private fun manifest(version: String, area: String? = null, mutate: (JSONObject) -> Unit = {}) =
        testManifest(version, area, mutate = mutate)

    // ---------- troca atômica do manifesto ----------

    @Test
    fun `commit interrupted after the confirmation point is completed when the app opens again`() {
        val (store, root) = newStore()
        store.commitManifest("ro", manifest("1"), "sig-1")
        val dir = File(root, "ro")
        // simula queda depois do ponto de confirmação: .new e .sig.new gravados, renames não feitos
        File(dir, "manifest.json.new").writeBytes(manifest("2"))
        File(dir, "manifest.json.sig.new").writeText("sig-2")
        val (reopened, _) = newStore(root)   // novo processo
        assertEquals("2", reopened.installed("ro")!!.version)
        assertEquals("sig-2", File(dir, "manifest.json.sig").readText())
        assertFalse(File(dir, "manifest.json.new").exists())
        assertFalse(File(dir, "manifest.json.sig.new").exists())
    }

    @Test
    fun `commit interrupted between the two renames keeps manifest and signature of the same version`() {
        val (store, root) = newStore()
        store.commitManifest("ro", manifest("1"), "sig-1")
        val dir = File(root, "ro")
        // manifesto já trocado, assinatura nova ainda em .sig.new
        File(dir, "manifest.json").writeBytes(manifest("2"))
        File(dir, "manifest.json.sig.new").writeText("sig-2")
        val (reopened, _) = newStore(root)
        assertEquals("2", reopened.installed("ro")!!.version)
        assertEquals("sig-2", File(dir, "manifest.json.sig").readText())
    }

    @Test
    fun `commit interrupted before the confirmation point keeps the previous version`() {
        val (store, root) = newStore()
        store.commitManifest("ro", manifest("1"), "sig-1")
        val dir = File(root, "ro")
        File(dir, "manifest.json.new").writeBytes(manifest("2"))
        File(dir, "manifest.json.sig.tmp").writeText("sig-")   // assinatura pela metade
        val (reopened, _) = newStore(root)
        assertEquals("1", reopened.installed("ro")!!.version)
        assertEquals("sig-1", File(dir, "manifest.json.sig").readText())
        assertFalse(File(dir, "manifest.json.new").exists())
        assertFalse(File(dir, "manifest.json.sig.tmp").exists())
    }

    // ---------- parciais órfãos ----------

    @Test
    fun `abandoned area download is removed, pending partials are kept until they expire`() {
        val (store, root) = newStore()
        store.commitManifest("ro", manifest("1"), "sig")
        val areas = File(root, "ro/areas")
        val abandoned = File(areas, "ji-parana/.partial").apply { mkdirs() }
        File(abandoned, "satelite.pmtiles.aaaaaaaaaaaa").writeText("x".repeat(100))
        val resumable = File(areas, "cacoal/.partial").apply { mkdirs() }
        val keep = File(resumable, "enderecos_ro_cacoal.sqlite.bbbbbbbbbbbb").apply { writeText("y".repeat(10)) }
        val pending = listOf(PackageFile(PackageKind.ADDRESSES, "enderecos_ro_cacoal.sqlite", 10, "b".repeat(64)))
        val stale = File(File(root, "ro/.partial").apply { mkdirs() }, "rede_ro.sqlite.cccccccccccc").apply { writeText("z") }

        val day = 24L * 3600 * 1000
        val now = System.currentTimeMillis()
        // catálogo velho (reserva do Worker): parcial fora do catálogo, mas recente, pode ser de uma versão mais nova
        assertEquals(0L, store.cleanupPartials("ro", pending, now = now + day))
        assertTrue("parcial não pendente com menos de 2 dias fica", stale.exists())
        assertTrue("área sem manifesto com parcial recente fica", File(areas, "ji-parana").exists())

        val freed = store.cleanupPartials("ro", pending, now = now + 3 * day)
        assertEquals(101L, freed)
        assertFalse("área sem manifesto e sem parcial pendente some", File(areas, "ji-parana").exists())
        assertTrue("parcial pendente fica para retomar", keep.exists())
        assertFalse(stale.exists())
        // pendente, mas abandonado há mais de 7 dias
        store.cleanupPartials("ro", pending, now = now + 8 * day)
        assertFalse(File(areas, "cacoal").exists())
        assertEquals("1", store.installed("ro")!!.version)
    }

    // ---------- downloader ----------

    @Test
    fun `download never writes beyond the declared size`() = runBlocking {
        val out = ByteArrayOutputStream()
        val done = DownloadRules.copyLimited(ByteArrayInputStream(ByteArray(1000) { 7 }), start = 10, size = 100,
            write = { b, n -> out.write(b, 0, n) }) {}
        assertEquals(100L, done)
        assertEquals(90, out.size())
    }

    @Test
    fun `partial response must start where it was asked`() {
        assertEquals(500L, DownloadRules.startOf(206, 500, "bytes 500-999/1000"))
        assertEquals(0L, DownloadRules.startOf(200, 500, null))   // servidor ignorou o Range: recomeça
        for (bad in listOf("bytes 0-999/1000", null, "lixo")) {
            try {
                DownloadRules.startOf(206, 500, bad)
                fail("aceitou $bad")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `only worker download links are accepted`() {
        DownloadRules.checkLink("/download/1AbC_def-123")
        for (bad in listOf("https://evil.example/x", "/regions/ro", "/download/../app", "download/x")) {
            try {
                DownloadRules.checkLink(bad)
                fail("aceitou $bad")
            } catch (_: IOException) {
            }
        }
    }

    // ---------- manifesto ----------

    @Test
    fun `malformed manifests are refused`() {
        val cases = mapOf<String, (JSONObject) -> Unit>(
            "tamanho negativo" to { it.getJSONArray("files").getJSONObject(0).put("size", -1) },
            "bounds curto" to { it.put("bounds", JSONArray("[1,2,3]")) },
            "center curto" to { it.put("center", JSONArray("[1]")) },
            "arquivo repetido" to { it.getJSONArray("files").put(it.getJSONArray("files").getJSONObject(0)) },
            "código IBGE inválido" to { it.put("area", "cacoal").put("code", "11000") },
        )
        for ((label, mutate) in cases) {
            try {
                RegionManifest.parse(manifest("1", mutate = mutate))
                fail("aceitou: $label")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals("1100049", RegionManifest.parse(manifest("1", area = "cacoal")).code)
    }

    // ---------- reload ----------

    @Test
    fun `reload reads the verified base manifest and opens what exists`() {
        val (store, _) = newStore()
        val raw = manifest("1")
        store.commitManifest("ro", raw, TestKeys.sign(raw))
        store.activeRegion = "ro"
        val data = OfflineData(store, TestKeys.verifier)
        data.reload()
        assertEquals("1", data.active.value?.manifest?.version)
        assertNull(data.active.value?.network)   // arquivo da rede não existe: banco não aberto
        data.reload()   // trocar o estado fecha os bancos anteriores sem erro
        assertEquals("1", data.active.value?.manifest?.version)
    }
}
