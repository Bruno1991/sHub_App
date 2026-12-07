package com.saile.shub.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoTest {

    @Test
    fun `central meridian on the equator maps to false easting`() {
        val u = UtmConverter.toUtm(LatLon(0.0, -63.0))
        assertEquals(20, u.zone)
        assertEquals(500_000.0, u.easting, 1e-3)
        assertEquals(0.0, u.northing, 1e-3)
    }

    @Test
    fun `northing on central meridian equals scaled meridian arc`() {
        // Arco de meridiano WGS84 a 40° = 4 429 529,03 m (GeographicLib); ×0,9996
        val u = UtmConverter.toUtm(LatLon(40.0, -105.0))
        assertEquals(13, u.zone)
        assertEquals(4_427_757.22, u.northing, 0.05)
    }

    @Test
    fun `known field point in Cacoal - RO`() {
        val u = UtmConverter.toUtm(LatLon(-11.423588, -61.447459))
        assertEquals("20L", "${u.zone}${u.band}")
        assertEquals(669_378.0, u.easting, 1.0)
        assertEquals(8_736_729.0, u.northing, 1.0)
    }

    @Test
    fun `round trip across Rondonia keeps sub-millimetre accuracy`() {
        for (lat in listOf(-13.6, -11.4, -9.9, -8.0)) for (lon in listOf(-66.5, -63.3, -61.4, -60.0)) {
            val back = UtmConverter.toLatLon(UtmConverter.toUtm(LatLon(lat, lon)))
            assertTrue(Geodesy.distance(back, LatLon(lat, lon)) < 0.001)
        }
    }

    @Test
    fun `dms formatting`() {
        assertEquals("11°25'24.9\"S 61°26'50.9\"W", UtmConverter.formatDms(LatLon(-11.423588, -61.447459)))
    }

    @Test
    fun `distance bearing and area`() {
        val a = LatLon(-11.0, -61.0)
        val b = LatLon(-11.0, -61.01)
        assertEquals(1091.0, Geodesy.distance(a, b), 2.0)
        assertEquals(270.0, Geodesy.bearing(a, b), 0.1)
        assertEquals("O", Geodesy.cardinal(270.0))
        // quadrado ~100 m x 100 m perto do equador
        val d = 100.0 / 111_195.0
        val sq = listOf(LatLon(0.0, 0.0), LatLon(0.0, d), LatLon(d, d), LatLon(d, 0.0))
        assertEquals(10_000.0, Geodesy.area(sq), 30.0)
    }

    @Test
    fun `point in polygon`() {
        val ring = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0, 0.0, 0.0)
        assertTrue(Geodesy.contains(ring, 5.0, 5.0))
        assertFalse(Geodesy.contains(ring, 11.0, 5.0))
    }

    @Test
    fun `point in polygon rejects malformed rings`() {
        assertFalse(Geodesy.contains(doubleArrayOf(), 0.0, 0.0))
        assertFalse(Geodesy.contains(doubleArrayOf(0.0, 0.0, 1.0, 1.0), 0.5, 0.5))
        assertFalse(Geodesy.contains(doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0), 5.0, 5.0))
    }

    @Test
    fun `parses utm decimal and dms`() {
        val utm = CoordinateParser.parse("20L 669378 8736729")!!
        assertEquals(-11.4236, utm.lat, 1e-3)
        assertEquals(-61.4475, utm.lon, 1e-3)
        assertNotNull(CoordinateParser.parse("669378 8736729"))
        val dec = CoordinateParser.parse("-11.4236, -61.4474")!!
        assertEquals(-61.4474, dec.lon, 1e-9)
        val dec2 = CoordinateParser.parse("-11,4236 -61,4474")!!
        assertEquals(-11.4236, dec2.lat, 1e-9)
        val dms = CoordinateParser.parse("11°25'24.9\"S 61°26'50.8\"W")!!
        assertEquals(-11.4236, dms.lat, 1e-3)
        assertEquals(-61.4474, dms.lon, 1e-3)
        assertNull(CoordinateParser.parse("PTCA0088"))
        assertNull(CoordinateParser.parse("12345"))
    }
}
