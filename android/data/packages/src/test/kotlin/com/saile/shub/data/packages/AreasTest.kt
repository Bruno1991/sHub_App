package com.saile.shub.data.packages

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Pacotes por município (áreas, 2.4.0): manifesto, armazenamento e escolha da área de um ponto. */
class AreasTest {

    private fun sha(text: String): String = PackageSync.sha256(Files.createTempFile("s", ".bin").toFile().apply { writeText(text); deleteOnExit() })

    private fun manifest(area: String?, version: String, files: Map<Pair<String, String>, String>, code: String? = "1100049") = JSONObject()
        .put("schema", 1).put("region", "RO").put("name", if (area == null) "Rondônia" else "Cacoal").put("version", version)
        .apply { if (area != null) put("area", area); if (area != null && code != null) put("code", code) }
        .put("bounds", JSONArray("[-61.80,-11.62,-61.00,-10.99]")).put("center", JSONArray("[-61.44,-11.43,12]"))
        .put("attribution", JSONArray(listOf("Imagem CBERS-4A © INPE (CC BY 4.0)")))
        .put("files", JSONArray(files.map { (kn, content) ->
            JSONObject().put("kind", kn.first).put("name", kn.second).put("size", content.length).put("sha256", sha(content))
        }))
        .toString().toByteArray()

    @Test
    fun `area manifest is parsed with slug, code and longer file names`() {
        val m = RegionManifest.parse(manifest("cacoal", "2026.11.12.1500", mapOf(
            ("satellite_detail" to "satelite-cbers4a_ro_cacoal_z12-16.pmtiles") to "img",
            ("addresses" to "enderecos_ro_cacoal.sqlite") to "db",
        )))
        assertEquals("cacoal", m.area)
        assertEquals("1100049", m.code)
        assertEquals("satelite-cbers4a_ro_cacoal_z12-16.pmtiles", m.file(PackageKind.SATELLITE_DETAIL)!!.name)
        assertEquals("enderecos_ro_cacoal.sqlite", m.file(PackageKind.ADDRESSES)!!.name)
        // pacote base continua sem área
        assertNull(RegionManifest.parse(manifest(null, "1", mapOf(("network" to "rede_ro.sqlite") to "x"))).area)
    }

