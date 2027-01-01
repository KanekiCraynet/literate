package com.literate.novel.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import com.literate.novel.core.AppLog

object CryptoVault {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val LOCAL_KEY_ALIAS = "literate_device_master_v1"
    private const val LOCAL_PREFIX = "loc:v1:"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private fun getOrCreateLocalKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(LOCAL_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            LOCAL_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    /**
     * True only when [error] (or a cause) proves the AndroidKeyStore
     * master key is permanently invalidated, e.g. after a lock-screen
     * credential change invalidates it. That is the one case where
     * deleting and regenerating the key loses nothing: ciphertexts
     * under the old key can never be decrypted again anyway. Every
     * other failure (keystore busy/unavailable, provider hiccup, IO)
     * may be transient, and deleting the key then would permanently
     * orphan every stored token.
     */
    internal fun isPermanentlyInvalidated(error: Throwable): Boolean =
        generateSequence(error) { it.cause }
            .any { it is KeyPermanentlyInvalidatedException }

    fun encryptLocal(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            encryptWithLocalKey(plaintext)
        } catch (e: Exception) {
            if (!isPermanentlyInvalidated(e)) {
                // Possibly transient: keep the master key untouched and
                // fail closed. "" is the same "absent" signal
                // decryptLocal returns on failure, and every caller
                // treats "" as "no value stored". A later call can
                // still succeed with the same key.
                android.util.Log.w("CryptoVault", "encryptLocal failed; value not stored")
                return ""
            }
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                ks.deleteEntry(LOCAL_KEY_ALIAS)
                encryptWithLocalKey(plaintext)
            } catch (_: Exception) {
                // Fail closed: never persist the secret in plaintext.
                android.util.Log.w("CryptoVault", "encryptLocal failed; value not stored")
                ""
            }
        }
    }

    private fun encryptWithLocalKey(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateLocalKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return LOCAL_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    /** True only for values [encryptLocal] produced. */
    internal fun isLocalCiphertext(stored: String): Boolean =
        stored.startsWith(LOCAL_PREFIX)

    fun decryptLocal(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!isLocalCiphertext(stored)) {
            // Fail closed: a value without the ciphertext prefix is legacy
            // plaintext (stored before local encryption existed) or
            // tampered data. Never hand it back as a trusted secret (this
            // guards session tokens, PKCE verifier, OAuth state):
            // "" is the "absent" signal, so the caller re-auths
            // instead of using a plaintext token.
            android.util.Log.w("CryptoVault", "decryptLocal rejected non-ciphertext value")
            return ""
        }
        return try {
            val combined = Base64.decode(stored.removePrefix(LOCAL_PREFIX), Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LEN) return ""
            val iv = combined.copyOfRange(0, GCM_IV_LEN)
            val cipherBytes = combined.copyOfRange(GCM_IV_LEN, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateLocalKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.swallowed("CryptoVault", e)
            ""
        }
    }
}
