package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaDexApiTest {

    @Test
    fun `app user agent is locked to the value verified live with http 200`() {
        // Verified against api.mangadex.org on 21 Dec 2026: this UA
        // returns 200. Changing it must be a deliberate, re-verified
        // edit here, not a drive-by.
        assertEquals("LITERATE-Android/1.0", MangaDexApi.USER_AGENT)
        assertEquals("LITERATE-Android/1.0", MangaDexApi.requestHeaders()["User-Agent"])
        assertEquals("application/json", MangaDexApi.requestHeaders()["Accept"])
    }

    @Test
    fun `only api host allowed, bare mangadex org not added`() {
        assertEquals(setOf("api.mangadex.org"), MangaDexApi.ALLOWED_HOSTS)
        assertTrue(isAllowedHost("https://api.mangadex.org/manga?limit=1", MangaDexApi.ALLOWED_HOSTS))
        assertFalse(isAllowedHost("https://mangadex.org/title/x", MangaDexApi.ALLOWED_HOSTS))
        assertFalse(isAllowedHost("https://www.mangadex.org/title/x", MangaDexApi.ALLOWED_HOSTS))
        assertFalse(
            isAllowedHost("https://api.mangadex.org.evil.com/manga", MangaDexApi.ALLOWED_HOSTS)
        )
    }
}
