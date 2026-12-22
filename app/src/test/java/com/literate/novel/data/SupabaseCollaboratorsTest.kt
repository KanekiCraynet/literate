package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the 22 Dec 2026 god-object split: the pure
 * helpers that moved out of SupabaseSync into SupabaseAuthClient
 * and SupabaseHttpClient must keep their exact behavior.
 */
class SupabaseAuthClientTest {

    @Test
    fun `email alias appends literate tag once`() {
        assertEquals(
            "user+literate@example.com",
            SupabaseAuthClient.toEmailAuthAlias(" User@Example.com ")
        )
        assertEquals(
            "user+literate@example.com",
            SupabaseAuthClient.toEmailAuthAlias("user+literate@example.com")
        )
        assertEquals("bukan-email", SupabaseAuthClient.toEmailAuthAlias("bukan-email"))
        assertEquals("@example.com", SupabaseAuthClient.toEmailAuthAlias("@example.com"))
    }

    @Test
    fun `cooldown remaining rounds up and formats minutes`() {
        assertEquals("1 detik", SupabaseAuthClient.formatCooldownRemaining(1L))
        assertEquals("59 detik", SupabaseAuthClient.formatCooldownRemaining(58_001L))
        assertEquals("1 menit", SupabaseAuthClient.formatCooldownRemaining(60_000L))
        assertEquals(
            "2 menit 5 detik",
            SupabaseAuthClient.formatCooldownRemaining(124_001L)
        )
    }
}

@RunWith(RobolectricTestRunner::class)
class SupabaseHttpClientTest {

    private fun client() = SupabaseHttpClient(
        baseUrl = "https://example.supabase.co",
        anonKey = "anon",
        isConfiguredProvider = { true },
        currentAccessToken = { "" },
        currentUserId = { "" },
        scope = CoroutineScope(Dispatchers.Unconfined),
        onSessionRevoked = {}
    )

    @Test
    fun `parse error message prefers error_description then msg then message`() {
        val http = client()
        assertEquals(
            "desc",
            http.parseErrorMessage(
                """{"error_description":"desc","msg":"m","message":"x"}"""
            )
        )
        assertEquals("m", http.parseErrorMessage("""{"msg":"m","message":"x"}"""))
        assertEquals("x", http.parseErrorMessage("""{"message":"x"}"""))
        assertNull(http.parseErrorMessage("""{"error_description":"","msg":""}"""))
        assertNull(http.parseErrorMessage("bukan json"))
        assertNull(http.parseErrorMessage(""))
    }
}
