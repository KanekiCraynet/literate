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
        LiterateCache.init(context)
        DownloadManager.init(context)
    }

    private fun cacheFiles(): List<File> =
        File(context.cacheDir, "literate_cache")
            .walkTopDown().filter { it.isFile }.toList()

    @Test
    fun `purge clears image and api cache files`() {
        LiterateCache.putCachedApiResponse("nhentai_detail_1", "{}")
        LiterateCache.putBitmap(
            "https://t1.nhentai.net/cover.jpg",
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        )
        // Disk image write is async; wait for both files to land.
        val deadline = System.currentTimeMillis() + 5_000
        while (cacheFiles().size < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        assertTrue(cacheFiles().isNotEmpty())
        assertEquals("{}", LiterateCache.getCachedApiResponse("nhentai_detail_1"))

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
        LiterateCache.putCachedApiResponse("nhentai_search_x", "{}")
        assertEquals("{}", LiterateCache.getCachedApiResponse("nhentai_search_x"))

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
    fun `adult download locked while gate locked, kept for unlock`() {
        DownloadManager.downloadedComicChapters["nh_123"] = setOf("nh_ch_123")
        DownloadManager.downloadedComicChapters["ky_a"] = setOf("ch-1")
        try {
            // Gate locked (no birth date): adult download invisible
            // and unservable, non-adult download untouched.
            assertFalse(
                DownloadManager.isComicChapterDownloaded("nh_123", "nh_ch_123")
            )
            assertNull(
                DownloadManager.getDownloadedComicPages("nh_123", "nh_ch_123")
            )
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

            // Unlock: the kept download is reported again.
            val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            c.add(Calendar.YEAR, -25)
            assertTrue(AgeGate.setBirthDate(c.timeInMillis))
            assertTrue(
                DownloadManager.isComicChapterDownloaded("nh_123", "nh_ch_123")
            )
        } finally {
            DownloadManager.downloadedComicChapters.remove("nh_123")
            DownloadManager.downloadedComicChapters.remove("ky_a")
        }
    }
}
