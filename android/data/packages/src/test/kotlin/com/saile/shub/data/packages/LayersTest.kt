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

/** 2.7.0: mapa padrão mundial na raiz (mapa_manifest.json) e camada satélite opcional por UF. */
class LayersTest {

    private fun mapManifest(version: String, content: String = "mapa-v$version", mutate: (JSONObject) -> Unit = {}): ByteArray =
        JSONObject()
            .put("schema", 1).put("map", "mundi").put("name", "Mapa padrão (mundo)").put("version", version)
            .put("bounds", JSONArray("[-180,-85.05,180,85.05]")).put("center", JSONArray("[-63,-10.8,3]"))
            .put("attribution", JSONArray(listOf("© OpenStreetMap (ODbL) · Protomaps")))
            .put("files", JSONArray(listOf(JSONObject().put("kind", "world_basemap").put("name", "mapa_mundi_osm.pmtiles")
                .put("size", content.length).put("sha256", sha(content)))))
            .also(mutate).toString().toByteArray()

    private fun baseWithSatellite(version: String, sat: String = "sat-v$version") = testManifest(version, files = mapOf(
        ("network" to "rede_ro.sqlite") to "rede-v$version",
        ("satellite" to "satelite_ro.pmtiles") to sat,
    ))

    // ---------- manifesto do mapa ----------

    @Test
    fun `map manifest has no region and is rejected with region or area`() {
        val m = RegionManifest.parse(mapManifest("2026.11.15.1500"))
        assertEquals("mundi", m.map)
        assertEquals("", m.region)
        assertEquals(PackageKind.WORLD_BASEMAP, m.files.single().kind)
        assertTrue(runCatching { RegionManifest.parse(mapManifest("1") { it.put("region", "RO") }) }.isFailure)
        assertTrue(runCatching { RegionManifest.parse(mapManifest("1") { it.put("area", "cacoal") }) }.isFailure)
        assertTrue(runCatching { RegionManifest.parse(mapManifest("1") { it.put("map", "../x") }) }.isFailure)
    }

    @Test
    fun `catalog map is verified and region manifests can not pose as the map`() {
        val (store, _) = newStore()
        val sync = PackageSync(FakeTransport(), store, TestKeys.verifier, java.nio.file.Files.createTempDirectory("c").toFile())
        val raw = mapManifest("2026.11.15.1500")
        val ok = JSONObject().put("manifest", Base64.getEncoder().encodeToString(raw)).put("signature", TestKeys.sign(raw))
            .put("links", JSONObject().put("mapa_mundi_osm.pmtiles", "/download/abc"))
        val update = sync.parseMap(ok)
        assertEquals(listOf("mapa_mundi_osm.pmtiles"), update.pending.map { it.name })
        val bad = JSONObject(ok.toString()).put("signature", TestKeys.sign("outro".toByteArray()))
        assertTrue(runCatching { sync.parseMap(bad) }.exceptionOrNull() is ManifestRejectedException)
        val region = testManifest("1")
        val posing = JSONObject().put("manifest", Base64.getEncoder().encodeToString(region)).put("signature", TestKeys.sign(region))
            .put("links", JSONObject())
        assertTrue(runCatching { sync.parseMap(posing) }.isFailure)
        // catálogo com o mapa quebrado: o resto continua
        val catalog = sync.parseCatalog(JSONObject().put("regions", JSONArray()).put("map", bad))
        assertNull(catalog.map)
    }

    @Test
    fun `installed map lives apart and never counts as a region`() {
        val (store, root) = newStore()
        val raw = mapManifest("1")
        val m = RegionManifest.parse(raw)
        val part = File(store.partialDirFor(m), "x").apply { writeText("mapa-v1") }
        store.install(m, "sig", listOf(m.files.single() to part))
        assertEquals("1", store.installedMap("mundi")!!.version)
        assertEquals(File(root, "_mapas/mundi/mapa_mundi_osm.pmtiles"), store.file(store.installedMap("mundi")!!, PackageKind.WORLD_BASEMAP))
        assertEquals(emptyList<String>(), store.installedRegions())
        assertNull("mapa não vira região ativa", store.activeRegion)
        assertEquals(emptyList<PackageFile>(), store.pending(m))
    }

    // ---------- camada satélite opcional ----------

