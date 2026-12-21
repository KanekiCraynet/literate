package com.literate.novel.data

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Logout / gate lock must not leave adult caches behind, and
 * adult downloads are access-locked (not deleted) while locked.
 */
@RunWith(RobolectricTestRunner::class)
class AdultCachePurgeTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("literate_age_gate", Context.MODE_PRIVATE)
            .edit().clear().commit()
        AgeGate.init(context)
        // LiterateCache binds its dirs once per process; another
        // test class may have bound them to a different sandbox,
        // while cacheFiles() below reads this context's cacheDir.
        for (field in listOf(
            "rootDir", "imagesDir", "apiDir", "coverMapFile"
        )) {
            LiterateCache.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(LiterateCache, null)
        }
        LiterateCache.init(context)
        LiterateCache.onGateUnlocked()
        DownloadManager.init(context)
    }

    private fun cacheFiles(): List<File> =
        File(context.cacheDir, "literate_cache")
            .walkTopDown().filter { it.isFile }.toList()

    /** Re-put until present: a prior test's async purge may land late. */
    private fun putApiUntilPresent(key: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            LiterateCache.putCachedApiResponse(key, "{}")
            if (LiterateCache.getCachedApiResponse(key) == "{}") return
            Thread.sleep(50)
        }
        assertEquals("{}", LiterateCache.getCachedApiResponse(key))
    }

    @Test
    fun `purge clears image and api cache files`() {
        putApiUntilPresent("nhentai_detail_1")
        LiterateCache.putBitmap(
            "https://t1.nhentai.net/cover.jpg",
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        )

        LiterateCache.purgeForGateLockNow()

        assertNull(LiterateCache.getCachedApiResponse("nhentai_detail_1"))
        assertNull(
            LiterateCache.getBitmapFromRam("https://t1.nhentai.net/cover.jpg")
        )
        assertTrue(cacheFiles().isEmpty())
    }

    @Test
    fun `logout triggers cache purge`() {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.add(Calendar.YEAR, -25)
        assertTrue(AgeGate.setBirthDate(c.timeInMillis))
        putApiUntilPresent("nhentai_search_x")

        AgeGate.clearOnLogout()

        assertFalse(AgeGate.isAdult())
        val deadline = System.currentTimeMillis() + 5_000
        while (
            LiterateCache.getCachedApiResponse("nhentai_search_x") != null &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(50)
        }
        assertNull(LiterateCache.getCachedApiResponse("nhentai_search_x"))
    }

    @Test
    fun `adult writes after purge are blocked until unlock`() {
        putApiUntilPresent("nhentai_detail_2")
        LiterateCache.purgeForGateLockNow()
        // A request from the adult session finishing now must not
        // write its response/cover back into the purged cache.
        LiterateCache.putCachedApiResponse("nhentai_detail_2", "{}")
        LiterateCache.putCachedApiResponse("sanka_mangasusuku_detail_x", "{}")
        LiterateCache.putBitmap(
            "https://t1.nhentai.net/cover.jpg",
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        )
        assertNull(LiterateCache.getCachedApiResponse("nhentai_detail_2"))
        assertNull(
            LiterateCache.getCachedApiResponse("sanka_mangasusuku_detail_x")
        )
        assertNull(
            LiterateCache.getBitmapFromRam("https://t1.nhentai.net/cover.jpg")
        )
        // Non-adult writes still work while locked.
        LiterateCache.putCachedApiResponse("ky_catalog", "{}")
        assertEquals("{}", LiterateCache.getCachedApiResponse("ky_catalog"))
        // Unlocking resumes adult writes.
        LiterateCache.onGateUnlocked()
        putApiUntilPresent("nhentai_detail_2")
    }

    @Test
    fun `adult gate state overrides stale write block`() {
        // Turns-18-in-process case: block flag set, gate adult.
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.add(Calendar.YEAR, -25)
        assertTrue(AgeGate.setBirthDate(c.timeInMillis))
        LiterateCache.purgeForGateLockNow()
        LiterateCache.putCachedApiResponse("nhentai_detail_3", "{}")
        assertEquals(
            "{}", LiterateCache.getCachedApiResponse("nhentai_detail_3")
        )
    }

    @Test
    fun `adult export blocked per file even while unlocked`() {
        // A SAF copy sits outside the age gate, so adult pages
        // never export, locked or unlocked.
        assertTrue(
            DownloadManager.adultExportBlocked(
                "comics/nh_123/nh_ch_123/page_000.jpg"
            )
        )
        assertTrue(
            DownloadManager.adultExportBlocked(
                "comics/ms_x/ch-1/page_000.jpg"
            )
        )
        assertFalse(
            DownloadManager.adultExportBlocked(
                "comics/ky_a/ch-1/page_000.jpg"
            )
        )
        assertFalse(
            DownloadManager.adultExportBlocked(
                "novels/nf_a/ch_1.txt"
            )
        )
    }

    @Test
    fun `adult reads stop as soon as purge starts`() {
        putApiUntilPresent("nhentai_detail_readblock")
        val coverKey = "https://t1.nhentai.net/cover.jpg"
        LiterateCache.putBitmap(
            coverKey,
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        )
        LiterateCache.putCachedCoverUrl("nh_123", coverKey)
        // Seeded entries are readable before the purge, and the
        // bitmap reached disk (its write is async).
        assertEquals(
            "{}",
            LiterateCache.getCachedApiResponse(
                "nhentai_detail_readblock"
            )
        )
        assertTrue(LiterateCache.getBitmapFromRam(coverKey) != null)
        val deadline = System.currentTimeMillis() + 5_000
        var onDisk = false
        while (System.currentTimeMillis() < deadline) {
            // Fresh RAM eviction would hide a missing disk copy;
            // the file existing is what the guard must cover.
            onDisk = cacheFiles().size >= 2
            if (onDisk) break
            Thread.sleep(50)
        }
        assertTrue("seeded cache files on disk", onDisk)
        assertEquals(coverKey, LiterateCache.getCachedCoverUrl("nh_123"))

        // Hold the async deletion open: reads must already be
        // blocked while every file still exists.
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        LiterateCache.clearAllBarrierForTest = {
            entered.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        try {
            LiterateCache.purgeForGateLock()
            assertTrue(
                entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
            )
            assertTrue(cacheFiles().isNotEmpty())
            assertNull(
                LiterateCache.getCachedApiResponse(
                    "nhentai_detail_readblock"
                )
            )
            assertNull(LiterateCache.getBitmapFromRam(coverKey))
            assertNull(LiterateCache.getBitmapFromDisk(coverKey))
            assertNull(LiterateCache.getCachedCoverUrl("nh_123"))
        } finally {
            release.countDown()
            LiterateCache.clearAllBarrierForTest = null
        }
        LiterateCache.onGateUnlocked()
    }

    @Test
    fun `adult download locked while gate locked, kept for unlock`() {
        // Real downloaded chapter on disk: manifest + valid page.
        // downloadsRoot is set once per process and may point at
        // another test sandbox; pin it to this context.
        DownloadManager.javaClass.getDeclaredField("downloadsRoot")
            .apply { isAccessible = true }
            .set(
                DownloadManager,
                File(context.filesDir, "literate_downloads")
            )
        val chapterDir = File(
            context.filesDir,
            "literate_downloads/comics/nh_123/nh_ch_123"
        ).apply { mkdirs() }
        val png = java.io.ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        File(chapterDir, "page_000.jpg").writeBytes(png)
        File(chapterDir, "manifest.json").writeText("[\"page_000.jpg\"]")
        DownloadManager.downloadedComicChapters["nh_123"] = setOf("nh_ch_123")
        DownloadManager.downloadedComicChapters["ky_a"] = setOf("ch-1")
        try {
            // Gate locked (no birth date): adult download invisible
            // and unservable, non-adult download untouched, files
            // kept on disk.
            assertFalse(
                DownloadManager.isComicChapterDownloaded("nh_123", "nh_ch_123")
            )
            assertNull(
                DownloadManager.getDownloadedComicPages("nh_123", "nh_ch_123")
            )
            assertTrue(File(chapterDir, "page_000.jpg").isFile)
            assertTrue(
                DownloadManager.isComicChapterDownloaded("ky_a", "ch-1")
            )
            assertTrue(
                DownloadManager.adultDownloadLocked("ms_x", adultUnlocked = false)
            )
            assertFalse(
                DownloadManager.adultDownloadLocked("ms_x", adultUnlocked = true)
            )
            assertFalse(
                DownloadManager.adultDownloadLocked("ky_a", adultUnlocked = false)
            )

            // Unlock: the kept download is reported and served again.
            val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            c.add(Calendar.YEAR, -25)
            assertTrue(AgeGate.setBirthDate(c.timeInMillis))
            assertTrue(
                DownloadManager.isComicChapterDownloaded("nh_123", "nh_ch_123")
            )
            val pages =
                DownloadManager.getDownloadedComicPages("nh_123", "nh_ch_123")
            assertEquals(1, pages?.size)
            assertTrue(pages!!.first().endsWith("page_000.jpg"))
        } finally {
            DownloadManager.downloadedComicChapters.remove("nh_123")
            DownloadManager.downloadedComicChapters.remove("ky_a")
            chapterDir.deleteRecursively()
        }
    }
}
