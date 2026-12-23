package com.literate.novel.data

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the 21 Dec 2026 review finding: provider
 * responses were cached for 24h without shape validation (except
 * Syosetsu/Akashic), so one error response with HTTP 200 locked a
 * provider for a day. org.json is stubbed on the plain JVM, so
 * these run under Robolectric like the other parser tests.
 */
@RunWith(RobolectricTestRunner::class)
class ProviderPayloadTest {

    @Test
    fun `json object requires an expected endpoint key`() {
        assertTrue(ProviderPayload.isJsonObject("""{"data":[1]}""", "data"))
        assertTrue(ProviderPayload.isJsonObject("""{"result":[]}""", "result", "data"))
        // Error envelopes carry none of the endpoint keys.
        assertFalse(ProviderPayload.isJsonObject("""{"error":"not found"}""", "data"))
        assertFalse(
            ProviderPayload.isJsonObject(
                """{"code":"rest_no_route","message":"No route","data":{"status":404}}""",
                "result"
            )
        )
        assertFalse(ProviderPayload.isJsonObject("""{"data":null}""", "data"))
        // An HTML error page is not a JSON payload.
        assertFalse(ProviderPayload.isJsonObject("<html>error</html>", "data"))
        assertFalse(ProviderPayload.isJsonObject("", "data"))
        assertFalse(ProviderPayload.isJsonObject("bukan json", "data"))
    }

    @Test
    fun `json array accepts genuine empty results only`() {
        assertTrue(ProviderPayload.isJsonArray("[]"))
        assertTrue(ProviderPayload.isJsonArray("""[{"slug":"a"}]"""))
        assertFalse(ProviderPayload.isJsonArray("""{"code":"rest_error"}"""))
        assertFalse(ProviderPayload.isJsonArray("<html></html>"))
    }

    @Test
    fun `sanka envelope requires success and endpoint key`() {
        assertTrue(
            ProviderPayload.isSankaJson(
                """{"success":true,"komikList":[]}""", "komikList", "data"
            )
        )
        assertFalse(
            ProviderPayload.isSankaJson(
                """{"success":false,"message":"rate limited"}""", "komikList"
            )
        )
        assertFalse(
            ProviderPayload.isSankaJson("""{"success":true}""", "komikList", "data")
        )
        assertFalse(ProviderPayload.isSankaJson("""{"komikList":[]}""", "komikList"))
    }

    @Test
    fun `html requires document shape marker and no interstitial`() {
        val page = "<!DOCTYPE html><html><body>" +
            "<a href=\"/manga/x/\">x</a>" + "y".repeat(300) + "</body></html>"
        assertTrue(ProviderPayload.isHtml(page, "/manga/"))
        assertTrue(ProviderPayload.isHtml(page))
        assertFalse(ProviderPayload.isHtml(page, "/series/"))
        val challenge = "<!DOCTYPE html><html><head><title>Just a moment...</title>" +
            "</head><body>" + "z".repeat(300) + "</body></html>"
        assertFalse(ProviderPayload.isHtml(challenge))
        assertFalse(ProviderPayload.isHtml("""{"data":[]}"""))
        assertFalse(ProviderPayload.isHtml("<html>pendek</html>"))
        assertFalse(ProviderPayload.isHtml(""))
        // Benign Cloudflare JSD/precursor script on a genuine
        // page (IndoWebNovel/RanahNovel/LightNovelsAI live
        // 23 Dec 2026) must not reject the page; a real
        // challenge-platform path still does.
        val genuine = "<!DOCTYPE html><html><head><title>Chapter 1</title>" +
            "<script>var u='/cdn-cgi/challenge-platform/scripts/jsd/" +
            "main.js?ray=abc';</script></head><body>" +
            "<div class=\"entry-content\">" + "isi ".repeat(80) +
            "</div></body></html>"
        assertTrue(ProviderPayload.isHtml(genuine, "entry-content"))
        val precursor = genuine.replace("scripts/jsd/", "scripts/precursor/")
        assertTrue(ProviderPayload.isHtml(precursor, "entry-content"))
        val realChallenge = genuine.replace(
            "scripts/jsd/main.js?ray=abc", "h/b/orchestrate/chl_page/v1"
        )
        assertFalse(ProviderPayload.isHtml(realChallenge, "entry-content"))
    }

    @Test
    fun `text rejects blank and html error pages`() {
        assertTrue(ProviderPayload.isText("Bab 1\nIsi cerita."))
        assertFalse(ProviderPayload.isText("   "))
        assertFalse(ProviderPayload.isText("<!DOCTYPE html><html>error</html>"))
        assertFalse(ProviderPayload.isText("pendek", minLength = 50))
    }

