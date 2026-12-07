package com.saile.shub.data.packages

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class PackagesTest {

    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readBytes()

    @Test
    fun `manifest signed by the Python pipeline is accepted by the app`() {
        val raw = res("manifest_ro.json")
        val sig = String(res("manifest_ro.json.sig")).trim()
        val verifier = ManifestVerifier(String(res("manifest_public_key.txt")))
        assertTrue(verifier.verify(raw, sig))
        val m = RegionManifest.parse(raw)
        assertEquals("RO", m.region)
        // o satélite (tipo "satellite") desse manifesto antigo é ignorado desde o 2.9.0
        assertEquals(setOf(PackageKind.NETWORK, PackageKind.CLIENTS, PackageKind.MUNICIPALITIES, PackageKind.BASEMAP), m.files.map { it.kind }.toSet())
        assertTrue(m.totalSize > 400_000_000)
    }

    @Test
    fun `current pipeline manifest with lineage is accepted and lineage is ignored`() {
        // passo 1 da estrutura de dados (docs/UPDATES.md §7): `sources` em cada arquivo, que o app não lê
        val raw = res("manifest_ro_lineage.json")
        val sig = String(res("manifest_ro_lineage.json.sig")).trim()
        assertTrue(ManifestVerifier(String(res("manifest_public_key.txt"))).verify(raw, sig))
        val m = RegionManifest.parse(raw)
        assertEquals(listOf(PackageKind.NETWORK, PackageKind.CLIENTS, PackageKind.MUNICIPALITIES, PackageKind.BASEMAP), m.files.map { it.kind })
        assertEquals(listOf("© OpenStreetMap (ODbL) · Protomaps", "Contém dados modificados Copernicus Sentinel", "Malhas © IBGE"), m.attribution)
        assertTrue(m.file(PackageKind.NETWORK)!!.transport != null)
        val plain = JSONObject(String(raw, Charsets.UTF_8)).apply {
            val files = getJSONArray("files")
            for (i in 0 until files.length()) assertTrue(files.getJSONObject(i).remove("sources") != null)
        }.toString().toByteArray()
        val withoutLineage = RegionManifest.parse(plain)
        assertEquals(withoutLineage.files, m.files)
        assertEquals(withoutLineage.attribution, m.attribution)
        assertEquals(withoutLineage.version, m.version)
    }

    private fun manifestJson(vararg files: Pair<String, String>, createdAt: String? = "2026-11-10T12:30:00+00:00") = JSONObject()
        .put("schema", 1).put("region", "RO").put("name", "Rondônia").put("version", "2026.11.10.1230")
        .apply { createdAt?.let { put("createdAt", it) } }
        .put("bounds", JSONArray("[-66.8,-13.7,-59.8,-8.0]")).put("center", JSONArray("[-63.4,-10.8,6.5]"))
        .put("attribution", JSONArray(listOf("© OpenStreetMap (ODbL) · Protomaps", "Endereços: IBGE – CNEFE 2022", "© OpenStreetMap (ODbL) · Protomaps")))
        .put("files", JSONArray(files.map { (k, n) -> JSONObject().put("kind", k).put("name", n).put("size", 1234).put("sha256", "ab".repeat(32)) }))
        .toString().toByteArray()

    @Test
    fun `retired and unknown kinds are ignored, the vector basemap and addresses are read`() {
        for (old in listOf("satellite", "satellite_uf", "satellite_detail", "basemap_uf", "world_basemap", "future_kind")) {
            assertNull(old, PackageKind.of(old))
        }
        val m = RegionManifest.parse(manifestJson(
            "satellite_uf" to "satelite_ro.pmtiles", "satellite_detail" to "detalhe_ro.pmtiles", "basemap_uf" to "mapa_google_ro.pmtiles",
            "basemap" to "padrao_ro.pmtiles", "addresses" to "enderecos_ro.sqlite", "future_kind" to "futuro_ro.sqlite",
        ))
        assertEquals(listOf(PackageKind.BASEMAP, PackageKind.ADDRESSES), m.files.map { it.kind })
        assertEquals("padrao_ro.pmtiles", m.file(PackageKind.BASEMAP)!!.name)
        assertEquals("2026-11-10T12:30:00+00:00", m.createdAt)
    }

    @Test
    fun `generation date comes from createdAt or from the version`() {
        val expected = java.time.OffsetDateTime.parse("2026-11-10T12:30:00Z").toInstant().toEpochMilli()
        assertEquals(expected, RegionManifest.parse(manifestJson()).createdAtMillis)
        val fromVersion = java.time.LocalDate.of(2026, 11, 10).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(fromVersion, RegionManifest.parse(manifestJson(createdAt = null)).createdAtMillis)
        assertNull(RegionManifest.createdAtMillis(null, "v1"))
        assertEquals(fromVersion, RegionManifest.createdAtMillis("lixo", "2026.11.10"))
    }

    /** Cabeçalho PMTiles v3 de 127 bytes, como o go-pmtiles grava. */
    private fun pmtilesHeader(minZoom: Int, maxZoom: Int, bounds: DoubleArray, tileType: Int = 4): ByteArray {
        val b = ByteBuffer.allocate(PmtilesHeader.SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put("PMTiles".toByteArray()).put(3)
        b.putLong(8, 127).putLong(16, 100).putLong(24, 227).putLong(32, 50)
        b.put(96, 1).put(97, 2).put(98, 1).put(99, tileType.toByte()).put(100, minZoom.toByte()).put(101, maxZoom.toByte())
        b.putInt(102, (bounds[0] * 1e7).toInt()).putInt(106, (bounds[1] * 1e7).toInt()).putInt(110, (bounds[2] * 1e7).toInt()).putInt(114, (bounds[3] * 1e7).toInt())
        b.put(118, 14).putInt(119, (-61.43 * 1e7).toInt()).putInt(123, (-11.43 * 1e7).toInt())
        return b.array()
    }

    @Test
    fun `pmtiles v3 header is read`() {
        val h = PmtilesHeader.parse(pmtilesHeader(12, 16, doubleArrayOf(-61.6461, -11.8952, -60.9763, -11.1503)))!!
        assertEquals(12, h.minZoom)
        assertEquals(16, h.maxZoom)
        assertArrayEquals(doubleArrayOf(-61.6461, -11.8952, -60.9763, -11.1503), h.bounds, 1e-6)
        assertArrayEquals(doubleArrayOf(-61.43, -11.43), h.center, 1e-6)
        assertEquals(14, h.centerZoom)
        assertEquals("WebP", h.tileTypeName)
        assertEquals(227L, h.metadataOffset)
        assertEquals(2, h.internalCompression)
        // zoom acima de 127 não vira negativo (byte sem sinal)
        assertEquals(200, PmtilesHeader.parse(pmtilesHeader(0, 200, doubleArrayOf(0.0, 0.0, 1.0, 1.0)))!!.maxZoom)
    }

    @Test
    fun `non pmtiles or old version is refused`() {
        assertNull(PmtilesHeader.parse(ByteArray(127)))
        assertNull(PmtilesHeader.parse(pmtilesHeader(0, 1, doubleArrayOf(0.0, 0.0, 1.0, 1.0)).copyOf(100)))
        assertNull(PmtilesHeader.parse(pmtilesHeader(0, 1, doubleArrayOf(0.0, 0.0, 1.0, 1.0)).also { it[7] = 2 }))
    }

    @Test
    fun `credits are the ones of the uf manifest without repeats`() {
        val m = RegionManifest.parse(manifestJson("network" to "rede_ro.sqlite"))
        val r = ActiveRegion(m, null, null, null, null)
        assertEquals(listOf("© OpenStreetMap (ODbL) · Protomaps", "Endereços: IBGE – CNEFE 2022"), r.attribution)
        assertNull("sem banco de endereços nem malha antiga, não há município", r.municipalityAt(-11.4, -61.4))
    }

    @Test
    fun `missing lists only what the manifest declares and is not on the device`() {
        val m = RegionManifest.parse(manifestJson("network" to "rede_ro.sqlite", "basemap" to "padrao_ro.pmtiles", "satellite_uf" to "satelite_ro.pmtiles"))
        assertEquals(listOf(PackageKind.NETWORK, PackageKind.BASEMAP), ActiveRegion(m, null, null, null, null).missing)
        assertEquals(listOf(PackageKind.NETWORK), ActiveRegion(m, File("padrao_ro.pmtiles"), null, null, null).missing)
    }

    @Test
    fun `municipality uf comes from the ibge code, not from the active region`() {
        assertEquals("MT", IbgeUf.sigla("5103304"))
        assertEquals("RO", IbgeUf.sigla("1100015"))
        assertNull(IbgeUf.sigla(null))
        assertNull(IbgeUf.sigla("9"))
        val r = ActiveRegion(RegionManifest.parse(manifestJson("network" to "rede_ro.sqlite")), null, null, null, null)
        assertEquals("MT", r.ufOf(Municipality("5103304", "Comodoro")))
        assertEquals("RO", r.ufOf(Municipality(null, "Cacoal")))
    }

    @Test
    fun `tampered manifest is rejected`() {
        val raw = res("manifest_ro.json")
        val sig = String(res("manifest_ro.json.sig")).trim()
        val verifier = ManifestVerifier(String(res("manifest_public_key.txt")))
        val tampered = String(raw).replace("Rondônia", "Rondonia").toByteArray()
        assertFalse(verifier.verify(tampered, sig))
        assertFalse(verifier.verify(raw, "MEUCIQ" + sig.drop(6)))
    }

    @Test
    fun `geometry codec matches the pipeline format`() {
        val b = ByteBuffer.allocate(2 + 4 + 16 + 4 + 8).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(2).putInt(2).putInt(-61_123_456).putInt(-11_654_321).putInt(-61_200_000).putInt(-11_300_000)
        b.putInt(1).putInt(-60_000_000).putInt(-10_000_000)
        val parts = Codec.decodeParts(b.array())
        assertEquals(2, parts.size)
        assertArrayEquals(doubleArrayOf(-61.123456, -11.654321, -61.2, -11.3), parts[0], 1e-9)
        assertArrayEquals(doubleArrayOf(-60.0, -10.0), parts[1], 1e-9)
    }

    @Test
    fun `text normalization matches the pipeline (search contract)`() {
        assertEquals("acao sao joao 12", Codec.normalize("Ação-São João 12"))
        assertEquals("cfrm0188", Codec.normalize("CFRM0188"))
        assertEquals("cfrm* 01*", Codec.ftsQuery("CFRM 01"))
        assertNull(Codec.ftsQuery("  --  "))
    }

    @Test
    fun `sha256 of file`() {
        val f = Files.createTempFile("x", ".bin").toFile().apply { writeText("abc"); deleteOnExit() }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PackageSync.sha256(f))
        File(f.path).delete()
    }

    @Test
    fun `readable attribute keys`() {
        assertEquals("Número operativo", NetworkDb.readableKey("NUMERO_OPERATIVO"))
        assertEquals("Data de instalação", NetworkDb.readableKey("DATE_INSTA"))
        assertEquals("Campo novo", NetworkDb.readableKey("CAMPO_NOVO"))
    }
}
