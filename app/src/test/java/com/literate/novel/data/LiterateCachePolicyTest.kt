package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/**
 * Cache policy guards: TTL classes, the stale-if-error bound, and
 * the adult-key classification the age-gate purge relies on. A
 * regression here either hides new chapters for a day, serves a
 * dead provider forever, or leaks adult cache entries past a
 * gate lock.
 */
@RunWith(RobolectricTestRunner::class)
class LiterateCachePolicyTest {

    @Test
    fun `detail and chapter-list keys refresh on the detail TTL`() {
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("keiyoushi_komiku_detail_123")
        )
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("shinigami_ch_456")
        )
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("mangadex_feed_789")
        )
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor("nf_chapters_42")
        )
    }

    @Test
    fun `catalog keys keep the 24h TTL`() {
        assertEquals(
            LiterateCache.API_TTL_MS,
            LiterateCache.apiTtlMsFor("syo_pop_1_10")
        )
        assertEquals(
            LiterateCache.API_TTL_MS,
            LiterateCache.apiTtlMsFor("nhentai_popular_1")
        )
    }

    @Test
    fun `translations get the long stale bound, provider data does not`() {
        assertEquals(
            LiterateCache.MAX_STALE_TRANSLATION_MS,
            LiterateCache.maxStaleMsFor("tr_id_abc123")
        )
        assertEquals(
            LiterateCache.MAX_STALE_MS,
            LiterateCache.maxStaleMsFor("syo_pop_1_10")
        )
    }

    @Test
    fun `fresh entries are servable, expired need explicit allowance`() {
        val ttl = LiterateCache.API_TTL_MS
        assertTrue(LiterateCache.apiCacheServable(0L, allowExpired = false))
        assertTrue(LiterateCache.apiCacheServable(ttl, allowExpired = false))
        assertFalse(
            LiterateCache.apiCacheServable(ttl + 1, allowExpired = false)
        )
    }

    @Test
    fun `stale fallback stops at the max-stale bound`() {
        val maxStale = LiterateCache.MAX_STALE_MS
        assertTrue(
            LiterateCache.apiCacheServable(maxStale, allowExpired = true)
        )
        assertFalse(
            LiterateCache.apiCacheServable(maxStale + 1, allowExpired = true)
        )
    }

    @Test
    fun `negative age from a clock rollback counts as fresh`() {
        assertTrue(
            LiterateCache.apiCacheServable(-60_000L, allowExpired = false)
        )
    }

    @Test
    fun `adult api keys are exactly the gated providers`() {
        assertTrue(LiterateCache.isAdultApiCacheKey("nhentai_detail_1"))
        assertTrue(
            LiterateCache.isAdultApiCacheKey("sanka_mangasusuku_detail_1")
        )
        assertFalse(LiterateCache.isAdultApiCacheKey("sanka_komiku_detail_1"))
        assertFalse(LiterateCache.isAdultApiCacheKey("syo_pop_1_10"))
        // Prefix match only: a title slug containing the word must
        // not purge or block a non-adult entry.
        assertFalse(LiterateCache.isAdultApiCacheKey("komiku_nhentai_parody"))
    }

    @Test
    fun `adult image keys match gated hosts anywhere in the url`() {
        assertTrue(
            LiterateCache.isAdultImageKey("https://t.nhentai.net/galleries/1/cover.jpg")
        )
        assertTrue(
            LiterateCache.isAdultImageKey("https://cdn.example/mangasusuku/cover.jpg")
        )
        assertFalse(
            LiterateCache.isAdultImageKey("https://cdn.example/komiku/cover.jpg")
        )
    }

    @Test
    fun `sha256Hex matches the known vector and separates inputs`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            LiterateCache.sha256Hex("abc")
        )
        assertEquals(64, LiterateCache.sha256Hex("").length)
        assertTrue(
            LiterateCache.sha256Hex("a") != LiterateCache.sha256Hex("b")
        )
    }

    @Test
    fun `atomic write creates parents, overwrites, leaves no temp file`() {
        val dir = Files.createTempDirectory("literate-cache-test").toFile()
        try {
            val target = File(dir, "nested/entry.json")
            assertTrue(LiterateCache.writeTextAtomically(target, "first"))
            assertEquals("first", target.readText())
            assertTrue(LiterateCache.writeTextAtomically(target, "second"))
            assertEquals("second", target.readText())
            val leftovers = dir.walkTopDown()
                .filter { it.name.contains(".tmp-") }
                .toList()
            assertTrue("temp files left behind: $leftovers", leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun initFresh(): Context {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        // Robolectric reuses one sandbox for same-config test
        // classes, so another class may have initialised the
        // singleton with its own context; init() then no-ops and
        // checks run against that stale context's dirs. Reset
        // the two fields init() gates on, then init fresh.
        for (field in listOf("appContext", "rootDir")) {
            LiterateCache::class.java.getDeclaredField(field).apply {
                isAccessible = true
                set(LiterateCache, null)
            }
        }
        LiterateCache.init(ctx)
        return ctx
    }

    @Test
    fun `api cache roundtrip and removal`() {
        initFresh()
        val key = "policy_test_roundtrip"
        LiterateCache.removeCachedApiResponse(key)
        assertEquals(null, LiterateCache.getCachedApiResponse(key))
        LiterateCache.putCachedApiResponse(key, """{"ok":true}""")
        assertEquals(
            """{"ok":true}""",
            LiterateCache.getCachedApiResponse(key)
        )
        LiterateCache.removeCachedApiResponse(key)
        assertEquals(null, LiterateCache.getCachedApiResponse(key))
    }

    @Test
    fun `validated cache refuses to store or serve poisoned entries`() {
        initFresh()
        val key = "policy_test_validated"
        val valid: (String) -> Boolean = { it.contains("\"ncode\"") }
        LiterateCache.removeCachedApiResponse(key)
        assertFalse(
            LiterateCache.putValidatedApiResponse(key, "<html>err</html>", valid)
        )
        assertEquals(null, LiterateCache.getCachedApiResponse(key))
        assertTrue(
            LiterateCache.putValidatedApiResponse(
                key, """[{"ncode":"n1"}]""", valid
            )
        )
        assertEquals(
            """[{"ncode":"n1"}]""",
            LiterateCache.getValidatedApiResponse(key, validate = valid)
        )
        // A validator that now rejects the stored shape evicts it
        // instead of serving it via the stale fallback forever.
        assertEquals(
            null,
            LiterateCache.getValidatedApiResponse(
                key, allowExpired = true
            ) { false }
        )
        assertEquals(null, LiterateCache.getCachedApiResponse(key))
    }

    @Test
    fun `cachedApiResponse fetches once then serves fresh cache`() {
        initFresh()
        val key = "policy_test_fetch_once"
        LiterateCache.removeCachedApiResponse(key)
        var fetches = 0
        val fetch = { fetches++; """{"n":$fetches}""" }
        assertEquals(
            """{"n":1}""",
            LiterateCache.cachedApiResponse(key, { true }, fetch)
        )
        assertEquals(
            """{"n":1}""",
            LiterateCache.cachedApiResponse(key, { true }, fetch)
        )
        assertEquals(1, fetches)
        LiterateCache.removeCachedApiResponse(key)
    }

    @Test
    fun `cachedApiResponse never caches or returns invalid fetch`() {
        initFresh()
        val key = "policy_test_invalid_fetch"
        LiterateCache.removeCachedApiResponse(key)
        assertEquals(
            null,
            LiterateCache.cachedApiResponse(key, { false }) { "garbage" }
        )
        assertEquals(null, LiterateCache.getCachedApiResponse(key))
        assertEquals(
            null,
            LiterateCache.cachedApiResponse(key, { true }) { null }
        )
    }

    @Test
    fun `formatted cache size carries a unit`() {
        initFresh()
        val formatted = LiterateCache.getFormattedCacheSize()
        assertTrue(
            formatted,
            formatted.endsWith(" B") || formatted.endsWith(" KB") ||
                formatted.endsWith(" MB")
        )
        assertTrue(LiterateCache.getTotalDiskCacheBytes() >= 0L)
    }

    @Test
    fun `safe local media file stays inside app dirs`() {
        val ctx = initFresh()
        assertTrue(
            LiterateCache.isSafeLocalMediaFile(File(ctx.filesDir, "cover.jpg"))
        )
        assertTrue(
            LiterateCache.isSafeLocalMediaFile(File(ctx.cacheDir, "cover.jpg"))
        )
        assertFalse(
            LiterateCache.isSafeLocalMediaFile(File("/etc/passwd"))
        )
        // Traversal out of filesDir must not pass the prefix check.
        assertFalse(
            LiterateCache.isSafeLocalMediaFile(
                File(ctx.filesDir, "../outside.jpg")
            )
        )
        // A sibling dir sharing the filesDir name prefix is outside.
        assertFalse(
            LiterateCache.isSafeLocalMediaFile(
                File(ctx.filesDir.path + "_evil", "cover.jpg")
            )
        )
    }
}
