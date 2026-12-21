package com.literate.novel.data

import org.junit.Assert.assertFalse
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
}
