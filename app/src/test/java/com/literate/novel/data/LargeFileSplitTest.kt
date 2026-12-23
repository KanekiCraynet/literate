package com.literate.novel.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Regression for the second large-file split (review 23 Dec 2026):
 * ComicDownloadStore out of DownloadManager and
 * GuestShelfProgressStore out of GuestStorage. Both are plain
 * classes; delegation must keep the adult age-gate lock, manifest
 * all-or-nothing rule, prefs keys, dirty generations, and mirror
 * queueing exactly as before.
 */
@RunWith(RobolectricTestRunner::class)
class LargeFileSplitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(
            "split_test_prefs", Context.MODE_PRIVATE
        ).edit().clear().commit()
        // isComicChapterDownloaded reads the global AgeGate, so
        // establish a locked gate instead of inheriting whatever
        // a previous test in this fork persisted.
        context.getSharedPreferences(
            "literate_age_gate", Context.MODE_PRIVATE
        ).edit().clear().commit()
        AgeGate.init(context)
        assertFalse(AgeGate.isAdult())
    }

    private fun comicStore(
        root: File?,
        downloaded: MutableMap<String, Set<String>> =
            mutableStateMapOf(),
        active: MutableMap<String, Boolean> = mutableStateMapOf()
    ) = ComicDownloadStore(
        downloadsRootProvider = { root },
        downloadedComicChapters =
            downloaded as androidx.compose.runtime.snapshots
                .SnapshotStateMap<String, Set<String>>,
        activeDownloads =
            active as androidx.compose.runtime.snapshots
                .SnapshotStateMap<String, Boolean>,
        exporter = DownloadExporter({ null }, { root }),
        safeKey = { it.replace(Regex("[^a-zA-Z0-9_-]"), "_") },
        comicWorkKey = { id, path -> "comic_${id}_$path" },
        enqueueWithPayload = { _, _ -> true }
    )

    @Test
    fun `adult comic stays locked while age gate is locked`() {
        val store = comicStore(tmp.root)
        assertTrue(store.adultDownloadLocked("nh_123", false))
        assertFalse(store.adultDownloadLocked("nh_123", true))
        assertFalse(store.adultDownloadLocked("ky_a", false))
        // Even a downloaded adult chapter is not reported/served
        // while locked (R15 gate is not bypassed by the split).
        val downloaded = mutableStateMapOf(
            "nh_123" to setOf("nh_ch_123")
        )
        val locked = comicStore(tmp.root, downloaded)
        assertFalse(
            locked.isComicChapterDownloaded("nh_123", "nh_ch_123")
        )
        assertNull(locked.getDownloadedComicPages("nh_123", "nh_ch_123"))
    }

    @Test
    fun `downloaded pages are all or nothing from the manifest`() {
        val root = tmp.root
        val dir = File(root, "comics/ky_a/ch-1").apply { mkdirs() }
        val png = java.io.ByteArrayOutputStream().also { out ->
            android.graphics.Bitmap.createBitmap(
                4, 4, android.graphics.Bitmap.Config.ARGB_8888
            ).compress(
                android.graphics.Bitmap.CompressFormat.PNG, 100, out
            )
        }.toByteArray()
        File(dir, "page_000.jpg").writeBytes(png)
        File(dir, "manifest.json")
            .writeText("""["page_000.jpg","page_001.jpg"]""")
        val store = comicStore(root)
        // page_001.jpg missing: never a shortened page list.
        assertNull(store.getDownloadedComicPages("ky_a", "ch-1"))
        File(dir, "page_001.jpg").writeBytes(png)
        val pages = store.getDownloadedComicPages("ky_a", "ch-1")
        assertEquals(2, pages?.size)
        assertTrue(pages!!.all { it.startsWith("file://") })
        assertEquals(
            DownloadManager.DownloadOutcome.PERMANENT_FAILURE,
            store.classifyPageFailure("HTTP 404")
        )
        assertEquals(
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE,
            store.classifyPageFailure("HTTP 500")
        )
    }

    @Test
    fun `shelf and progress durable saves write json dirty gen and mirror`() {
        val prefs = context.getSharedPreferences(
            "split_test_prefs", Context.MODE_PRIVATE
        )
        val shelfMirrors = mutableListOf<Triple<String, Int, Int>>()
        val progressMirrors = mutableListOf<Pair<Int, Int>>()
        val store = GuestShelfProgressStore(
            prefsProvider = { prefs },
            cacheLock = Any(),
            commitLock = Any(),
            roomScope = CoroutineScope(Dispatchers.Unconfined),
            roomMutex = Mutex(),
            mirrorBookshelves = { type, map, gen ->
                shelfMirrors += Triple(type, map.size, gen)
            },
            mirrorBookshelvesLocked = { _, _, _ -> },
            mirrorProgress = { map, gen ->
                progressMirrors += map.size to gen
            },
            mirrorProgressLocked = { _, _ -> }
        )
        store.saveBookshelves(
            mapOf("novel-1" to BookshelfType.CURRENTLY_READING),
            durable = true
        )
        assertEquals(
            mapOf("novel-1" to BookshelfType.CURRENTLY_READING),
            store.loadBookshelves()
        )
        assertTrue(
            prefs.getString("bookshelves_json", "")!!
                .contains("CURRENTLY_READING")
        )
        assertEquals(
            1L, prefs.getLong("room_bookshelves_dirty_gen_novel", 0L)
        )
        assertEquals(listOf(Triple("novel", 1, 1)), shelfMirrors)

        store.saveComicBookshelves(
            mapOf("ky_a" to BookshelfType.WANT_TO_READ),
            durable = true
        )
        assertEquals(
            mapOf("ky_a" to BookshelfType.WANT_TO_READ),
            store.loadComicBookshelves()
        )
        assertEquals(
            1L, prefs.getLong("room_bookshelves_dirty_gen_comic", 0L)
        )

        // Source chapter number stays the progress key/value.
        val progress = mapOf(
            "novel-1" to ReadingProgress(
                currentChapter = 12,
                totalChapters = 40,
                lastReadText = "Bab 12",
                updatedAtMs = 99L
            )
        )
        store.saveReadingProgress(progress, durable = true)
        assertEquals(progress, store.loadReadingProgress())
        assertEquals(1L, prefs.getLong("room_progress_dirty_gen", 0L))
        assertEquals(listOf(1 to 1), progressMirrors)
        // JSON fallback parses back when the cache is gone.
        store.progressCache = null
        assertEquals(progress, store.loadReadingProgress())
        store.novelShelfCache = null
        assertEquals(
            mapOf("novel-1" to BookshelfType.CURRENTLY_READING),
            store.loadBookshelves()
        )
    }
}