    @Test
    fun `unsafe area slug or file name is refused`() {
        for (bad in listOf("../ro", "Cacoal", "porto velho", "a/b")) {
            try {
                RegionManifest.parse(manifest(bad, "1", emptyMap()))
                fail("aceitou área $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        for (bad in listOf("../x.sqlite", "a/b.pmtiles", "x.json", "-x.sqlite")) {
            try {
                RegionManifest.parse(manifest("cacoal", "1", mapOf(("addresses" to bad) to "x")))
                fail("aceitou arquivo $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun newStore(): Pair<RegionStore, File> {
        val root = Files.createTempDirectory("regions").toFile()
        var active: String? = null
        return RegionStore(root, object : RegionStore.Pref {
            override fun get() = active
            override fun set(value: String?) { active = value }
        }) to root
    }

    /** Simula o PackageSync: grava os arquivos no .partial e instala. */
    private fun install(store: RegionStore, raw: ByteArray, contents: Map<String, String>) {
        val m = RegionManifest.parse(raw)
        val staged = store.pending(m).map { f -> f to File(store.partialDirFor(m), f.name + ".part").apply { writeText(contents.getValue(f.name)) } }
        store.install(m, "sig", staged)
    }

    @Test
    fun `area installs in its own folder, survives base updates and is removed alone`() {
        val (store, root) = newStore()
        install(store, manifest(null, "2026.11.12.1000", mapOf(("network" to "rede_ro.sqlite") to "rede v1")), mapOf("rede_ro.sqlite" to "rede v1"))
        val area = manifest("cacoal", "2026.11.12.1500", mapOf(
            ("satellite_detail" to "satelite-cbers4a_ro_cacoal_z12-16.pmtiles") to "img",
            ("addresses" to "enderecos_ro_cacoal.sqlite") to "db",
        ))
        assertEquals(2, store.pending(RegionManifest.parse(area)).size)
        install(store, area, mapOf("satelite-cbers4a_ro_cacoal_z12-16.pmtiles" to "img", "enderecos_ro_cacoal.sqlite" to "db"))

        assertEquals(listOf("cacoal"), store.installedAreas("RO"))
        assertEquals("2026.11.12.1500", store.installedArea("ro", "cacoal")!!.version)
        assertEquals(File(root, "ro/areas/cacoal/enderecos_ro_cacoal.sqlite"), store.installedAreaFile("RO", "cacoal", PackageKind.ADDRESSES))
        assertTrue(store.pending(RegionManifest.parse(area)).isEmpty())
        assertFalse(File(root, "ro/areas/cacoal/.partial").exists())
        // a área não vira região nem muda a região ativa
        assertEquals(listOf("ro"), store.installedRegions())
        assertEquals("ro", store.activeRegion)

        // atualizar o base (com limpeza de arquivos antigos) não apaga a pasta das áreas
        install(store, manifest(null, "2026.11.13.1000", mapOf(("network" to "rede2_ro.sqlite") to "rede v2")), mapOf("rede2_ro.sqlite" to "rede v2"))
        assertFalse(File(root, "ro/rede_ro.sqlite").exists())
        assertEquals(listOf("cacoal"), store.installedAreas("RO"))
        assertTrue(store.installedAreaFile("RO", "cacoal", PackageKind.SATELLITE_DETAIL)!!.exists())

        // versão nova da área: só o arquivo que mudou fica pendente; o antigo some depois de instalar
        val v2 = manifest("cacoal", "2026.11.20.1500", mapOf(
            ("satellite_detail" to "satelite-cbers4a_ro_cacoal_z12-16.pmtiles") to "img",
            ("addresses" to "enderecos2_ro_cacoal.sqlite") to "db2",
        ))
        assertEquals(listOf("enderecos2_ro_cacoal.sqlite"), store.pending(RegionManifest.parse(v2)).map { it.name })
        install(store, v2, mapOf("enderecos2_ro_cacoal.sqlite" to "db2"))
        assertFalse(File(root, "ro/areas/cacoal/enderecos_ro_cacoal.sqlite").exists())

        store.deleteArea("RO", "cacoal")
        assertTrue(store.installedAreas("RO").isEmpty())
        assertNull(store.installedArea("RO", "cacoal"))
        assertEquals("2026.11.13.1000", store.installed("RO")!!.version)   // o base continua
        root.deleteRecursively()
    }

    @Test
    fun `deleting the region removes its areas`() {
        val (store, root) = newStore()
        install(store, manifest(null, "1", mapOf(("network" to "rede_ro.sqlite") to "r")), mapOf("rede_ro.sqlite" to "r"))
        install(store, manifest("cacoal", "1", mapOf(("addresses" to "enderecos_ro_cacoal.sqlite") to "d")), mapOf("enderecos_ro_cacoal.sqlite" to "d"))
        store.delete("RO")
        assertTrue(store.installedAreas("RO").isEmpty())
        assertNull(store.activeRegion)
        root.deleteRecursively()
    }

    private data class A(val code: String?, val bounds: DoubleArray)

    @Test
    fun `address area is chosen by municipality code, then by bounds`() {
        val cacoal = A("1100049", doubleArrayOf(-61.80, -11.62, -61.00, -10.99))
        val vilhena = A("1100304", doubleArrayOf(-60.81, -13.26, -59.78, -10.99))
        val items = listOf(vilhena, cacoal)
        fun pick(code: String?, lat: Double, lon: Double) = AreaChoice.pick(items, code, lat, lon, { it.code }, { it.bounds })
        assertEquals(cacoal, pick("1100049", -11.43, -61.44))
        // o código vale mais que o retângulo (os retângulos de municípios vizinhos se cruzam)
        assertEquals(vilhena, pick("1100304", -11.0, -61.0))
        // sem código: primeiro retângulo que contém o ponto
        assertEquals(cacoal, pick(null, -11.43, -61.44))
        assertNull(pick(null, -9.0, -63.0))
        // código de município não baixado: nenhum (o banco do vizinho não cobre; cai no banco antigo da UF)
        assertNull(pick("1100122", -11.43, -61.44))
    }
}