    @Test
    fun `typed fields reject wrong value types`() {
        // Key present but wrong type used to cache as an empty result.
        assertFalse(
            ProviderPayload.isJsonArrayField(
                """{"data":"temporarily unavailable"}""", "data"
            )
        )
        assertTrue(ProviderPayload.isJsonArrayField("""{"data":[]}""", "data"))
        assertFalse(
            ProviderPayload.isJsonObjectField("""{"data":[1,2]}""", "data")
        )
        assertTrue(
            ProviderPayload.isJsonObjectField("""{"data":{"title":"x"}}""", "data")
        )
        assertFalse(
            ProviderPayload.isSankaArray(
                """{"success":true,"komikList":"error"}""", "komikList"
            )
        )
        assertTrue(
            ProviderPayload.isSankaArray(
                """{"success":true,"komikList":[]}""", "komikList"
            )
        )
        assertFalse(
            ProviderPayload.isSankaObject(
                """{"success":true,"detail":[]}""", "detail"
            )
        )
    }

    @Test
    fun `chapter dialogue is not an interstitial`() {
        val chapter = "<!DOCTYPE html><html><head><title>Chapter 5</title></head>" +
            "<body><div id=\"content\">\"Just a moment,\" she said. " +
            "Attention required, checking your browser, she joked. " +
            "y".repeat(300) + "</div></body></html>"
        assertTrue(ProviderPayload.isHtml(chapter, "id=\"content\""))
        assertFalse(ProviderPayload.isErrorPage(chapter))
        // Structural challenge markers still reject anywhere.
        val challenge = "<!DOCTYPE html><html><head><title>x</title></head>" +
            "<body><div class=\"cf-challenge\">" + "z".repeat(300) +
            "</div></body></html>"
        assertTrue(ProviderPayload.isErrorPage(challenge))
    }

    @Test
    fun `error envelope rejects even with payload key present`() {
        // Shape-only validation cached these as empty results.
        assertFalse(
            ProviderPayload.isJsonArrayField(
                """{"success":false,"data":[]}""", "data"
            )
        )
        assertFalse(
            ProviderPayload.isJsonArrayField(
                """{"error":"rate limited","data":[]}""", "data"
            )
        )
        assertFalse(
            ProviderPayload.isJsonObjectField(
                """{"error":{"code":429},"data":{"title":"x"}}""", "data"
            )
        )
        assertFalse(
            ProviderPayload.isJsonObject(
                """{"code":"rest_no_route","message":"No route","data":{"status":404}}""",
                "data"
            )
        )
        // error=null / error="" is how providers spell success.
        assertTrue(
            ProviderPayload.isJsonArrayField(
                """{"error":null,"data":[]}""", "data"
            )
        )
        assertTrue(
            ProviderPayload.isJsonArrayField(
                """{"error":"","data":[{"id":1}]}""", "data"
            )
        )
        assertTrue(
            ProviderPayload.isJsonArrayField(
                """{"result":"ok","data":[]}""", "data"
            )
        )
    }

    @Test
    fun `null-only array and empty object are not payloads`() {
        assertFalse(
            ProviderPayload.isJsonArrayField(
                """{"data":[null,null]}""", "data"
            )
        )
        assertTrue(
            ProviderPayload.isJsonArrayField(
                """{"data":[null,{"id":1}]}""", "data"
            )
        )
        assertFalse(
            ProviderPayload.isJsonObjectField(
                """{"data":{}}""", "data"
            )
        )
    }

    @Test
    fun `error page with site chrome is not a catalog page`() {
        val notFound = "<!DOCTYPE html><html><head>" +
            "<title>404 Not Found</title></head><body>" +
            "<footer>komiku</footer>" + "y".repeat(300) +
            "</body></html>"
        assertFalse(ProviderPayload.isHtml(notFound, "komiku"))
        val rateLimited = "<!DOCTYPE html><html><head>" +
            "<title>Too Many Requests</title></head><body>" +
            "y".repeat(300) + "</body></html>"
        assertFalse(ProviderPayload.isHtml(rateLimited))
    }

    @Test
    fun `json error envelope is not chapter text`() {
        assertFalse(
            ProviderPayload.isText(
                """{"error":"chapter unavailable, try again later"}"""
            )
        )
        assertFalse(
            ProviderPayload.isText(
                """{"success":false,"message":"gone"}"""
            )
        )
        // Dialogue that merely starts with a brace stays text.
        assertTrue(ProviderPayload.isText("{Dia} membuka pintu."))
    }

