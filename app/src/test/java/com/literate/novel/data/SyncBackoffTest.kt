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
    fun `interval never drops below initial`() {
        assertTrue(
            SyncBackoff.nextDelayMs(0L, changed = false, failed = false) >= SyncBackoff.INITIAL_MS
        )
        assertTrue(
            SyncBackoff.nextDelayMs(0L, changed = false, failed = true) >= SyncBackoff.INITIAL_MS
        )
    }
}
