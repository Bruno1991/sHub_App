package com.saile.shub.feature.camera

import com.saile.shub.feature.camera.MediaTrash.Companion.daysLeft
import com.saile.shub.feature.camera.MediaTrash.Companion.originalName
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaTrashTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_700_000_000_000L

    @Test fun daysLeftRoundsUpAndNeverGoesNegative() {
        assertEquals(30, daysLeft(now + 30 * day, now))
        assertEquals(1, daysLeft(now + 1, now))
        assertEquals(0, daysLeft(now, now))
        assertEquals(0, daysLeft(now - day, now))
    }

    @Test fun trashedPrefixIsRemoved() {
        assertEquals("sHub_20261110_091758_760.jpg", originalName(".trashed-1765360000-sHub_20261110_091758_760.jpg"))
        assertEquals("sHub_VID_20261110_092110.mp4", originalName("sHub_VID_20261110_092110.mp4"))
    }
}
