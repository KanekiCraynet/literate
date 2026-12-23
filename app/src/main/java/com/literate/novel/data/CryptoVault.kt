package com.literate.novel.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import com.literate.novel.core.AppLog

object CryptoVault {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val LOCAL_KEY_ALIAS = "literate_device_master_v1"
    private const val LOCAL_PREFIX = "loc:v1:"
    private const val CLOUD_PREFIX = "enc:v1:"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    // OWASP recommends 600_000 iterations for PBKDF2-HMAC-SHA256. This constant
    // is shared by the new and the legacy derivation; the cloud-key wrapping
    // subsystem has no callers yet (groundwork only), so no wrapped data
    // exists that this change could invalidate.
    private const val PBKDF2_ITERATIONS = 600_000
    private const val PBKDF2_KEY_BITS = 256
    private const val CLOUD_SALT_LEN = 16

    private val secureRandom = SecureRandom()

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
     * orphan every stored token and the cloud key.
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
            // guards session tokens, PKCE verifier, OAuth state, cloud
            // key): "" is the "absent" signal, so the caller re-auths /
            // re-creates instead of using a plaintext token.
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

    /**
     * Derives a cloud wrapping key from a password and an explicit salt.
     * New wraps must use a random salt from [generateCloudSalt] and store it
     * alongside the wrapped value (see GuestStorage sb_cloud_key_salt).
     */
    fun deriveCloudKey(password: String, salt: ByteArray): ByteArray {
        return deriveCloudKeyWithSalt(password, salt)
    }

    /**
     * Generates a fresh random salt for [deriveCloudKey]. One salt per
     * account; never reuse a salt across accounts or wrapping secrets.
     */
    fun generateCloudSalt(): ByteArray {
        return ByteArray(CLOUD_SALT_LEN).also { secureRandom.nextBytes(it) }
    }

    /**
     * Legacy deterministic salt derivation ("literate-zk-v1:" + identifier).
     * Kept only so data wrapped before random salts can still be unwrapped
     * (see [unwrapMasterKeyWithLegacyFallback]). Do not use for new wraps:
     * identical (password, identifier) pairs always derived the same key.
     */
    @Deprecated(
        message = "Deterministic salt: same (password, identifier) always derives the same key. " +
            "Use deriveCloudKey(password, salt) with a random salt from generateCloudSalt() for new wraps."
    )
    fun deriveCloudKey(password: String, saltIdentifier: String): ByteArray {
        return deriveCloudKeyWithSalt(password, legacySalt(saltIdentifier))
    }

    /** The old deterministic salt bytes. Used only by the legacy derivation path. */
    private fun legacySalt(saltIdentifier: String): ByteArray {
        return ("literate-zk-v1:" + saltIdentifier.trim().lowercase()).toByteArray(Charsets.UTF_8)
    }

