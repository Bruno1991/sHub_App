package com.saile.shub.data.packages

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * 2.9.0: só o pacote da UF (mapa base vetorial + camada de endereços, como um projeto do QField). Satélite,
 * municípios e mapa da raiz saíram: o que vier deles no manifesto ou no catálogo é ignorado e o que sobrou no disco
 * é apagado.
 */
class LayersTest {

    /** Manifesto como o do 2.8.0: padrão do Google raster (`basemap_uf`) e satélite opcional (`satellite_uf`). */
    private fun manifest28(version: String) = testManifest(version, files = mapOf(
        ("network" to "rede_ro.sqlite") to "rede-v$version",
        ("addresses" to "enderecos_ro.sqlite") to "end-v$version",
        ("basemap_uf" to "padrao_ro.pmtiles") to "google-v$version",
        ("satellite_uf" to "satelite_ro.pmtiles") to "sat-v$version",
    ))

    private fun signed(raw: ByteArray) =
        JSONObject().put("manifest", Base64.getEncoder().encodeToString(raw)).put("signature", TestKeys.sign(raw))

    @Test
    fun `old package keeps only what this app knows and the new vector basemap is pending`() {
        val (store, root) = newStore()
        // aparelho que veio do 2.8.0: os quatro arquivos no disco, manifesto antigo instalado
        val dir = File(root, "ro").apply { mkdirs() }
        listOf("rede_ro.sqlite" to "rede-v1", "enderecos_ro.sqlite" to "end-v1", "padrao_ro.pmtiles" to "google-v1", "satelite_ro.pmtiles" to "sat-v1")
            .forEach { (n, c) -> File(dir, n).writeText(c) }
        store.commitManifest("ro", manifest28("1"), "sig")
        val old = store.installed("ro")!!
        assertEquals(listOf(PackageKind.NETWORK, PackageKind.ADDRESSES), old.files.map { it.kind })

        // pacote novo: mesmo nome, agora o mapa base vetorial (tipo "basemap"): vira pendência, o resto já está
        val v2 = RegionManifest.parse(testManifest("2", files = mapOf(
            ("network" to "rede_ro.sqlite") to "rede-v1",
            ("addresses" to "enderecos_ro.sqlite") to "end-v1",
            ("basemap" to "padrao_ro.pmtiles") to "osm-v2",
        )))
        assertEquals(listOf("padrao_ro.pmtiles"), store.pending(v2).map { it.name })
    }

    @Test
    fun `legacy cleanup removes satellite, municipalities and root map and keeps the uf package`() {
        val (store, root) = newStore()
        val dir = File(root, "ro").apply { mkdirs() }
        listOf("rede_ro.sqlite" to "rede-v1", "enderecos_ro.sqlite" to "end-v1", "padrao_ro.pmtiles" to "google-v1", "satelite_ro.pmtiles" to "sat-v1")
            .forEach { (n, c) -> File(dir, n).writeText(c) }
        store.commitManifest("ro", manifest28("1"), "sig")
        File(root, "_mapas/mundi").apply { mkdirs() }.resolve("mapa_mundi.pmtiles").writeText("mundo")
        File(root, "_satelite").apply { mkdirs() }.resolve("ro").writeText("")
        File(dir, "areas/cacoal").apply { mkdirs() }.resolve("satelite-cbers4a_ro_cacoal.pmtiles").writeText("cbers")
        File(dir, ".partial").apply { mkdirs() }.resolve("rede_ro.sqlite.aaaaaaaaaaaa").writeText("p")

        val freed = store.cleanupLegacy()
        assertFalse(File(root, "_mapas").exists())
        assertFalse(File(root, "_satelite").exists())
        assertFalse(File(dir, "areas").exists())
        assertFalse("satélite (tipo retirado) sai do disco", File(dir, "satelite_ro.pmtiles").exists())
        assertFalse("mapa do Google raster (basemap_uf) também", File(dir, "padrao_ro.pmtiles").exists())
        assertTrue(File(dir, "rede_ro.sqlite").exists())
        assertTrue(File(dir, "enderecos_ro.sqlite").exists())
        assertTrue("parciais ficam para a limpeza da verificação", File(dir, ".partial/rede_ro.sqlite.aaaaaaaaaaaa").exists())
        assertEquals("1", store.installed("ro")!!.version)
        assertEquals(listOf("ro"), store.installedRegions())
        assertEquals(("mundo" + "sat-v1" + "google-v1" + "cbers").length.toLong(), freed)
        assertEquals("idempotente", 0L, store.cleanupLegacy())
    }

