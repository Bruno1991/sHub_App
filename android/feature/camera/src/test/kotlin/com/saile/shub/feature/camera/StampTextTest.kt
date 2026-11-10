package com.saile.shub.feature.camera

import com.saile.shub.core.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class StampTextTest {
    private val porto = ZoneId.of("America/Porto_Velho")
    // 2026-11-09 20:45:12 em Rondônia (UTC-4)
    private val t = 1_794_271_512_000L

    private fun data(position: LatLon? = LatLon(-11.423588, -61.447459), code: String? = "CACTD01647") = StampData(
        timeMs = t, position = position, altitudeM = 212.4, accuracyM = 4.2f, headingDeg = 347,
        municipality = "Cacoal - RO", code = code, layer = "Transformador", note = "Poste 12",
    )

    @Test
    fun `full stamp lines`() {
        assertEquals(
            listOf(
                "09/11/2026 20:45:12 · Cacoal - RO",
                "UTM 20L 669378 8736729 (SIRGAS 2000)",
                "-11.423588, -61.447459 · Alt. 212 m · ±4 m",
                "Azimute 347° N",
                "CACTD01647 · Transformador",
                "Poste 12",
            ),
            StampText.lines(data(), StampOptions(), porto),
        )
    }

    @Test
    fun `optional parts can be hidden and missing GPS is explicit`() {
        val lines = StampText.lines(data(position = null, code = null), StampOptions(showHeading = false), porto)
        assertEquals(listOf("09/11/2026 20:45:12 · Cacoal - RO", "Sem posição GPS", "Poste 12"), lines)
    }

    @Test
    fun `speed, index and multi-line note`() {
        val d = data().copy(speedKmh = 42.4f, index = 7, note = "Linha 1\n\nLinha 2")
        val lines = StampText.lines(d, StampOptions(showSpeed = true, showIndex = true), porto)
        assertEquals("Azimute 347° N · Vel. 42 km/h", lines[3])
        assertEquals(listOf("Linha 1", "Linha 2", "Nº 0007"), lines.takeLast(3))
    }

    @Test
    fun `exif time honours the stored offset`() {
        // 2026-11-09 20:45:12 em Rondônia (UTC-4)
        assertEquals(t, PhotoSaver.parseExifTime("2026:11:09 20:45:12", "-04:00"))
        assertEquals(null, PhotoSaver.parseExifTime("lixo", null))
    }

    @Test
    fun `exif description is plain ascii`() {
        assertEquals("09/11/2026 - Cacoal | +/-4 m | Azimute 347 graus N | Sao Joao", PhotoSaver.toAscii("09/11/2026 · Cacoal | ±4 m | Azimute 347° N | São João"))
    }

    @Test
    fun `file name is sortable and safe`() {
        assertEquals("sHub_20261109_204512_CACTD01647.jpg", StampText.fileName(data(code = "CACTD/01647"), zone = porto))
        assertEquals("sHub_20261109_204512.jpg", StampText.fileName(data(code = null), zone = porto))
        assertEquals("Equipe1_20261109_204512_original.jpg", StampText.fileName(data(code = null), "Equipe 1", "original", porto))
    }
}
