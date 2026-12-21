package com.literate.novel.data

import android.security.keystore.KeyPermanentlyInvalidatedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException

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

    @Test
    fun `only proven permanent invalidation allows key regeneration`() {
        assertTrue(
            CryptoVault.isPermanentlyInvalidated(
                KeyPermanentlyInvalidatedException("lock screen changed")
            )
        )
        // Cipher init wraps the cause; the chain still proves it.
        assertTrue(
            CryptoVault.isPermanentlyInvalidated(
                ProviderException(
                    "init failed",
                    InvalidKeyException(KeyPermanentlyInvalidatedException())
                )
            )
        )
    }

    @Test
    fun `transient keystore failures never count as permanent`() {
        assertFalse(CryptoVault.isPermanentlyInvalidated(KeyStoreException("busy")))
        assertFalse(CryptoVault.isPermanentlyInvalidated(ProviderException("hiccup")))
        assertFalse(CryptoVault.isPermanentlyInvalidated(InvalidKeyException("other")))
        assertFalse(
            CryptoVault.isPermanentlyInvalidated(
                RuntimeException("wrap", KeyStoreException("unavailable"))
            )
        )
    }
}
