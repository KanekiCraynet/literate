package com.literate.novel.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifikasiQuietTimeTest {

    @Test
    fun `cloud colon format matches dot preset`() {
        assertTrue(quietTimeRangesMatch("22.00 – 07.00", "22:00 - 07:00"))
        assertTrue(quietTimeRangesMatch("00.00 – 08.00", "0:00 - 8:00"))
    }

    @Test
    fun `different ranges do not match`() {
        assertFalse(quietTimeRangesMatch("22.00 – 07.00", "23:00 - 07:00"))
        assertFalse(quietTimeRangesMatch("22.00 – 07.00", "22:00 - 06:00"))
    }

    @Test
    fun `invalid clock values do not match a preset`() {
        assertFalse(quietTimeRangesMatch("22.00 – 07.00", "21:60 - 07:00"))
        assertFalse(quietTimeRangesMatch("00.00 – 08.00", "24:00 - 08:00"))
        assertFalse(quietTimeRangesMatch("22.00 – 07.00", "99:99 22:00 - 07:00"))
        assertFalse(quietTimeRangesMatch("22.00 – 07.00", "x 22:00 - 07:00"))
    }

    @Test
    fun `unparseable values fall back to exact match`() {
        assertTrue(quietTimeRangesMatch("mati", " mati "))
        assertFalse(quietTimeRangesMatch("mati", "22:00 - 07:00"))
    }
}
