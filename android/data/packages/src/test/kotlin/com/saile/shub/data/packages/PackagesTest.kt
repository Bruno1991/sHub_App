package com.saile.shub.data.packages

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        assertEquals(setOf(PackageKind.NETWORK, PackageKind.CLIENTS, PackageKind.MUNICIPALITIES, PackageKind.BASEMAP, PackageKind.SATELLITE), m.files.map { it.kind }.toSet())
        assertTrue(m.totalSize > 500_000_000)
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
    fun `natural order for books and routes`() {
        assertEquals(listOf("2", "10", "11", "A"), listOf("11", "A", "10", "2").sortedWith(ClientsDb.naturalOrder))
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
