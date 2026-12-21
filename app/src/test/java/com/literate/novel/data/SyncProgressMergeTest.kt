package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the 21 Dec 2026 review finding: a cloud pull
 * replaced local reading progress wholesale (entries stamped with
 * now() on arrival) and progress pushes had no anti-poll pause, so
 * reading done while a push was in flight on a slow network was
 * overwritten by the next poll. Merge is now per item on the
 * client stamp (reading_progress.last_read_at), with pending
 * local writes/deletes protected until they land.
 */
class SyncProgressMergeTest {

    private fun prog(chapter: Int, updatedAtMs: Long) =
        ReadingProgress(chapter, 100, "Chapter $chapter/100", updatedAtMs)

    @Test
    fun `newer local progress survives a pull`() {
        val merged = mergeNovelProgress(
            local = mapOf("a" to prog(10, 2_000L)),
            cloud = mapOf("a" to prog(3, 1_000L)),
            pendingPushIds = emptySet(),
            pendingDeleteIds = emptySet()
        )
        assertEquals(10, merged.getValue("a").currentChapter)
    }

    @Test
    fun `newer cloud progress applies per item only`() {
        val merged = mergeNovelProgress(
            local = mapOf("a" to prog(10, 2_000L), "b" to prog(5, 500L)),
            cloud = mapOf("a" to prog(3, 1_000L), "b" to prog(7, 900L)),
            pendingPushIds = emptySet(),
            pendingDeleteIds = emptySet()
        )
        // a: local newer, kept. b: cloud newer, applied. Neither
        // item's outcome drags the other with it (no wholesale).
        assertEquals(10, merged.getValue("a").currentChapter)
        assertEquals(7, merged.getValue("b").currentChapter)
    }

    @Test
    fun `local-only and cloud-only rows both survive`() {
        val merged = mergeNovelProgress(
            local = mapOf("guest-only" to prog(4, 100L)),
            cloud = mapOf("cloud-only" to prog(9, 100L)),
            pendingPushIds = emptySet(),
            pendingDeleteIds = emptySet()
        )
        assertEquals(setOf("guest-only", "cloud-only"), merged.keys)
    }

    @Test
    fun `pending local push is never overwritten even by newer cloud stamp`() {
        // Push debounced/in flight: the cloud row is pre-push state
        // (or another device's), local reading must not vanish.
        val merged = mergeNovelProgress(
            local = mapOf("a" to prog(10, 1_000L)),
            cloud = mapOf("a" to prog(3, 9_999L)),
            pendingPushIds = setOf("a"),
            pendingDeleteIds = emptySet()
        )
        assertEquals(10, merged.getValue("a").currentChapter)
    }

    @Test
    fun `pending delete is not resurrected by a pull`() {
        val merged = mergeNovelProgress(
            local = emptyMap(),
            cloud = mapOf("a" to prog(3, 9_999L), "b" to prog(1, 9_999L)),
            pendingPushIds = emptySet(),
            pendingDeleteIds = setOf("a")
        )
        assertEquals(setOf("b"), merged.keys)
    }

    @Test
    fun `tie is our own push echoed back, cloud wins`() {
        assertTrue(cloudProgressWins(1_000L, 1_000L, localWritePending = false))
        assertFalse(cloudProgressWins(1_000L, 999L, localWritePending = false))
        assertTrue(cloudProgressWins(999L, 1_000L, localWritePending = false))
    }

    @Test
    fun `unstamped rows never beat stamped local progress`() {
        assertFalse(cloudProgressWins(1_000L, 0L, localWritePending = false))
        // Legacy local row without a stamp yields to the cloud.
        assertTrue(cloudProgressWins(0L, 1_000L, localWritePending = false))
        assertTrue(cloudProgressWins(0L, 0L, localWritePending = false))
        assertFalse(cloudProgressWins(0L, 1_000L, localWritePending = true))
    }

    @Test
    fun `cloud timestamps parse postgrest shapes and round trip`() {
        val ms = 1_767_225_600_123L // 2026-01-01T00:00:00.123Z
        assertEquals(ms, parseCloudTimestampMs(formatCloudTimestampMs(ms)))
        assertEquals(ms, parseCloudTimestampMs("2026-01-01T00:00:00.123456+00:00"))
        assertEquals(ms, parseCloudTimestampMs("2026-01-01T07:00:00.123+07:00"))
        assertEquals(ms - 123L, parseCloudTimestampMs("2026-01-01T00:00:00Z"))
        assertEquals(ms - 123L, parseCloudTimestampMs("2026-01-01 00:00:00+00:00"))
        assertEquals(0L, parseCloudTimestampMs(null))
        assertEquals(0L, parseCloudTimestampMs(""))
        assertEquals(0L, parseCloudTimestampMs("null"))
        assertEquals(0L, parseCloudTimestampMs("bukan-tanggal"))
    }

    @Test
    fun `pending marker clearing is generation scoped`() {
        val pending = PendingProgressWrites()
        pending.mark("progress:comic:a", generation = 1L, deleted = false)
        pending.mark("progress:comic:b", generation = 2L, deleted = true)
        pending.mark("progress:novel:a", generation = 3L, deleted = false)
        assertEquals(setOf("a"), pending.idsFor("comic", deleted = false))
        assertEquals(setOf("b"), pending.idsFor("comic", deleted = true))
        assertEquals(setOf("a"), pending.idsFor("novel", deleted = false))
        // A newer write replaces the marker; the superseded write
        // finishing late must not clear it.
        pending.mark("progress:comic:a", generation = 4L, deleted = false)
        assertFalse(pending.clearIfCurrent("progress:comic:a", generation = 1L))
        assertEquals(setOf("a"), pending.idsFor("comic", deleted = false))
        assertTrue(pending.clearIfCurrent("progress:comic:a", generation = 4L))
        assertTrue(pending.idsFor("comic", deleted = false).isEmpty())
        pending.clear()
        assertTrue(pending.idsFor("comic", deleted = true).isEmpty())
    }

    @Test
    fun `ids containing colons survive the pending key`() {
        val pending = PendingProgressWrites()
        pending.mark("progress:comic:sg_abc:def", generation = 1L, deleted = false)
        assertEquals(setOf("sg_abc:def"), pending.idsFor("comic", deleted = false))
    }
}
