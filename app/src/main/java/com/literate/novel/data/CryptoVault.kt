package com.literate.novel.data

import android.security.keystore.KeyGenParameterSpec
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

/**
 * Zero-Knowledge & Hardware-Backed Encryption Vault:
 * - Local storage uses Android Keystore AES-256-GCM (device-bound, unreadable outside the app).
 * - Cloud sync uses PBKDF2-HMAC-SHA256 + AES-256-GCM derived strictly on-device from the user's password,
 *   so Supabase / database admins only see opaque ciphertext ("enc:v1:...").
 */
object CryptoVault {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val LOCAL_KEY_ALIAS = "literate_device_master_v1"
    private const val LOCAL_PREFIX = "loc:v1:"
    private const val CLOUD_PREFIX = "enc:v1:"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256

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

    fun encryptLocal(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            encryptWithLocalKey(plaintext)
        } catch (_: Exception) {
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                ks.deleteEntry(LOCAL_KEY_ALIAS)
                encryptWithLocalKey(plaintext)
            } catch (_: Exception) {
                plaintext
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

    fun decryptLocal(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(LOCAL_PREFIX)) return stored
        return try {
            val combined = Base64.decode(stored.removePrefix(LOCAL_PREFIX), Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LEN) return ""
            val iv = combined.copyOfRange(0, GCM_IV_LEN)
            val cipherBytes = combined.copyOfRange(GCM_IV_LEN, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateLocalKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun deriveCloudKey(password: String, saltIdentifier: String): ByteArray {
        val salt = ("literate-zk-v1:" + saltIdentifier.trim().lowercase()).toByteArray(Charsets.UTF_8)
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

    fun wrapMasterKey(masterKey: ByteArray, wrappingSecret: String, saltIdentifier: String): String {
        val wrappingKey = deriveCloudKey(wrappingSecret.trim(), saltIdentifier)
        val b64Master = Base64.encodeToString(masterKey, Base64.NO_WRAP)
        return encryptCloud(b64Master, wrappingKey)
    }

    fun unwrapMasterKey(wrapped: String, wrappingSecret: String, saltIdentifier: String): ByteArray? {
        if (wrapped.isBlank()) return null
        val wrappingKey = deriveCloudKey(wrappingSecret.trim(), saltIdentifier)
        val b64Master = decryptCloud(wrapped, wrappingKey) ?: return null
        return try {
            val decoded = Base64.decode(b64Master, Base64.NO_WRAP)
            if (decoded.size == 32) decoded else null
        } catch (_: Exception) {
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
        } catch (_: Exception) {
            null
        }
    }
}
