package com.saile.shub.data.packages

import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.SyncTransport
import kotlinx.coroutines.flow.flowOf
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
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.Base64

/** Correções de robustez do 2.4.0: troca atômica, parciais órfãos, downloader, manifesto e reload. */
class RobustnessTest {

    private fun manifest(version: String, mutate: (JSONObject) -> Unit = {}) = testManifest(version, mutate = mutate)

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
    fun `pending partials are kept until they expire, orphans after two days`() {
        val (store, root) = newStore()
        store.commitManifest("ro", manifest("1"), "sig")
        val partial = File(root, "ro/.partial").apply { mkdirs() }
        val keep = File(partial, "enderecos_ro.sqlite.bbbbbbbbbbbb").apply { writeText("y".repeat(10)) }
        val pending = listOf(PackageFile(PackageKind.ADDRESSES, "enderecos_ro.sqlite", 10, "b".repeat(64)))
        val stale = File(partial, "rede_ro.sqlite.cccccccccccc").apply { writeText("z") }

        val day = 24L * 3600 * 1000
        val now = System.currentTimeMillis()
        // catálogo velho (reserva do Worker): parcial fora do catálogo, mas recente, pode ser de uma versão mais nova
        assertEquals(0L, store.cleanupPartials("ro", pending, now = now + day))
        assertTrue("parcial não pendente com menos de 2 dias fica", stale.exists())

        assertEquals(1L, store.cleanupPartials("ro", pending, now = now + 3 * day))
        assertTrue("parcial pendente fica para retomar", keep.exists())
        assertFalse(stale.exists())
        // pendente, mas abandonado há mais de 7 dias
        assertEquals(10L, store.cleanupPartials("ro", pending, now = now + 8 * day))
        assertFalse(keep.exists())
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
            "manifesto de município (legado)" to { it.put("area", "cacoal").put("code", "1100049") },
            "manifesto do mapa da raiz (legado)" to { it.put("map", "mundi") },
        )
        for ((label, mutate) in cases) {
            try {
                RegionManifest.parse(manifest("1", mutate = mutate))
                fail("aceitou: $label")
            } catch (_: IllegalArgumentException) {
            }
        }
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

    // ---------- cache do catálogo ----------

    @Test
    fun `corrupted catalog cache on 304 is cleared, refetched and saves new etag`() = runBlocking {
        val (store, _) = newStore()
        val cacheDir = Files.createTempDirectory("catalog-cache").toFile().apply { deleteOnExit() }
        val raw = manifest("2026.11.16.1200")
        val validBody = JSONObject().put("regions", JSONArray().put(
            JSONObject()
                .put("uf", "RO").put("name", "Rondônia").put("version", "2026.11.16.1200").put("size", 7)
                .put("manifest", Base64.getEncoder().encodeToString(raw))
                .put("signature", TestKeys.sign(raw))
                .put("links", JSONObject().put("rede_ro.sqlite", "/download/a"))
        )).toString()
        // Simula cache corrompido em disco com ETag preso
        File(cacheDir, "prod.json").writeText("{corrompido")
        File(cacheDir, "prod.etag").writeText("\"etag-1\"")

        val seenIfNoneMatch = mutableListOf<String?>()
        val transport = object : SyncTransport {
            override fun open(method: String, pathAndQuery: String, body: ByteArray, access: NetAccess): HttpURLConnection =
                object : HttpURLConnection(URL("http://127.0.0.1$pathAndQuery")) {
                    private var ifNoneMatch: String? = null
                    private var resolved: Triple<Int, String, String?>? = null
                    private fun reply(): Triple<Int, String, String?> = resolved ?: (
                        if (ifNoneMatch != null) Triple(304, "", ifNoneMatch)
                        else Triple(200, validBody, "\"etag-2\"")
                    ).also { seenIfNoneMatch += ifNoneMatch; resolved = it }
                    override fun setRequestProperty(key: String, value: String) {
                        if (key.equals("If-None-Match", ignoreCase = true)) ifNoneMatch = value
                    }
                    override fun getResponseCode() = reply().first
                    override fun getInputStream() = ByteArrayInputStream(reply().second.toByteArray(Charsets.UTF_8))
                    override fun getErrorStream() = null
                    override fun getHeaderField(name: String) = if (name.equals("ETag", ignoreCase = true)) reply().third else null
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                }
            override fun usable(access: NetAccess) = true
            override fun observeUsable(access: NetAccess) = flowOf(true)
        }

        val sync = PackageSync(transport, store, TestKeys.verifier, cacheDir)
        val first = sync.catalog()
        assertEquals("RO", first.regions.single().remote.uf)
        assertEquals(listOf("\"etag-1\"", null), seenIfNoneMatch)
        assertEquals("\"etag-2\"", File(cacheDir, "prod.etag").readText())
        assertEquals(validBody, File(cacheDir, "prod.json").readText())

        // Próxima chamada usa o novo ETag salvo e aceita 304 usando o corpo reparado
        val second = sync.catalog()
        assertEquals("RO", second.regions.single().remote.uf)
        assertEquals(listOf("\"etag-1\"", null, "\"etag-2\""), seenIfNoneMatch)
    }
}