    @Test
    fun `stale cache fallback is age bounded`() {
        val hour = 60L * 60 * 1000
        // Fresh within TTL either way.
        assertTrue(LiterateCache.apiCacheServable(23 * hour, false))
        assertTrue(LiterateCache.apiCacheServable(23 * hour, true))
        // Past TTL: only the stale-if-error path serves it.
        assertFalse(LiterateCache.apiCacheServable(25 * hour, false))
        assertTrue(LiterateCache.apiCacheServable(25 * hour, true))
        assertTrue(
            LiterateCache.apiCacheServable(
                LiterateCache.MAX_STALE_MS, true
            )
        )
        // Past the stale bound: never served, fetch error surfaces.
        assertFalse(
            LiterateCache.apiCacheServable(
                LiterateCache.MAX_STALE_MS + 1, true
            )
        )
        assertFalse(
            LiterateCache.apiCacheServable(365 * 24 * hour, true)
        )
        // Clock moved backwards: fresh, not mass eviction.
        assertTrue(LiterateCache.apiCacheServable(-hour, false))
    }

    @Test
    fun `stale entry past bound is evicted on read, translation kept`() {
        val context = ApplicationProvider
            .getApplicationContext<android.content.Context>()
        // LiterateCache binds its dirs once per process; another
        // test class may have bound them to a different sandbox.
        // Rebind to this context so the files below are the ones
        // the cache actually reads and writes.
        for (field in listOf(
            "rootDir", "imagesDir", "apiDir", "coverMapFile"
        )) {
            LiterateCache.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(LiterateCache, null)
        }
        LiterateCache.init(context)
        LiterateCache.onGateUnlocked()
        fun cacheFile(key: String): java.io.File {
            val md5 = java.security.MessageDigest.getInstance("MD5")
                .digest(key.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return java.io.File(
                context.cacheDir, "literate_cache/api/$md5.json"
            )
        }
        val day = 24L * 60 * 60 * 1000
        val old = System.currentTimeMillis() - 8 * day

        // Provider entry 8 days old: stale read evicts it.
        LiterateCache.putCachedApiResponse(
            "stale_provider_probe", "{\"data\":[]}"
        )
        assertTrue(cacheFile("stale_provider_probe").setLastModified(old))
        assertNull(
            LiterateCache.getValidatedApiResponse(
                "stale_provider_probe", allowExpired = true
            ) { true }
        )
        assertFalse(cacheFile("stale_provider_probe").exists())

        // Within the bound, a failed fetch still serves stale.
        LiterateCache.putCachedApiResponse(
            "stale_provider_probe", "{\"data\":[1]}"
        )
        val twoDays = System.currentTimeMillis() - 2 * day
        assertTrue(
            cacheFile("stale_provider_probe").setLastModified(twoDays)
        )
        assertEquals(
            "{\"data\":[1]}",
            LiterateCache.cachedApiResponse(
                "stale_provider_probe", { true }
            ) { null }
        )

        // Completed translation 8 days old: kept and served.
        LiterateCache.putCachedApiResponse(
            "tr_id_v6_probe", "terjemahan selesai"
        )
        assertTrue(cacheFile("tr_id_v6_probe").setLastModified(old))
        assertEquals(
            "terjemahan selesai",
            LiterateCache.getValidatedApiResponse(
                "tr_id_v6_probe", allowExpired = true
            ) { ProviderPayload.isText(it) }
        )
        assertEquals(
            LiterateCache.MAX_STALE_TRANSLATION_MS,
            LiterateCache.maxStaleMsFor("tr_id_v6_probe")
        )
        assertEquals(
            LiterateCache.MAX_STALE_MS,
            LiterateCache.maxStaleMsFor("stale_provider_probe")
        )
    }

    @Test
    fun `detail cache keys get the six hour ttl`() {
        val hour = 60L * 60 * 1000
        assertEquals(
            6 * hour,
            LiterateCache.apiTtlMsFor("keiyoushi_komiku_detail_ky_x")
        )
        assertEquals(
            6 * hour,
            LiterateCache.apiTtlMsFor("shinigami_detail_abc")
        )
        assertEquals(
            6 * hour,
            LiterateCache.apiTtlMsFor("sanka_bacakomik_detail_slug")
        )
        assertEquals(
            24 * hour,
            LiterateCache.apiTtlMsFor("keiyoushi_komiku_catalog")
        )
        // Chapter-list keys without "_detail_" share the TTL.
        for (key in listOf(
            "shinigami_ch_abc_1_",
            "mangadex_feed_v2_abc_0",
            "kiryuu_chapters_slug",
            "keiyoushi_webtoons_eps_123",
            "keiyoushi_wc_chapters_abc",
            "sakura_chapters_v3_1_p1_n20",
            "nf_chapters_slug_p1"
        )) {
            assertEquals(key, 6 * hour, LiterateCache.apiTtlMsFor(key))
        }
        // A 7h-old detail entry is past fresh; a catalog entry
        // of the same age is not.
        assertFalse(
            LiterateCache.apiCacheServable(
                7 * hour, false,
                LiterateCache.apiTtlMsFor("mangapill_detail_x")
            )
        )
        assertTrue(
            LiterateCache.apiCacheServable(
                7 * hour, false,
                LiterateCache.apiTtlMsFor("mangapill_search_x")
            )
        )
    }
}
