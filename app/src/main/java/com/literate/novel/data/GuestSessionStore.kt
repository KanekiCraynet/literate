package com.literate.novel.data

import android.content.SharedPreferences
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Supabase session, pending OAuth/PKCE state, email-send cooldown,
 * wrapped cloud key and the local-account registry, extracted from
 * GuestStorage (1692 LOC god object, review 23 Dec 2026). Owns no
 * state of its own: it reads the SharedPreferences GuestStorage
 * initialized, through the provider so init order stays exactly as
 * before. Prefs keys and commit()/apply() choices are unchanged.
 * clearAccountLocalData stays in GuestStorage: it also clears the
 * shelf/progress caches and Room mirrors that live there.
 */
class GuestSessionStore(
    private val prefsProvider: () -> SharedPreferences?
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

    companion object {
        internal const val EMAIL_SEND_COOLDOWN_MS = 3_600_000L
    }

    fun saveSupabaseSession(accessToken: String, refreshToken: String, userId: String): Boolean {
        val p = prefs ?: return false
        val encAccess = CryptoVault.encryptLocal(accessToken)
        val encRefresh = CryptoVault.encryptLocal(refreshToken)
        val encUserId = CryptoVault.encryptLocal(userId)
        if ((accessToken.isNotBlank() && encAccess.isBlank()) ||
            (refreshToken.isNotBlank() && encRefresh.isBlank()) ||
            (userId.isNotBlank() && encUserId.isBlank())
        ) {
            return false
        }
        // commit(), not apply(): a rotated refresh token whose
        // async write is lost to process death or an app update
        // leaves the old token stored, and replaying it reads as
        // a revoked session on next launch.
        return p.edit()
            .putString("sb_access_token", encAccess)
            .putString("sb_refresh_token", encRefresh)
            .putString("sb_user_id", encUserId)
            .commit()
    }

    fun loadSupabaseAccessToken(): String = CryptoVault.decryptLocal(prefs?.getString("sb_access_token", "") ?: "")
    fun loadSupabaseRefreshToken(): String = CryptoVault.decryptLocal(prefs?.getString("sb_refresh_token", "") ?: "")
    fun loadSupabaseUserId(): String = CryptoVault.decryptLocal(prefs?.getString("sb_user_id", "") ?: "")

    fun saveActiveDeviceSessionId(sessionId: String) {
        // commit() for the same reason as saveSupabaseSession:
        // losing this id across an update must not read as a
        // foreign session.
        prefs?.edit()?.putString("sb_active_device_session_id", sessionId)?.commit()
    }

    fun loadActiveDeviceSessionId(): String =
        prefs?.getString("sb_active_device_session_id", "") ?: ""

    fun savePendingPkceVerifier(verifier: String) {
        prefs?.edit()?.putString("sb_pkce_verifier", CryptoVault.encryptLocal(verifier))?.apply()
    }

    fun loadPendingPkceVerifier(): String = CryptoVault.decryptLocal(prefs?.getString("sb_pkce_verifier", "") ?: "")

    fun clearPendingPkceVerifier() {
        prefs?.edit()?.remove("sb_pkce_verifier")?.apply()
    }

    fun savePendingOAuthState(state: String) {
        prefs?.edit()
            ?.putString("sb_oauth_state", CryptoVault.encryptLocal(state))
            ?.putLong("sb_oauth_state_ts", System.currentTimeMillis())
            ?.apply()
    }

    fun loadPendingOAuthState(): String = CryptoVault.decryptLocal(prefs?.getString("sb_oauth_state", "") ?: "")

    /** Epoch millis when the pending OAuth state was saved; 0 if none was recorded. */
    fun loadPendingOAuthStateTimestamp(): Long = prefs?.getLong("sb_oauth_state_ts", 0L) ?: 0L

    fun clearPendingOAuthState() {
        prefs?.edit()?.remove("sb_oauth_state")?.remove("sb_oauth_state_ts")?.apply()
    }


    fun getEmailCooldownRemainingMs(purpose: String, email: String): Long {
        val p = prefs ?: return 0L
        val clean = email.trim().lowercase()
        if (clean.isBlank()) return 0L
        val lastSent = p.getLong("email_cd_${purpose}_$clean", 0L)
        return emailCooldownRemainingMs(lastSent, System.currentTimeMillis())
    }

    fun recordEmailSentTimestamp(purpose: String, email: String) {
        val p = prefs ?: return
        val clean = email.trim().lowercase()
        if (clean.isBlank()) return
        p.edit().putLong("email_cd_${purpose}_$clean", System.currentTimeMillis()).apply()
    }

    fun saveCloudKey(keyBytes: ByteArray) {
        val p = prefs ?: return
        val b64 = android.util.Base64.encodeToString(keyBytes, android.util.Base64.NO_WRAP)
        p.edit().putString("sb_cloud_key", CryptoVault.encryptLocal(b64)).apply()
    }

    /**
     * Stores the random PBKDF2 salt (see CryptoVault.generateCloudSalt) that
     * belongs to the wrapped cloud key, next to sb_cloud_key. The salt is not
     * secret, but it is stored encrypted like the key itself. Returns null
     * when no salt was stored (e.g. data wrapped before random salts).
     */
    fun saveCloudKeySalt(salt: ByteArray) {
        val p = prefs ?: return
        val b64 = android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)
        p.edit().putString("sb_cloud_key_salt", CryptoVault.encryptLocal(b64)).apply()
    }

    fun loadCloudKeySalt(): ByteArray? {
        val raw = CryptoVault.decryptLocal(prefs?.getString("sb_cloud_key_salt", "") ?: "")
        if (raw.isBlank()) return null
        return try {
            android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            null
        }
    }

    fun loadCloudKey(): ByteArray? {
        val raw = CryptoVault.decryptLocal(prefs?.getString("sb_cloud_key", "") ?: "")
        if (raw.isBlank()) return null
        return try {
            android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            null
        }
    }

    fun clearSupabaseSession() {
        val p = prefs ?: return
        p.edit()
            .remove("sb_access_token")
            .remove("sb_refresh_token")
            .remove("sb_user_id")
            .remove("sb_cloud_key")
            .remove("sb_cloud_key_salt")
            .remove("sb_active_device_session_id")
            .apply()
    }

    fun allocateNextLocalUid(): Long {
        val p = prefs ?: return 80000001L
        val next = p.getLong("local_next_uid", 80000001L)
        p.edit().putLong("local_next_uid", next + 1L).apply()
        return next
    }

    fun registerLocalAccount(username: String, email: String) {
        val p = prefs ?: return
        val cleanHandle = normalizeLocalHandle(username)
        if (cleanHandle.length <= 1) return
        val mapJson = try {
            JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            JSONObject()
        }
        mapJson.put(cleanHandle, email.trim())
        p.edit().putString("local_username_email_map", mapJson.toString()).apply()
    }

    fun replaceLocalUsername(oldUsername: String, newUsername: String, email: String) {
        val p = prefs ?: return
        val oldHandle = normalizeLocalHandle(oldUsername)
        val newHandle = normalizeLocalHandle(newUsername)
        val mapJson = try {
            JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            JSONObject()
        }
        if (oldHandle != newHandle && oldHandle.length > 1) {
            mapJson.remove(oldHandle)
        }
        if (newHandle.length > 1) {
            mapJson.put(newHandle, email.trim())
        }
        p.edit().putString("local_username_email_map", mapJson.toString()).apply()
    }

    fun isLocalUsernameTaken(username: String, currentUsername: String): Boolean {
        val p = prefs ?: return false
        val target = normalizeLocalHandle(username)
        val current = normalizeLocalHandle(currentUsername)
        if (target == current) return false
        return try {
            val mapJson = JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
            mapJson.has(target)
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            false
        }
    }

}

/** Canonical local handle: "@" + trimmed, prefix-stripped, lowercased name. */
internal fun normalizeLocalHandle(username: String): String =
    "@" + username.trim().removePrefix("@").lowercase()

/** Remaining email-send cooldown; 0 when never sent or already elapsed. */
internal fun emailCooldownRemainingMs(lastSentMs: Long, nowMs: Long): Long {
    if (lastSentMs <= 0L) return 0L
    return (GuestSessionStore.EMAIL_SEND_COOLDOWN_MS - (nowMs - lastSentMs))
        .coerceAtLeast(0L)
}
