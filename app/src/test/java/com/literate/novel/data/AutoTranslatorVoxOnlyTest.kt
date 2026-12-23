package com.literate.novel.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * VoxNexus-only translation (order 24 Dec 2026): no fallback
 * engine exists, so a missing model or a failed engine returns
 * the original text with an explicit status, never caches it,
 * and never touches a network path (the core has none; the
 * engine seam is not even called when the model is absent).
 * Robolectric for a real org.json in the bio test.
 */
@RunWith(RobolectricTestRunner::class)
class AutoTranslatorVoxOnlyTest {

    @Test
    fun `model absent gives clear status and no engine call`() =
        runBlocking {
            var engineCalls = 0
            val puts = mutableListOf<Pair<String, String>>()
            val out = AutoTranslator.translateCore(
                text = "She closed the book.",
                cacheKey = "novel_ch1",
                availability = {
                    AutoTranslator.Status.MODEL_MISSING
                },
                engine = { _, _, _ ->
                    engineCalls++
                    "Dia menutup buku."
                },
                cacheGet = { null },
                cachePut = { k, v -> puts += k to v },
            )
            assertEquals(0, engineCalls)
            assertTrue(puts.isEmpty())
            assertFalse(out.complete)
            assertEquals(
                AutoTranslator.Status.MODEL_MISSING, out.status
            )
            assertEquals("She closed the book.", out.text)
            assertNotNull(out.notice)
            assertTrue(out.notice!!.contains("VoxNexus"))
            assertTrue(out.notice!!.contains("Informasi Akun"))
        }

    @Test
    fun `unsupported device gives clear status`() = runBlocking {
        val out = AutoTranslator.translateCore(
            text = "彼女は本を閉じた。",
            availability = {
                AutoTranslator.Status.UNSUPPORTED
            },
            engine = { _, _, _ -> error("must not run") },
            cacheGet = { null },
            cachePut = { _, _ -> error("must not cache") },
        )
        assertFalse(out.complete)
        assertEquals(
            AutoTranslator.Status.UNSUPPORTED, out.status
        )
        assertTrue(out.notice!!.contains("Android 9"))
    }

    @Test
    fun `engine failure is not cached`() = runBlocking {
        val puts = mutableListOf<Pair<String, String>>()
        for (engineOut in listOf<String?>(null, "", "  ")) {
            val out = AutoTranslator.translateCore(
                text = "She closed the book.",
                cacheKey = "novel_ch1",
                availability = { null },
                engine = { _, _, _ -> engineOut },
                cacheGet = { null },
                cachePut = { k, v -> puts += k to v },
            )
            assertFalse(out.complete)
            assertEquals(
                AutoTranslator.Status.FAILED, out.status
            )
            assertEquals("She closed the book.", out.text)
            assertNotNull(out.notice)
        }
        // Engine echoing the source is a failure too.
        val echo = AutoTranslator.translateCore(
            text = "She closed the book.",
            cacheKey = "novel_ch1",
            availability = { null },
            engine = { text, _, _ -> text },
            cacheGet = { null },
            cachePut = { k, v -> puts += k to v },
        )
        assertFalse(echo.complete)
        assertTrue(puts.isEmpty())
    }

    @Test
    fun `success caches only under the vox key`() = runBlocking {
        val puts = mutableListOf<Pair<String, String>>()
        val gets = mutableListOf<String>()
        val out = AutoTranslator.translateCore(
            text = "She closed the book.",
            cacheKey = "novel_ch1",
            availability = { null },
            engine = { _, lang, _ ->
                assertEquals("en", lang)
                "Dia menutup buku."
            },
            cacheGet = { k -> gets += k; null },
            cachePut = { k, v -> puts += k to v },
        )
        assertTrue(out.complete)
        assertEquals(
            AutoTranslator.Status.TRANSLATED, out.status
        )
        assertNull(out.notice)
        assertEquals(1, puts.size)
        assertTrue(
            puts[0].first.startsWith("tr_id_v7_vox_novel_ch1_")
        )
        assertTrue(gets.all { "_std_" !in it })
        assertTrue(puts.all { "_std_" !in it.first })
    }

    @Test
    fun `bio literal null sanitizes to empty`() {
        // The exact source: Supabase JSON null through optString.
        val obj = JSONObject("""{"bio":null}""")
        assertEquals("null", obj.optString("bio", ""))
        assertEquals("", cleanBio(obj.optString("bio", "")))
        assertEquals("", cleanBio("null"))
        assertEquals("", cleanBio(" NULL "))
        assertEquals("", cleanBio(""))
        assertEquals("", cleanBio("   "))
        assertEquals("", cleanBio(null))
        assertEquals("", cleanBio("No bio yet"))
        assertEquals(
            "Pembaca novel", cleanBio("  Pembaca novel  ")
        )
        assertEquals(
            "nulla dies sine linea",
            cleanBio("nulla dies sine linea")
        )
    }
}
