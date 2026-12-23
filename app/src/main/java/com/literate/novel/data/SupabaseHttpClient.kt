package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import com.literate.novel.core.AppLog

/**
 * HTTP transport for [SupabaseSync], extracted verbatim: JSON
 * requests with the 401 refresh-token retry. Session state stays
 * in SupabaseSync; this client only reads tokens through the
 * callbacks and reports a definitively revoked session through
 * [onSessionRevoked] (invoked on the main dispatcher, as before).
 */
internal class SupabaseHttpClient(
    private val baseUrl: String,
    private val anonKey: String,
    private val isConfiguredProvider: () -> Boolean,
    private val currentAccessToken: () -> String,
    private val currentUserId: () -> String,
    private val scope: CoroutineScope,
    private val onSessionRevoked: () -> Unit
) {
    private val isConfigured: Boolean get() = isConfiguredProvider()
    private val refreshLock = Any()

    fun parseErrorMessage(body: String): String? {
        return try {
            val obj = JSONObject(body)
            obj.optString("error_description").ifBlank {
                obj.optString("msg").ifBlank { obj.optString("message") }
            }.ifBlank { null }
        } catch (e: Exception) {
            AppLog.swallowed("SupabaseHttpClient", e)
            null
        }
    }

    private fun refreshAccessTokenSync(failedBearer: String): String? {
        synchronized(refreshLock) {
            val latest = currentAccessToken()
            if (latest.isNotBlank() && latest != failedBearer) {
                return latest
            }
            val refresh = GuestStorage.loadSupabaseRefreshToken().trim()
            if (refresh.isBlank() || !isConfigured) return null
            return try {
                val body = JSONObject().apply { put("refresh_token", refresh) }.toString()
                val (code, resp) = executeRequestJson(
                    method = "POST",
                    url = "$baseUrl/auth/v1/token?grant_type=refresh_token",
                    bearer = null,
                    prefer = null,
                    body = body
                )
                if (refreshFailureIsRevoked(code, resp)) {
                    // The grant itself is invalid: session revoked
                    // or refresh token rotated away. Transient
                    // failures (network, 429, 5xx, WAF 403) fall
                    // through and keep the session for the next try.
                    GuestStorage.saveActiveDeviceSessionId("")
                    scope.launch(Dispatchers.Main) { onSessionRevoked() }
                    return null
                }
                if (code !in 200..299) return null
                val json = JSONObject(resp)
                val newAccess = json.optString("access_token", "").trim()
                val newRefresh = json.optString("refresh_token", "").trim().ifBlank { refresh }
                val uid = json.optJSONObject("user")?.optString("id", "")?.trim()
                    ?.ifBlank { currentUserId() } ?: currentUserId()
                if (newAccess.isNotBlank() && uid.isNotBlank()) {
                    // Only hand the fresh token to the caller when it was
                    // actually persisted; otherwise the caller would keep
                    // using a token that is gone after restart (ghost session).
                    if (GuestStorage.saveSupabaseSession(newAccess, newRefresh, uid)) newAccess else null
                } else {
                    null
                }
            } catch (e: Exception) {
                AppLog.swallowed("SupabaseHttpClient", e)
                null
            }
        }
    }

    fun requestJson(
        method: String,
        url: String,
        bearer: String? = null,
        prefer: String? = null,
        body: String? = null
    ): Pair<Int, String> {
        val first = executeRequestJson(method, url, bearer, prefer, body)
        if (first.first == 401 && !bearer.isNullOrBlank() && !url.contains("grant_type=refresh_token")) {
            val freshToken = refreshAccessTokenSync(bearer)
            if (!freshToken.isNullOrBlank()) {
                return executeRequestJson(method, url, freshToken, prefer, body)
            }
        }
        return first
    }

    private fun executeRequestJson(
        method: String,
        url: String,
        bearer: String? = null,
        prefer: String? = null,
        body: String? = null
    ): Pair<Int, String> {
        // Fixed host (the app's own Supabase project URL from BuildConfig);
        // the safe connection re-validates every redirect hop.
        val writeBody: ((HttpURLConnection) -> Unit)? = if (body != null) {
            { c -> c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
        } else {
            null
        }
        val conn = SafeHttps.openSafeHttpsConnection(
            url,
            configure = { c ->
                c.requestMethod = method
                c.useCaches = false
                c.connectTimeout = 10_000
                c.readTimeout = 12_000
                c.setRequestProperty("apikey", anonKey)
                c.setRequestProperty("Authorization", "Bearer ${bearer ?: anonKey}")
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
                c.setRequestProperty("Pragma", "no-cache")
                if (prefer != null) c.setRequestProperty("Prefer", prefer)
                if (body != null) c.doOutput = true
            },
            writeBody = writeBody
        ) ?: return 0 to ""
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = try { stream?.use { it.readCappedText() } ?: "" } catch (e: Exception) {
            AppLog.swallowed("SupabaseHttpClient", e)
            ""
        }
        conn.disconnect()
        return code to resp
    }
}
