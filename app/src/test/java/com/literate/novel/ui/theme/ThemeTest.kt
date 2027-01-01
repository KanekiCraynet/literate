package com.literate.novel.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun `named themes update palette and unknown resets to default`() {
        applyAppTheme("MIDNIGHT")
        assertEquals(Color(0xFF090F1D), BgDark)

        applyAppTheme("LIGHT")
        assertEquals(Color(0xFFF3F4F6), BgDark)

        applyAppTheme("EMERALD")
        assertEquals(Color(0xFF06110E), BgDark)

        // Unknown names fall back to DEFAULT (Midnight Library).
        applyAppTheme("unknown")
        assertEquals(Color(0xFF0B0E10), BgDark)
        assertEquals(Color(0xFF63E6BE), MintPrimary)
        assertEquals(Color(0xFFE8B34B), MintSecondary)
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
        assertEquals(Color(0xFF0B0E10), dark.background)
        assertEquals(Color(0xFFE8B34B), dark.tertiary)
    }

    @Test
    fun `midnight library type scale and radius family`() {
        assertEquals(19.sp, literateTypography.titleLarge.fontSize)
        assertEquals(14.sp, literateTypography.bodyMedium.fontSize)
        assertEquals(
            androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            literateShapes.small
        )
        assertEquals(
            androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            literateShapes.large
        )
    }
}
