package com.literate.novel.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.literate.novel.data.db.LiterateDatabase
import com.literate.novel.data.db.ReadingProgressEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression: Room progress/bookshelves were write-only — reads always
 * came from the legacy JSON blob, progress deletions never mirrored
 * (upsert-only), and every novel row was labeled itemType "comic"
 * because novel ids carry no "novel" prefix.
 */
@RunWith(RobolectricTestRunner::class)
class GuestStorageRoomReadSourceTest {
    private fun db() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        LiterateDatabase::class.java
    ).allowMainThreadQueries().build()

    @Test
    fun `progress mirror replaces full state including removals and clear`() = runBlocking {
        val dao = db().readingProgressDao()
        GuestStorage.mirrorProgressToRoom(
            dao,
            mapOf(
                "nf_overlord-wn" to ReadingProgress(3, 10, "Bab 3"),
                "syo_n1234ab" to ReadingProgress(1, 5, "Bab 1")
            )
        )
        // nf_overlord-wn removed: the old upsert-only mirror kept it.
        GuestStorage.mirrorProgressToRoom(
            dao,
            mapOf("syo_n1234ab" to ReadingProgress(2, 5, "Bab 2"))
        )
        val rows = dao.getAll()
        assertEquals(1, rows.size)
        assertEquals("syo_n1234ab", rows[0].itemId)
        assertEquals(2, rows[0].currentChapter)
        GuestStorage.mirrorProgressToRoom(dao, emptyMap())
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun `progress rows are labeled novel for real novel id shapes`() = runBlocking {
        val dao = db().readingProgressDao()
        // Pre-fix rows: mislabeled "comic" by the startsWith("novel")
        // heuristic. A full-state mirror must repair the label.
        dao.upsert(ReadingProgressEntity("nf_overlord-wn", "comic", 3, 10, "Bab 3", 1L))
        GuestStorage.mirrorProgressToRoom(
            dao,
            mapOf(
                "nf_overlord-wn" to ReadingProgress(3, 10, "Bab 3"),
                "cm_knightsmagic" to ReadingProgress(1, 9, "Bab 1"),
                "reverend" to ReadingProgress(7, 100, "Bab 7")
            )
        )
        assertEquals(
            setOf("novel"),
            dao.getAll().map { it.itemType }.toSet()
        )
    }

    @Test
    fun `reconcile trusts json for legacy and dirty, room otherwise`() {
        val room = mapOf("a" to 1, "deleted-in-json" to 2)
        val json = mapOf("a" to 3)
        // Legacy/dirty: JSON wins wholesale, so a row deleted from JSON
        // (never mirrored by the old upsert-only writer) stays deleted.
        assertEquals(json, GuestStorage.reconcileRoomState(room, json, jsonWins = true))
        // Steady state: Room is the read source.
        assertEquals(room, GuestStorage.reconcileRoomState(room, json, jsonWins = false))
        // Room lost/empty but JSON remains: JSON fallback migrates back.
        assertEquals(
            json,
            GuestStorage.reconcileRoomState(emptyMap(), json, jsonWins = false)
        )
        assertEquals(
            emptyMap<String, Int>(),
            GuestStorage.reconcileRoomState<Int>(emptyMap(), emptyMap(), jsonWins = false)
        )
    }

    // Greptile PR #94 P1: the old mirror stamped every novel with
    // the time of any full-map save; treating those as read times
    // after upgrade let stale progress beat newer cloud rows.
    @Test
    fun `pre-upgrade room stamps are treated as unknown once`() {
        val room = mapOf(
            "a" to ReadingProgress(3, 10, "Bab 3", updatedAtMs = 999_999L),
            "b" to ReadingProgress(1, 5, "Bab 1", updatedAtMs = 888_888L)
        )
        val sanitized = GuestStorage.sanitizeLegacyRoomStamps(room, stampsTrusted = false)
        assertEquals(0L, sanitized.getValue("a").updatedAtMs)
        assertEquals(0L, sanitized.getValue("b").updatedAtMs)
        assertEquals(3, sanitized.getValue("a").currentChapter)
        // Once the one-time flag is set, stamps are real read times.
        assertEquals(room, GuestStorage.sanitizeLegacyRoomStamps(room, stampsTrusted = true))
    }
}