    @Test
    fun `catalog ignores municipalities and root map of old workers`() {
        val (store, _) = newStore()
        val sync = PackageSync(FakeTransport(), store, TestKeys.verifier, java.nio.file.Files.createTempDirectory("c").toFile())
        val raw = testManifest("2026.11.16.1200", files = mapOf(("network" to "rede_ro.sqlite") to "rede", ("basemap" to "padrao_ro.pmtiles") to "osm"))
        val region = signed(raw).put("uf", "RO").put("name", "Rondônia").put("version", "2026.11.16.1200").put("size", 7)
            .put("links", JSONObject().put("rede_ro.sqlite", "/download/a").put("padrao_ro.pmtiles", "/download/b"))
            .put("areas", JSONArray().put(JSONObject().put("id", "cacoal")))
        val catalog = sync.parseCatalog(JSONObject().put("regions", JSONArray().put(region)).put("map", JSONObject().put("x", 1)))
        val r = catalog.regions.single()
        assertEquals(listOf("padrao_ro.pmtiles", "rede_ro.sqlite"), r.update.pending.map { it.name }.sorted())
        assertNull(catalog.app)
    }

    @Test
    fun `municipality or root map manifest can not pose as a region`() {
        val (store, _) = newStore()
        val sync = PackageSync(FakeTransport(), store, TestKeys.verifier, java.nio.file.Files.createTempDirectory("c").toFile())
        val area = testManifest("1") { it.put("area", "cacoal") }
        val posing = signed(area).put("links", JSONObject())
        assertTrue(runCatching { sync.parseRegion("RO", posing) }.isFailure)
    }

    // ---------- cabeçalho do PMTiles ----------

    @Test
    fun `pmtiles header tells raster from vector`() {
        fun header(type: Int, version: Int = 3) = ByteArray(127).also {
            "PMTiles".toByteArray().copyInto(it)
            it[7] = version.toByte()
            it[99] = type.toByte()
        }
        assertFalse(PmtilesHeader.parse(header(1))!!.isRaster)
        assertTrue(PmtilesHeader.parse(header(3))!!.isRaster)
        assertNull(PmtilesHeader.parse(header(1, version = 2)))
        val f = java.nio.file.Files.createTempFile("m", ".pmtiles").toFile().apply { writeBytes(header(2)); deleteOnExit() }
        assertTrue(PmtilesHeader.read(f)!!.isRaster)
    }

    @Test
    fun `raster file declared as basemap is not used as the vector map`() {
        val (store, root) = newStore()
        fun header(type: Int) = ByteArray(127).also { "PMTiles".toByteArray().copyInto(it); it[7] = 3; it[99] = type.toByte() }
        for ((type, expectVector) in listOf(1 to true, 4 to false)) {
            val bytes = header(type)
            val raw = JSONObject(String(testManifest("1"), Charsets.UTF_8)).apply {
                put("files", JSONArray().put(JSONObject().put("kind", "basemap").put("name", "padrao_ro.pmtiles").put("size", bytes.size)
                    .put("sha256", PackageSync.sha256(File.createTempFile("hdr", ".bin").apply { writeBytes(bytes); deleteOnExit() }))))
            }.toString().toByteArray()
            File(root, "ro").mkdirs()
            File(root, "ro/padrao_ro.pmtiles").writeBytes(bytes)
            store.commitManifest("ro", raw, TestKeys.sign(raw))
            store.activeRegion = "ro"
            val data = OfflineData(store, TestKeys.verifier)
            data.reload()
            assertEquals("tipo de tile $type", expectVector, data.active.value!!.basemap != null)
        }
    }
}
