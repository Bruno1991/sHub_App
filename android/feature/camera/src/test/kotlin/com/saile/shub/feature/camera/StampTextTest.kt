package com.saile.shub.feature.camera

import com.saile.shub.core.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class StampTextTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val porto = LatLon(-8.7612, -63.9004)
    private fun data(
        position: LatLon? = porto, altitude: Double? = 92.4, accuracy: Float? = 3.25f, azimuth: Float? = 17f, address: String? = null,
    ) = StampData(1_700_000_000_123L, position, altitude, accuracy, azimuth, address, "sFoto")

    @Test fun geoUsesSevenDecimalsWithDot() = assertEquals("-8.7612000, -63.9004000", StampText.geo(data()))

    @Test fun utmHasZoneBandAndMeters() = assertTrue(StampText.utm(data()).matches(Regex("""20L \d{6} \d{7}""")))

    @Test fun altitudeVariants() {
        assertEquals("Alt: 92m (±3.3m)", StampText.altitude(data(accuracy = 3.3f)))
        assertEquals("Alt: 92m", StampText.altitude(data(accuracy = null)))
        assertEquals("Precisão: ±3.3m", StampText.altitude(data(altitude = null, accuracy = 3.3f)))
        assertEquals(StampText.UNAVAILABLE, StampText.altitude(data(position = null)))
    }

    @Test fun azimuthWithPortugueseCardinals() {
        assertEquals("17° N", StampText.azimuth(data()))
        assertEquals("90° L", StampText.azimuth(data(azimuth = 90f)))
        assertEquals("270° O", StampText.azimuth(data(azimuth = -90f)))
        assertEquals("SO", StampText.cardinal(225f))
        assertEquals(StampText.UNAVAILABLE, StampText.azimuth(data(azimuth = null)))
    }

    @Test fun missingPositionIsUnavailable() {
        assertEquals(StampText.UNAVAILABLE, StampText.utm(data(position = null)))
        assertEquals(StampText.UNAVAILABLE, StampText.geo(data(position = null)))
    }

    @Test fun dateAndFileNames() {
        assertEquals("14/11/2023 22:13:20", StampText.dateTime(data(), utc))
        assertEquals("sHub_20231114_221320_123.jpg", StampText.photoName(1_700_000_000_123L, utc))
        assertEquals("sHub_VID_20231114_221320.mp4", StampText.videoName(1_700_000_000_123L, utc))
    }

    @Test fun overlayLinesIncludeAddressOnlyWhenKnown() {
        assertEquals(5, StampText.overlayLines(data(), utc).size)
        val lines = StampText.overlayLines(data(address = "Rua A - Centro - Porto Velho-RO"), utc)
        assertEquals("Endereço: Rua A - Centro - Porto Velho-RO", lines.last())
        assertEquals("AZ: 17° N", lines[3])
    }

    @Test fun ufAbbreviation() {
        assertEquals("RO", StampText.ufOf("Rondônia"))
        assertEquals("SP", StampText.ufOf("São Paulo"))
    }

    @Test fun addressLineFromGeocoderAndOfflinePackage() {
        // Wi-Fi: rua e bairro do Geocoder; cidade do pacote offline (UF já em sigla)
        assertEquals("Rua A - Centro - Porto Velho-RO", StampText.addressLine("Rua A", "Centro", "Porto Velho", "RO"))
        // Geocoder sem pacote: UF por extenso vira sigla
        assertEquals("Rua A - Centro - Cacoal-RO", StampText.addressLine("Rua A", "Centro", "Cacoal", "Rondônia"))
        // offline: só município do pacote
        assertEquals("Cacoal-RO", StampText.addressLine(null, null, "Cacoal", "ro"))
        // sem rua, com bairro
        assertEquals("Centro - Cacoal-RO", StampText.addressLine(" ", "Centro", "Cacoal", "RO"))
        // nada conhecido: sem endereço (nunca o anterior)
        assertEquals(null, StampText.addressLine(null, "", null, null))
    }

    @Test fun recentFixHasNoWarning() {
        val now = 1_700_000_000_000L
        val d = StampData(now, porto, 92.4, 3.25f, 17f, null, "sFoto", fixTime = now - StampText.STALE_MS)
        assertEquals(null, StampText.positionAge(d))
        assertEquals(null, StampText.positionAge(d.copy(fixTime = null)))   // hora do fix desconhecida
    }

    @Test fun staleFixIsMarkedOnTheStamp() {
        val now = 1_700_000_000_000L
        val d = StampData(now, porto, 92.4, 3.25f, 17f, null, "sFoto", fixTime = now - 45_000)
        assertEquals("GPS: última posição há 45 s", StampText.positionAge(d))
        assertEquals("GPS: última posição há 10 min", StampText.positionAge(d.copy(fixTime = now - 10 * 60_000 - 5_000)))
        assertEquals("GPS: última posição há 2 h 5 min", StampText.positionAge(d.copy(fixTime = now - (125 * 60_000))))
        assertTrue("GPS: última posição há 45 s" in StampText.overlayLines(d, utc))
        assertEquals(null, StampText.positionAge(d.copy(position = null)))   // sem posição: "indisponível" já diz tudo
    }
}
