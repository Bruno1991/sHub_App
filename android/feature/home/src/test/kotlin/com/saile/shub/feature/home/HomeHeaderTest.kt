package com.saile.shub.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeHeaderTest {
    @Test fun `header shows the app version and downloaded municipalities, never sizes or a state`() {
        assertEquals("App 2.8.0 · 15 municípios", HomeHeader.line("2.8.0", 15))
        assertEquals("App 2.8.0 · 1 município", HomeHeader.line("2.8.0", 1))
        assertEquals("App 2.8.0", HomeHeader.line("2.8.0", 0))
        assertEquals("ainda não medido: só a versão", "App 2.8.0", HomeHeader.line("2.8.0", null))
        assertFalse(HomeHeader.line("2.8.0", 3).contains("Rondônia"))
        assertFalse("o tamanho fica em Configurações", HomeHeader.line("2.8.0", 3).contains("GB"))
    }
}
