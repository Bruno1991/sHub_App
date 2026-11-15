package com.saile.shub.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeHeaderTest {
    @Test fun `header shows only what was downloaded, never a state`() {
        val gb = 1024L * 1024 * 1024
        assertEquals("App 2.6.0 · 15 municípios · 6,00 GB no aparelho", HomeHeader.line("2.6.0", 15, 6 * gb))
        assertEquals("App 2.6.0 · 1 município · 1,00 GB no aparelho", HomeHeader.line("2.6.0", 1, gb))
        assertEquals("App 2.6.0 · 820,0 MB no aparelho", HomeHeader.line("2.6.0", 0, 820L * 1024 * 1024))
        assertEquals("App 2.6.0 · sem dados baixados", HomeHeader.line("2.6.0", 0, 0))
        assertEquals("ainda não medido: só a versão", "App 2.6.0", HomeHeader.line("2.6.0", null, null))
        assertFalse(HomeHeader.line("2.6.0", 3, gb).contains("Rondônia"))
    }
}
