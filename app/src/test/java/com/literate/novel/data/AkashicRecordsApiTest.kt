package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AkashicRecordsApiTest {

    @Test
    fun `dispatch is exact public-api wordpress host only`() {
        assertEquals(setOf("public-api.wordpress.com"), AkashicRecordsApi.WP_DISPATCH_HOSTS)
        assertTrue(
            isAllowedHost(
                "https://public-api.wordpress.com/rest/v1.1/sites/crimsonmagic.me/posts/1",
                AkashicRecordsApi.WP_DISPATCH_HOSTS
            )
        )
    }

    @Test
    fun `direct blog and crimsonmagic urls are not dispatched to akashic`() {
        // fetchChapterContent only parses WP-API JSON from
        // public-api.wordpress.com and refuses these hosts; routing
        // them to Akashic only burned the dispatch timeout.
        val refused = listOf(
            "https://crimsonmagic.me/akashic-1-1/",
            "https://www.crimsonmagic.me/akashic-1-1/",
            "https://notrans.wordpress.com/knights-magic/",
            "https://frostfire10.wordpress.com/post/",
            "https://wordpress.com/post/",
            "https://public-api.wordpress.com.evil.com/rest/v1.1/sites/x/posts/1",
            "https://evilpublic-api.wordpress.com/rest/v1.1/sites/x/posts/1"
        )
        for (url in refused) {
            assertFalse(url, isAllowedHost(url, AkashicRecordsApi.WP_DISPATCH_HOSTS))
            assertFalse(url, ResilientHttp.isAllowedUrl(url, AkashicRecordsApi.WP_DISPATCH_HOSTS))
        }
    }
}
