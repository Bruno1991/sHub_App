package com.saile.shub.feature.camera

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaIndexTest {
    private fun entry(savedAt: Long?) = JSONObject().put("lines", "x").apply { savedAt?.let { put(MediaIndex.SAVED_AT, it) } }

    @Test fun pruneRemovesOnlyMissingMediaSavedBeforeTheListing() {
        val all = JSONObject()
            .put("viva.jpg", entry(100))
            .put("apagada.jpg", entry(100))
            .put("antiga_sem_data.jpg", entry(null))
            .put("salva_depois.jpg", entry(500))
        val removed = MediaIndex.prune(all, keep = setOf("viva.jpg"), listedAt = 300)
        assertEquals(2, removed)
        assertEquals(setOf("viva.jpg", "salva_depois.jpg"), all.keys().asSequence().toSet())
    }

    @Test fun pruneWithEverythingPresentKeepsAll() {
        val all = JSONObject().put("a.jpg", entry(1)).put("b.mp4", entry(2))
        assertEquals(0, MediaIndex.prune(all, setOf("a.jpg", "b.mp4"), 10))
        assertEquals(2, all.length())
    }

    @Test fun corruptIndexIsNotReadAsEmpty() {
        assertNull(MediaIndex.parse("{\"sHub_1.jpg\": {\"lines\": [\"UTM"))
        assertNull(MediaIndex.parse(""))
        assertTrue(MediaIndex.parse("{}")!!.length() == 0)
        assertEquals(1, MediaIndex.parse("{\"a.jpg\":{}}")!!.length())
    }

    @Test fun captureTimePrefersDateTaken() {
        assertEquals(1_700_000_000_123L, MediaIndex.captureTime(dateTakenMs = 1_700_000_000_123L, dateModifiedSec = 1_800_000_000L))
        // sem DATE_TAKEN (0 = nulo no cursor): data de modificação em segundos → ms
        assertEquals(1_800_000_000_000L, MediaIndex.captureTime(dateTakenMs = 0, dateModifiedSec = 1_800_000_000L))
    }
}
