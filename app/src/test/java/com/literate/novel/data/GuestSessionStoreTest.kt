package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-logic regression for the session/account chunk extracted
 * from GuestStorage into GuestSessionStore: handle normalization
 * and email cooldown math must stay byte-identical.
 */
class GuestSessionStoreTest {

    @Test
    fun normalizeLocalHandleStripsPrefixTrimsAndLowercases() {
        assertEquals("@dzakri", normalizeLocalHandle("  @Dzakri "))
        assertEquals("@dzakri", normalizeLocalHandle("Dzakri"))
        assertEquals("@", normalizeLocalHandle(" @ "))
        // Only one leading "@" is stripped, as before extraction.
        assertEquals("@@a@b", normalizeLocalHandle("@@a@b"))
    }

    @Test
    fun emailCooldownIsZeroWhenNeverSentOrElapsed() {
        assertEquals(0L, emailCooldownRemainingMs(0L, 10_000L))
        assertEquals(0L, emailCooldownRemainingMs(-5L, 10_000L))
        val sent = 1_000_000L
        assertEquals(
            0L,
            emailCooldownRemainingMs(sent, sent + 3_600_000L)
        )
        assertEquals(
            0L,
            emailCooldownRemainingMs(sent, sent + 7_200_000L)
        )
    }

    @Test
    fun emailCooldownCountsDownFromOneHour() {
        val sent = 1_000_000L
        assertEquals(3_600_000L, emailCooldownRemainingMs(sent, sent))
        assertEquals(
            1_800_000L,
            emailCooldownRemainingMs(sent, sent + 1_800_000L)
        )
    }
}