    @Test
    fun `satellite stays out of the download until the user asks for it`() {
        val (store, _) = newStore()
        val m = RegionManifest.parse(baseWithSatellite("1"))
        assertEquals(listOf("rede_ro.sqlite"), store.pending(m).map { it.name })
        store.setWantsSatellite("RO", true)
        assertTrue(store.wantsSatellite("ro"))
        assertEquals(listOf("rede_ro.sqlite", "satelite_ro.pmtiles"), store.pending(m).map { it.name })
        // municípios e mapas não são afetados pela escolha
        val area = RegionManifest.parse(testManifest("1", area = "cacoal", files = mapOf(("satellite_detail" to "s.pmtiles") to "x")))
        store.setWantsSatellite("RO", false)
        assertEquals(listOf("s.pmtiles"), store.pending(area).map { it.name })
    }

    @Test
    fun `old satellite that no longer matches the package is removed, the same one stays`() {
        val (store, root) = newStore()
        val dir = File(root, "ro")
        store.setWantsSatellite("RO", true)
        val v1 = RegionManifest.parse(baseWithSatellite("1"))
        store.install(v1, "s1", v1.files.map { f -> f to File(store.partialDirFor(v1), f.name).apply { writeText(if (f.kind == PackageKind.SATELLITE) "sat-v1" else "rede-v1") } })
        assertTrue(File(dir, "satelite_ro.pmtiles").exists())
        // o usuário desliga o satélite; a versão 2 mantém o mesmo satélite: fica no aparelho, sem rebaixar
        store.setWantsSatellite("RO", false)
        val v2 = RegionManifest.parse(baseWithSatellite("2", sat = "sat-v1"))
        store.install(v2, "s2", store.pending(v2, store.installed("ro")).map { f -> f to File(store.partialDirFor(v2), f.name).apply { writeText("rede-v2") } })
        assertTrue(File(dir, "satelite_ro.pmtiles").exists())
        // versão 3 troca o satélite e ele não foi pedido: o arquivo velho não vale mais e é apagado
        val v3 = RegionManifest.parse(baseWithSatellite("3", sat = "sat-v3-novo"))
        store.install(v3, "s3", store.pending(v3, store.installed("ro")).map { f -> f to File(store.partialDirFor(v3), f.name).apply { writeText("rede-v3") } })
        assertFalse(File(dir, "satelite_ro.pmtiles").exists())
        assertEquals("rede-v3", File(dir, "rede_ro.sqlite").readText())
    }

    @Test
    fun `removing the satellite layer keeps the rest of the package`() {
        val (store, root) = newStore()
        store.setWantsSatellite("RO", true)
        val v1 = RegionManifest.parse(baseWithSatellite("1"))
        store.install(v1, "s1", v1.files.map { f -> f to File(store.partialDirFor(v1), f.name).apply { writeText(if (f.kind == PackageKind.SATELLITE) "sat-v1" else "rede-v1") } })
        store.deleteSatellite("RO")
        assertFalse(store.wantsSatellite("RO"))
        assertFalse(File(root, "ro/satelite_ro.pmtiles").exists())
        assertTrue(File(root, "ro/rede_ro.sqlite").exists())
        assertEquals("sem pedido, satélite ausente não é pendência", emptyList<PackageFile>(), store.pending(store.installed("ro")!!))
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
    fun `satellite_uf is the optional satellite layer for this app and unknown to old apps`() {
        assertEquals(PackageKind.SATELLITE, PackageKind.of("satellite_uf"))
        assertEquals(PackageKind.SATELLITE, PackageKind.of("satellite"))
        val m = RegionManifest.parse(testManifest("1", files = mapOf(
            ("network" to "rede_ro.sqlite") to "rede", ("satellite_uf" to "satelite_ro.pmtiles") to "google")))
        assertEquals(PackageKind.SATELLITE, m.file(PackageKind.SATELLITE)!!.kind)
        val (store, _) = newStore()
        assertEquals("fica fora do que baixar sem o pedido", listOf("rede_ro.sqlite"), store.pending(m).map { it.name })
    }

    @Test
    fun `basemap_uf is the google standard map for this app and unknown to old apps`() {
        assertEquals(PackageKind.BASEMAP, PackageKind.of("basemap_uf"))
        assertEquals(PackageKind.BASEMAP, PackageKind.of("basemap"))
        val m = RegionManifest.parse(testManifest("1", files = mapOf(
            ("network" to "rede_ro.sqlite") to "rede", ("basemap_uf" to "padrao_ro.pmtiles") to "mapa")))
        assertEquals("padrao_ro.pmtiles", m.file(PackageKind.BASEMAP)!!.name)
        val (store, _) = newStore()
        assertEquals("o mapa padrão faz parte do pacote", listOf("padrao_ro.pmtiles", "rede_ro.sqlite"), store.pending(m).map { it.name }.sorted())
    }
}
