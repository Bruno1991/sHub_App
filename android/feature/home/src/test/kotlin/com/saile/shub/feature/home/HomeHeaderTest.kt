package com.saile.shub.feature.home

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeHeaderTest {
    @Test fun `header shows only the app version, never municipalities, sizes or a state`() {
        assertEquals("App 2.9.0", HomeHeader.line("2.9.0"))
    }
}
