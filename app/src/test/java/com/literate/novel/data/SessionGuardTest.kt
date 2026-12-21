package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the 22 Dec 2026 auto-logout report: the
 * account logged itself out after an app update and after a night
 * idle, claiming a login on another device. Own session must
 * survive update, idle and transient failures; only a foreign
 * session id that persists, or a definitively revoked refresh
 * token, may end the session.
 */
class SessionGuardTest {

    @Test
    fun `own session survives update and idle restart`() {
        // Fresh guard instance = process restart after update/idle;
        // persisted local id still equals the cloud id.
        val guard = SessionGuard()
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-a", "session-a", nowMs = 1_000_000L)
        )
    }

    @Test
    fun `lost local id adopts cloud id instead of kicking`() {
        val guard = SessionGuard()
        assertEquals(
            SessionGuard.Decision.ADOPT_CLOUD,
            guard.observe("session-a", "", nowMs = 0L)
        )
    }

    @Test
    fun `parallel duplicate mismatch checks do not kick`() {
        val guard = SessionGuard()
        // Foreground return fires poll + immediate refresh together;
        // both observe the same transient mismatch.
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-b", "session-a", nowMs = 10_000L)
        )
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-b", "session-a", nowMs = 10_500L)
        )
        // Claim race resolves: cloud becomes ours again.
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-a", "session-a", nowMs = 20_000L)
        )
    }

    @Test
    fun `changing foreign id resets the confirmation window`() {
        val guard = SessionGuard()
        guard.observe("session-b", "session-a", nowMs = 0L)
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-c", "session-a", nowMs = 120_000L)
        )
    }

    @Test
    fun `persistent foreign session kicks after confirm window`() {
        val guard = SessionGuard()
        assertEquals(
            SessionGuard.Decision.KEEP,
            guard.observe("session-b", "session-a", nowMs = 0L)
        )
        assertEquals(
            SessionGuard.Decision.KICK,
            guard.observe(
                "session-b", "session-a",
                nowMs = SessionGuard.CONFIRM_MS
            )
        )
    }

    @Test
    fun `transient refresh failures keep the session`() {
        assertFalse(refreshFailureIsRevoked(0, ""))
        assertFalse(refreshFailureIsRevoked(403, "blocked"))
        assertFalse(refreshFailureIsRevoked(429, "rate limit"))
        assertFalse(refreshFailureIsRevoked(500, "server error"))
        assertFalse(refreshFailureIsRevoked(400, "validation failed"))
    }

    @Test
    fun `revoked refresh token ends the session`() {
        assertTrue(
            refreshFailureIsRevoked(
                400, """{"error":"invalid_grant","error_description":"Invalid Refresh Token: Refresh Token Not Found"}"""
            )
        )
        assertTrue(
            refreshFailureIsRevoked(401, """{"code":"session_not_found"}""")
        )
    }
}
