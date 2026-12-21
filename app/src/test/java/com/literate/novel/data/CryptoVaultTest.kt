package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the fail-closed local vault (21 Dec 2026 review):
 * a stored value without the ciphertext prefix is legacy plaintext and
 * must never come back as a trusted secret (session token, PKCE
 * verifier, OAuth state, cloud key).
 */
@RunWith(RobolectricTestRunner::class)
class CryptoVaultTest {

    @Test
    fun `plaintext token is rejected, not returned`() {
        assertEquals("", CryptoVault.decryptLocal("eyJhbGciOiJIUzI1NiJ9.plaintext.token"))
        assertEquals("", CryptoVault.decryptLocal("refresh-token-plaintext"))
        assertEquals("", CryptoVault.decryptLocal("user@example.com"))
    }

    @Test
    fun `empty stays empty`() {
        assertEquals("", CryptoVault.decryptLocal(""))
        assertEquals("", CryptoVault.encryptLocal(""))
    }

    @Test
    fun `corrupt ciphertext is absent, not plaintext`() {
        assertEquals("", CryptoVault.decryptLocal("loc:v1:not-base64!!!"))
        assertEquals("", CryptoVault.decryptLocal("loc:v1:"))
    }

    @Test
    fun `encrypt never returns the plaintext`() {
        // Under Robolectric there is no AndroidKeyStore, so encryption
        // fails closed to ""; on a device it returns loc:v1: ciphertext.
        // Either way the secret itself must never be what gets stored.
        val stored = CryptoVault.encryptLocal("super-secret-token")
        assertTrue(stored.isEmpty() || CryptoVault.isLocalCiphertext(stored))
        assertFalse(stored.contains("super-secret-token"))
        if (stored.isNotEmpty()) {
            assertEquals("super-secret-token", CryptoVault.decryptLocal(stored))
        }
    }

    @Test
    fun `ciphertext predicate only matches the local prefix`() {
        assertTrue(CryptoVault.isLocalCiphertext("loc:v1:AAAA"))
        assertFalse(CryptoVault.isLocalCiphertext("enc:v1:AAAA"))
        assertFalse(CryptoVault.isLocalCiphertext("loc:v2:AAAA"))
        assertFalse(CryptoVault.isLocalCiphertext(""))
    }
}
