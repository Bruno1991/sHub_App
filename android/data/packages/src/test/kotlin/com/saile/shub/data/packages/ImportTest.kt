package com.saile.shub.data.packages

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** Importação por pasta: mesma assinatura e mesma troca atômica do download, sem servidor. */
class ImportTest {

    private lateinit var keys: KeyPair
    private lateinit var verifier: ManifestVerifier
    private lateinit var store: RegionStore
    private lateinit var folder: File

    private class MemPref : RegionStore.Pref {
        var v: String? = null
        override fun get() = v
        override fun set(value: String?) { v = value }
    }

    @Before
    fun setUp() {
        keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        verifier = ManifestVerifier(Base64.getEncoder().encodeToString(keys.public.encoded))
        val tmp = Files.createTempDirectory("shub-import").toFile().apply { deleteOnExit() }
        store = RegionStore(File(tmp, "regions"), MemPref())
        folder = File(tmp, "pasta").apply { mkdirs() }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sign(raw: ByteArray): String = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(raw); sign() },
    )

    /** Grava na pasta os arquivos + manifesto assinado, como o pipeline faz em .data/packages/<uf>/. */
    private fun writePackage(version: String, files: Map<Pair<String, String>, ByteArray>, uf: String = "ro"): ByteArray {
        val arr = JSONArray()
        files.forEach { (k, bytes) ->
            File(folder, k.second).writeBytes(bytes)
            arr.put(JSONObject().put("kind", k.first).put("name", k.second).put("size", bytes.size).put("sha256", sha(bytes)))
        }
        val raw = JSONObject()
            .put("schema", 1).put("region", uf.uppercase()).put("name", "Rondônia").put("version", version)
            .put("createdAt", "2026-11-10T12:00:00+00:00")
            .put("bounds", JSONArray(listOf(-66.8, -13.7, -59.8, -8.0))).put("center", JSONArray(listOf(-63.4, -10.8, 6.5)))
            .put("attribution", JSONArray(listOf("Imagem CBERS-4A © INPE (CC BY 4.0)")))
            .put("files", arr)
            .toString().toByteArray()
        File(folder, "manifest_$uf.json").writeBytes(raw)
        File(folder, "manifest_$uf.json.sig").writeText(sign(raw))
        return raw
    }

    private val v1 = mapOf(
        ("network" to "rede_ro.sqlite") to "rede v1".toByteArray(),
        ("satellite" to "satelite_ro.pmtiles") to ByteArray(300_000) { (it % 251).toByte() },
        ("satellite_detail" to "detalhe_ro.pmtiles") to ByteArray(5_000_000) { (it % 13).toByte() },
    )

    private fun import() = runBlocking { PackageImport(store, verifier).import(DirectoryImportSource(folder)) }

    private fun expectError(contains: String) {
        try {
            import(); fail("deveria recusar")
        } catch (e: java.io.IOException) {
            assertTrue("mensagem: ${e.message}", e.message!!.contains(contains))
        }
    }

    @Test
    fun `imports a signed folder and commits the manifest last`() {
        writePackage("2026.11.10.1200", v1)
        val progress = mutableListOf<SyncProgress>()
        val plan = runBlocking { PackageImport(store, verifier).import(DirectoryImportSource(folder), onProgress = { progress += it }) }
        assertEquals(3, plan.pending.size)
        val m = store.installed("ro", verifier)
        assertNotNull(m)
        assertEquals("2026.11.10.1200", m!!.version)
        assertEquals("ro", store.activeRegion)
        assertNotNull(store.installedFile("ro", PackageKind.SATELLITE_DETAIL))
        assertTrue(store.file("ro", "detalhe_ro.pmtiles").readBytes().contentEquals(v1.getValue("satellite_detail" to "detalhe_ro.pmtiles")))
        assertFalse(File(store.dir("ro"), ".partial").listFiles()?.isNotEmpty() == true)
        assertTrue(progress.any { it is SyncProgress.Downloading && it.done == it.size && it.file.kind == PackageKind.SATELLITE_DETAIL })
    }

    @Test
    fun `second import copies only what changed`() {
        writePackage("1", v1)
        import()
        writePackage("2", v1 + (("network" to "rede_ro.sqlite") to "rede v2".toByteArray()))
        val plan = import()
        assertEquals(listOf("rede_ro.sqlite"), plan.pending.map { it.name })
        assertEquals("2", store.installed("ro")!!.version)
    }

    @Test
    fun `missing file is reported by name and nothing is installed`() {
        writePackage("1", v1)
        File(folder, "detalhe_ro.pmtiles").delete()
        expectError("Faltam arquivos na pasta: detalhe_ro.pmtiles")
        assertNull(store.installed("ro"))
    }

    @Test
    fun `wrong hash keeps the previous version intact`() {
        writePackage("1", v1)
        import()
        val raw = writePackage("2", v1 + (("network" to "rede_ro.sqlite") to "rede v2".toByteArray()))
        File(folder, "rede_ro.sqlite").writeText("rede v3")   // mesmo tamanho, conteúdo diferente
        expectError("não confere")
        assertEquals("1", store.installed("ro", verifier)!!.version)
        assertEquals("rede v1", store.file("ro", "rede_ro.sqlite").readText())
        assertFalse(raw.isEmpty())
        assertTrue(File(store.dir("ro"), ".partial").listFiles().isNullOrEmpty())
    }

    @Test
    fun `wrong size is reported before copying`() {
        writePackage("1", v1)
        File(folder, "rede_ro.sqlite").writeText("rede v1 com mais bytes")
        expectError("Tamanho diferente")
    }

    @Test
    fun `invalid signature is rejected`() {
        val raw = writePackage("1", v1)
        File(folder, "manifest_ro.json").writeBytes(String(raw).replace("Rondônia", "Rondonia").toByteArray())
        try { import(); fail() } catch (e: ManifestRejectedException) { /* ok */ }
        assertNull(store.installed("ro"))
    }

    @Test
    fun `folder without manifest or with two regions`() {
        expectError("manifest_<uf>.json")
        writePackage("1", v1)
        File(folder, "manifest_ac.json").writeText("{}")
        expectError("mais de uma região")
    }

    @Test
    fun `missing signature file`() {
        writePackage("1", v1)
        File(folder, "manifest_ro.json.sig").delete()
        expectError("manifest_ro.json.sig")
    }

    @Test
    fun `manifest from another region under the wrong name`() {
        val raw = writePackage("1", v1, uf = "ac")
        File(folder, "manifest_ac.json").renameTo(File(folder, "manifest_ro.json"))
        File(folder, "manifest_ac.json.sig").renameTo(File(folder, "manifest_ro.json.sig"))
        assertTrue(raw.isNotEmpty())
        expectError("região AC")
    }
}
