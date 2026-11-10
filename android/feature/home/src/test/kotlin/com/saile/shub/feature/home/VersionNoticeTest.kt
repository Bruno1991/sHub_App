package com.saile.shub.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionNoticeTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Test
    fun `nothing to say when everything is recent`() {
        assertNull(VersionNotices.decide(null, null, now - 3 * day, now))
        assertNull(VersionNotices.decide(null, null, null, now))
        assertNull(VersionNotices.decide(null, null, now - 30 * day, now))   // 30 dias ainda não é "mais de 30"
    }

    @Test
    fun `new app version is highlighted`() {
        val n = VersionNotices.decide("2.2.0", null, now - day, now)!!
        assertTrue(n.highlighted)
        assertEquals("Atualização disponível", n.title)
        assertTrue(n.text.contains("app 2.2.0"))
    }

    @Test
    fun `new app and data together`() {
        val n = VersionNotices.decide("2.2.0", "2026.12.01.0800", now - 40 * day, now)!!
        assertTrue(n.highlighted)
        assertEquals("Atualizações disponíveis", n.title)
        assertTrue(n.text.contains("app 2.2.0 e dados 2026.12.01.0800"))
    }

    @Test
    fun `old data without known update is a discreet notice`() {
        val n = VersionNotices.decide(null, null, now - 31 * day, now)!!
        assertFalse(n.highlighted)
        assertEquals("Dados com 31 dias", n.title)
    }
}
