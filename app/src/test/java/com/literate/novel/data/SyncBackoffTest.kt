package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for adaptive sync polling (21 Dec 2026 review): the
 * old loop pulled every 2 seconds forever. The interval must grow while
 * idle/failing, stay capped, and snap back when data changes.
 */
class SyncBackoffTest {

    @Test
    fun `change resets to initial interval`() {
        assertEquals(
            SyncBackoff.INITIAL_MS,
            SyncBackoff.nextDelayMs(SyncBackoff.MAX_MS, changed = true, failed = false)
        )
        assertEquals(
            SyncBackoff.INITIAL_MS,
            SyncBackoff.nextDelayMs(SyncBackoff.MAX_MS, changed = true, failed = true)
        )
    }

    @Test
    fun `idle interval grows monotonically to the cap`() {
        var delay = SyncBackoff.INITIAL_MS
        repeat(60) {
            val next = SyncBackoff.nextDelayMs(delay, changed = false, failed = false)
            assertTrue(next >= delay)
            assertTrue(next <= SyncBackoff.MAX_MS)
            delay = next
        }
        assertEquals(SyncBackoff.MAX_MS, delay)
    }

    @Test
    fun `failures back off faster than idle and stay capped`() {
        val idle = SyncBackoff.nextDelayMs(SyncBackoff.INITIAL_MS, changed = false, failed = false)
        val failed = SyncBackoff.nextDelayMs(SyncBackoff.INITIAL_MS, changed = false, failed = true)
        assertTrue(failed > idle)
        assertEquals(
            SyncBackoff.MAX_MS,
            SyncBackoff.nextDelayMs(SyncBackoff.MAX_MS, changed = false, failed = true)
        )
    }

    @Test
    fun `one sync step succeeding does not hide another step failure`() {
        val tracker = SyncErrorTracker()
        tracker.recordError("Tarik koleksi cloud", "koleksi gagal")
        // Progress step succeeds: collections error must stand.
        assertEquals(
            "koleksi gagal", tracker.recordSuccess("Tarik progres cloud")
        )
        assertEquals("koleksi gagal", tracker.current())
        // Its own success clears it.
        assertEquals(null, tracker.recordSuccess("Tarik koleksi cloud"))
        // Delete collection fails, delete progress succeeds.
        tracker.recordError("collection:comic:x", "hapus koleksi gagal")
        assertEquals(
            "hapus koleksi gagal", tracker.recordSuccess("progress:comic:x")
        )
        assertEquals(null, tracker.clear())
        assertEquals(null, tracker.current())
    }

    @Test
    fun `interval never drops below initial`() {
        assertTrue(
            SyncBackoff.nextDelayMs(0L, changed = false, failed = false) >= SyncBackoff.INITIAL_MS
        )
        assertTrue(
            SyncBackoff.nextDelayMs(0L, changed = false, failed = true) >= SyncBackoff.INITIAL_MS
        )
    }

    // Greptile PR #84 round 2 P2: Profil retry only re-pulled, so
    // failed writes were never resent and their errors never cleared.
    @Test
    fun `retry resends failed writes and success drops them`() {
        val retries = FailedWriteRetries()
        val sent = mutableListOf<String>()
        retries.register("Sinkron profil") { sent.add("profil") }
        retries.register("progress:comic:x") { sent.add("progres") }
        // A newer push for the same key replaces the stale resend.
        retries.register("Sinkron profil") { sent.add("profil-baru") }
        // Success for one key drops only that resend.
        retries.recordSuccess("progress:comic:x")
        val actions = retries.takeAll()
        assertEquals(1, actions.size)
        actions.forEach { it() }
        assertEquals(listOf("profil-baru"), sent)
        // Taken actions do not run twice on the next retry press;
        // a resend that fails again re-registers itself.
        assertTrue(retries.takeAll().isEmpty())
    }

    @Test
    fun `one write under two keys resends once`() {
        val retries = FailedWriteRetries()
        var runs = 0
        val resend: () -> Unit = { runs++ }
        retries.register("collection:comic:x", resend)
        retries.register("progress:comic:x", resend)
        retries.takeAll().forEach { it() }
        assertEquals(1, runs)
    }

    // Greptile PR #84 round 2 P2: sync errors/retries are account
    // state; sign-out and account change clear both (clear()).
    @Test
    fun `clear drops all errors and retries`() {
        val tracker = SyncErrorTracker()
        tracker.recordError("Sinkron profil", "profil gagal")
        tracker.recordError("collection:comic:x", "koleksi gagal")
        assertEquals(null, tracker.clear())
        assertEquals(null, tracker.current())
        assertTrue(tracker.keys().isEmpty())

        val retries = FailedWriteRetries()
        retries.register("Sinkron profil") { }
        retries.clear()
        assertTrue(retries.keys().isEmpty())
        assertTrue(retries.takeAll().isEmpty())
    }
}
