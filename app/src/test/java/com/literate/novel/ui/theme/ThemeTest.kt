package com.literate.novel.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun `named themes update palette and unknown resets to default`() {
        applyAppTheme("MIDNIGHT")
        assertEquals(Color(0xFF090F1D), BgDark)

        applyAppTheme("LIGHT")
        assertEquals(Color(0xFFF3F4F6), BgDark)

        applyAppTheme("unknown")
        assertEquals(Color(0xFF000000), BgDark)
    }

    @Test
    fun `color scheme is rebuilt from the active palette`() {
        applyAppTheme("LIGHT")
        val light = literateColorScheme("LIGHT")
        assertEquals(Color(0xFFF3F4F6), light.background)
        assertEquals(Color(0xFF111827), light.onBackground)

        applyAppTheme("MIDNIGHT")
        val midnight = literateColorScheme("MIDNIGHT")
        assertEquals(Color(0xFF090F1D), midnight.background)

        applyAppTheme("DEFAULT")
        val dark = literateColorScheme("DEFAULT")
        assertEquals(Color(0xFF000000), dark.background)
    }
}
