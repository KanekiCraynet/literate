package com.literate.novel.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxNexusModelCardTextTest {

    @Test
    fun `card text is voxnexus only with original text notice`() {
        // PR #141 removed online/ML Kit fallback; the card
        // must not promise it (screenshot 24 Dec 2026).
        val texts = listOf(
            VOX_CARD_UNSUPPORTED,
            VOX_CARD_INSTALLED,
            VOX_CARD_NOT_INSTALLED,
            VOX_CARD_BENCHMARK_FAILED
        )
        for (text in texts) {
            assertFalse(text.contains("ML Kit"))
            assertFalse(text.contains("fallback", ignoreCase = true))
            assertFalse(text.contains("cadangan"))
        }
        assertTrue(VOX_CARD_INSTALLED.contains("teks asli"))
        assertTrue(VOX_CARD_NOT_INSTALLED.contains("teks asli"))
        assertTrue(VOX_CARD_UNSUPPORTED.contains("teks asli"))
    }
}
