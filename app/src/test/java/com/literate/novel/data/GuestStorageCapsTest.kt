package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Local caps regression: progress past 50 and bookmarked meta
 * past 100 used to drop silently, making shelf items invisible.
 */
@RunWith(RobolectricTestRunner::class)
class GuestStorageCapsTest {

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(
            "literate_guest_storage_v1", Context.MODE_PRIVATE
        ).edit().clear().commit()
        // GuestStorage caches its prefs statically; another test
        // class may have bound it to a different sandbox. Rebind
        // to this context so the clear above is the one read.
        for (field in listOf("prefs", "appContext", "appFilesDir")) {
            GuestStorage.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(GuestStorage, null)
        }
        GuestStorage.init(context)
    }

    private fun entry(id: String, updatedAt: Long) =
        GuestStorage.ComicProgressEntry(
            comicId = id, title = "T-$id", coverUrl = "",
            currentChapter = 1, totalChapters = 10, path = "/$id",
            updatedAt = updatedAt
        )

    private fun meta(id: String) = ComicItem(
        id = id, title = "T-$id", type = ComicType.MANGA,
        path = "/$id", coverUrl = "", status = "Ongoing",
        genres = emptyList(), estimatedChapters = 10
    )

    @Test
    fun `progress cap keeps newest 500, sorted newest first`() {
        val entries = (1..600).map { entry("c$it", it.toLong()) }
        val capped = GuestStorage.cappedComicProgress(entries.shuffled())
        assertEquals(500, capped.size)
        assertEquals("c600", capped.first().comicId)
        assertEquals("c101", capped.last().comicId)
        assertTrue(
            capped.zipWithNext().all { (a, b) -> a.updatedAt > b.updatedAt }
        )
    }

    @Test
    fun `progress dedupe keeps newest copy per comic`() {
        val capped = GuestStorage.cappedComicProgress(
            listOf(entry("c1", 10), entry("c1", 99), entry("c2", 50))
        )
        assertEquals(listOf("c1", "c2"), capped.map { it.comicId })
        assertEquals(99L, capped.first().updatedAt)
    }

    @Test
    fun `meta cap keeps newest 1000 in order`() {
        val metas = (1..1100).map { meta("m$it") }.reversed()
        val capped = GuestStorage.cappedBookmarkedMetas(metas)
        assertEquals(1000, capped.size)
        assertEquals("m1100", capped.first().id)
        assertEquals("m101", capped.last().id)
    }

    @Test
    fun `stored progress survives past old cap of 50`() {
        GuestStorage.replaceAllComicProgress(
            (1..120).map { entry("c$it", it.toLong()) }
        )
        val loaded = GuestStorage.loadAllComicProgress()
        assertEquals(120, loaded.size)
        assertEquals("c120", loaded.first().comicId)
    }

    @Test
    fun `normal progress saves survive past old cap of 50`() {
        for (i in 1..120) {
            GuestStorage.saveComicProgressEntry(entry("c$i", i.toLong()))
        }
        var loaded = GuestStorage.loadAllComicProgress()
        assertEquals(120, loaded.size)
        assertEquals("c120", loaded.first().comicId)
        // Re-saving an existing comic updates it in place at the
        // front, without duplicating or dropping others.
        GuestStorage.saveComicProgressEntry(entry("c1", 999))
        loaded = GuestStorage.loadAllComicProgress()
        assertEquals(120, loaded.size)
        assertEquals("c1", loaded.first().comicId)
        assertEquals(999L, loaded.first().updatedAt)
    }

    @Test
    fun `bulk meta save merges in one write, incoming wins`() {
        GuestStorage.saveBookmarkedComicMeta(meta("old"))
        GuestStorage.saveBookmarkedComicMetas(
            (1..150).map { meta("m$it") }
        )
        val loaded = GuestStorage.loadBookmarkedComicMetas()
        assertEquals(151, loaded.size)
        assertEquals("m1", loaded.first().id)
        assertEquals("old", loaded.last().id)
    }

    @Test
    fun `stored meta survives past old cap of 100, newest first`() {
        for (i in 1..150) GuestStorage.saveBookmarkedComicMeta(meta("m$i"))
        val loaded = GuestStorage.loadBookmarkedComicMetas()
        assertEquals(150, loaded.size)
        assertEquals("m150", loaded.first().id)
        assertEquals("m1", loaded.last().id)
        // Re-saving an old meta moves it to the front, no duplicate.
        GuestStorage.saveBookmarkedComicMeta(meta("m1"))
        val again = GuestStorage.loadBookmarkedComicMetas()
        assertEquals(150, again.size)
        assertEquals("m1", again.first().id)
    }

    @Test
    fun `cap drop is announced, persisted, and dismissible`() {
        // Under the cap: no notice.
        GuestStorage.replaceAllComicProgress(
            (1..10).map { entry("c$it", it.toLong()) }
        )
        assertNull(GuestStorage.capDropNotice)

        // Past the cap: oldest dropped AND the user is told.
        GuestStorage.replaceAllComicProgress(
            (1..505).map { entry("c$it", it.toLong()) }
        )
        assertEquals(500, GuestStorage.loadAllComicProgress().size)
        val notice = GuestStorage.capDropNotice
        assertTrue(notice != null && notice.contains("5 progres"))

        // Meta cap announces too, without replacing the
        // still-undismissed progress warning.
        GuestStorage.saveBookmarkedComicMetas(
            (1..1003).map { meta("m$it") }
        )
        assertEquals(1000, GuestStorage.loadBookmarkedComicMetas().size)
        val both = GuestStorage.capDropNotice
        assertTrue(both?.contains("5 progres") == true)
        assertTrue(both?.contains("3 data komik") == true)

        // Restart: notice is read back from prefs.
        val context = ApplicationProvider
            .getApplicationContext<Context>()
        for (field in listOf("prefs", "appContext", "appFilesDir")) {
            GuestStorage.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(GuestStorage, null)
        }
        GuestStorage.init(context)
        assertTrue(
            GuestStorage.capDropNotice?.contains("5 progres") == true
        )

        // Dismissal also survives restart.
        GuestStorage.dismissCapDropNotice()
        for (field in listOf("prefs", "appContext", "appFilesDir")) {
            GuestStorage.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(GuestStorage, null)
        }
        GuestStorage.init(context)
        assertNull(GuestStorage.capDropNotice)

        // Account change clears a pending warning.
        GuestStorage.replaceAllComicProgress(
            (1..502).map { entry("x$it", it.toLong()) }
        )
        assertTrue(GuestStorage.capDropNotice != null)
        GuestStorage.clearAccountLocalData()
        assertNull(GuestStorage.capDropNotice)
    }
}