    private fun deriveCloudKeyWithSalt(password: String, salt: ByteArray): ByteArray {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    fun generateMasterKey(): ByteArray {
        return ByteArray(32).also { secureRandom.nextBytes(it) }
    }

    fun generateRecoveryCode(): String {
        val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        return (0 until 6).joinToString("-") {
            (0 until 4).map { alphabet[secureRandom.nextInt(alphabet.length)] }.joinToString("")
        }
    }

    /**
     * Wraps a master key with a key derived from [wrappingSecret] and an
     * explicit random salt (see [generateCloudSalt]). The caller must store
     * the salt alongside the wrapped value to unwrap it later.
     */
    fun wrapMasterKey(masterKey: ByteArray, wrappingSecret: String, salt: ByteArray): String {
        val wrappingKey = deriveCloudKey(wrappingSecret.trim(), salt)
        return wrapMasterKeyWithKey(masterKey, wrappingKey)
    }

    /** Legacy deterministic-salt wrap. Kept for compatibility only; new wraps must pass a random salt. */
    @Deprecated(
        message = "Deterministic salt. Use wrapMasterKey(masterKey, wrappingSecret, salt) with a random salt from generateCloudSalt()."
    )
    fun wrapMasterKey(masterKey: ByteArray, wrappingSecret: String, saltIdentifier: String): String {
        val wrappingKey = deriveCloudKeyWithSalt(wrappingSecret.trim(), legacySalt(saltIdentifier))
        return wrapMasterKeyWithKey(masterKey, wrappingKey)
    }

    private fun wrapMasterKeyWithKey(masterKey: ByteArray, wrappingKey: ByteArray): String {
        val b64Master = Base64.encodeToString(masterKey, Base64.NO_WRAP)
        return encryptCloud(b64Master, wrappingKey)
    }

    /** Unwraps a value wrapped with [wrapMasterKey] using the stored random salt. */
    fun unwrapMasterKey(wrapped: String, wrappingSecret: String, salt: ByteArray): ByteArray? {
        if (wrapped.isBlank()) return null
        val wrappingKey = deriveCloudKey(wrappingSecret.trim(), salt)
        return unwrapMasterKeyWithKey(wrapped, wrappingKey)
    }

    /** Legacy deterministic-salt unwrap. Kept for compatibility only. */
    @Deprecated(
        message = "Deterministic salt. Prefer unwrapMasterKey(wrapped, wrappingSecret, salt), " +
            "or unwrapMasterKeyWithLegacyFallback() to also open data wrapped before random salts."
    )
    fun unwrapMasterKey(wrapped: String, wrappingSecret: String, saltIdentifier: String): ByteArray? {
        if (wrapped.isBlank()) return null
        val wrappingKey = deriveCloudKeyWithSalt(wrappingSecret.trim(), legacySalt(saltIdentifier))
        return unwrapMasterKeyWithKey(wrapped, wrappingKey)
    }

    /**
     * Unwraps a wrapped master key. When a stored random [salt] exists the
     * value was wrapped with that salt, so only that salt is tried. The legacy
     * deterministic derivation ([saltIdentifier]) is tried only when no salt
     * was stored, i.e. for data wrapped before random salts existed. New wraps
     * should be re-wrapped with a random salt after a successful legacy
     * fallback unwrap.
     */
    fun unwrapMasterKeyWithLegacyFallback(
        wrapped: String,
        wrappingSecret: String,
        salt: ByteArray?,
        saltIdentifier: String
    ): ByteArray? {
        if (wrapped.isBlank()) return null
        if (salt != null) {
            // A stored salt means the value was wrapped with a random salt, so
            // it can only be opened with that salt. A failed unwrap here means
            // the password is wrong or the data is corrupt — not legacy data —
            // so trying the legacy derivation could never succeed and would
            // only burn a second full PBKDF2 derivation.
            return unwrapMasterKey(wrapped, wrappingSecret, salt)
        }
        // No stored salt: the value predates random salts, so only the legacy
        // deterministic derivation can open it.
        val legacyKey = deriveCloudKeyWithSalt(wrappingSecret.trim(), legacySalt(saltIdentifier))
        return unwrapMasterKeyWithKey(wrapped, legacyKey)
    }

    private fun unwrapMasterKeyWithKey(wrapped: String, wrappingKey: ByteArray): ByteArray? {
        val b64Master = decryptCloud(wrapped, wrappingKey) ?: return null
        return try {
            val decoded = Base64.decode(b64Master, Base64.NO_WRAP)
            if (decoded.size == 32) decoded else null
        } catch (e: Exception) {
            AppLog.swallowed("CryptoVault", e)
            null
        }
    }

    fun encryptCloud(plaintext: String, keyBytes: ByteArray): String {
        if (keyBytes.size != 32) return ""
        val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return CLOUD_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decryptCloud(stored: String, keyBytes: ByteArray): String? {
        if (!stored.startsWith(CLOUD_PREFIX) || keyBytes.size != 32) return null
        return try {
            val combined = Base64.decode(stored.removePrefix(CLOUD_PREFIX), Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LEN) return null
            val iv = combined.copyOfRange(0, GCM_IV_LEN)
            val cipherBytes = combined.copyOfRange(GCM_IV_LEN, combined.size)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.swallowed("CryptoVault", e)
            null
        }
    }
}
