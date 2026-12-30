package com.literate.novel.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dead provider covers (HTTP 404/410) are remembered for a day
 * so list visits stop re-requesting them (QA 30 Dec 2026). */
class ImageCacheDeadUrlTest {

    @Test
    fun `only 404 and 410 count as dead`() {
        assertTrue(ImageCache.isDeadImageFailure("HTTP 404"))
        assertTrue(ImageCache.isDeadImageFailure("HTTP 410"))
        assertFalse(ImageCache.isDeadImageFailure("HTTP 403"))
        assertFalse(ImageCache.isDeadImageFailure("HTTP 500"))
        assertFalse(ImageCache.isDeadImageFailure("DNS UnknownHostException"))
        assertFalse(ImageCache.isDeadImageFailure(null))
    }

    @Test
    fun `dead url expires after the ttl`() {
        val url = "https://example.invalid/dead-cover.jpg"
        ImageCache.markImageUrlDead(url, nowMs = 1_000L)
        assertTrue(ImageCache.isImageUrlDead(url, nowMs = 2_000L))
        assertFalse(
            ImageCache.isImageUrlDead(
                url, nowMs = 1_000L + ImageCache.DEAD_IMAGE_TTL_MS + 1
            )
        )
    }
}
