package com.saile.shub.feature.gis

import com.saile.shub.core.map.BaseMode
import com.saile.shub.data.packages.Viewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GisRulesTest {
    @Test fun `saved base map only when the region has it`() {
        assertEquals(BaseMode.STANDARD, BaseModes.resolve(BaseMode.STANDARD, hasStandard = true, hasSatellite = true))
        assertEquals(BaseMode.SATELLITE, BaseModes.resolve(BaseMode.STANDARD, hasStandard = false, hasSatellite = true))
        assertEquals(BaseMode.STANDARD, BaseModes.resolve(BaseMode.SATELLITE, hasStandard = true, hasSatellite = false))
        assertEquals(BaseMode.SATELLITE, BaseModes.resolve(null, hasStandard = false, hasSatellite = true))
        assertEquals(BaseMode.STANDARD, BaseModes.resolve(null, hasStandard = true, hasSatellite = true))
    }

    @Test fun `small pans inside the loaded area are covered`() {
        val loaded = Viewport(-61.50, -11.50, -61.40, -11.40)
        assertTrue(ViewportCache.covers(loaded, Viewport(-61.48, -11.48, -61.42, -11.42)))
        assertFalse(ViewportCache.covers(loaded, Viewport(-61.52, -11.48, -61.44, -11.42)))
    }

    @Test fun `uc coordinate needs both values in range`() {
        assertEquals(-11.4, UcCoordinate.of(-11.4, -61.4)!!.lat, 0.0)
        assertNull(UcCoordinate.of(-11.4, null))
        assertNull(UcCoordinate.of(null, -61.4))
        assertNull(UcCoordinate.of(8736729.0, 669378.0))   // UTM gravado no lugar de grau não derruba o app
        assertNull(UcCoordinate.of(0.0, 0.0))
        assertNull(UcCoordinate.of(Double.NaN, -61.4))
    }

    @Test fun `scale is robust near powers of ten and only changes by more than 1 percent`() {
        assertEquals(500.0, Scale.nice(999.9999999999999), 0.0)
        assertEquals(1000.0, Scale.nice(1000.0), 0.0)
        assertEquals(200.0, Scale.nice(450.0), 0.0)
        assertEquals(5.0, Scale.nice(7.5), 0.0)
        for (m in generateSequence(0.0001) { it * 1.37 }.takeWhile { it < 1e7 }) assertTrue(Scale.nice(m) <= m)
        assertTrue(Scale.changed(0.0, 3.0))
        assertFalse(Scale.changed(3.0, 3.02))
        assertTrue(Scale.changed(3.0, 3.1))
    }
}
