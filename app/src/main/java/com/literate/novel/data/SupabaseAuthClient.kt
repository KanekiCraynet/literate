package com.literate.novel.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Auth flows extracted verbatim from [SupabaseSync]: username and
 * email checks, sign-up/sign-in, email OTP, email change, OAuth
 * and Google sign-in. Shared session and sync state stays in
 * SupabaseSync and is reached only through the explicit callbacks
 * below; the session guard, account-switch cleanup and cloud pull
 * keep their original owners and call order.
 */
internal class SupabaseAuthClient(
    private val baseUrl: String,
    private val httpClient: SupabaseHttpClient,
    private val isConfiguredProvider: () -> Boolean,
    private val hasSessionProvider: () -> Boolean,
    private val currentAccessToken: () -> String,
    private val currentUserId: () -> String,
    private val claimSession: (String, Boolean) -> Unit,
    private val saveSessionForAccount: (String, String, String) -> Boolean,
    private val pullFromCloud: suspend () -> Boolean,
    private val pushProfile: (UserProfile, Long?) -> Result<Unit>,
    private val refreshAuthIdentitiesInternal: suspend (String) -> Unit,
    private val needsUsernameSetupProvider: () -> Boolean,
    private val setNeedsUsernameSetup: (Boolean) -> Unit,
    private val isSyncingAuthProfileProvider: () -> Boolean,
    private val setSyncingAuthProfile: (Boolean) -> Unit
) {
    private val isConfigured: Boolean get() = isConfiguredProvider()
    private val hasSession: Boolean get() = hasSessionProvider()
    private var needsUsernameSetup: Boolean
        get() = needsUsernameSetupProvider()
        set(value) = setNeedsUsernameSetup(value)
    private var isSyncingAuthProfile: Boolean
        get() = isSyncingAuthProfileProvider()
        set(value) = setSyncingAuthProfile(value)

    private fun requestJson(
        method: String,
        url: String,
        bearer: String? = null,
        prefer: String? = null,
        body: String? = null
    ): Pair<Int, String> = httpClient.requestJson(method, url, bearer, prefer, body)

    private fun parseErrorMessage(body: String): String? =
        httpClient.parseErrorMessage(body)

    private fun claimActiveDeviceSession(token: String, forceNew: Boolean = true) =
        claimSession(token, forceNew)

    private fun pushProfileInternal(
        profile: UserProfile,
        generation: Long? = null
    ): Result<Unit> = pushProfile(profile, generation)

    suspend fun checkUsernameAvailable(username: String, excludeSelf: Boolean = false): Result<Boolean> = withContext(Dispatchers.IO) {
        val clean = username.trim().removePrefix("@")
        if (clean.isBlank()) return@withContext Result.success(false)
        if (!isConfigured) {
            return@withContext Result.success(!GuestStorage.isLocalUsernameTaken(clean, NovelRepository.userProfile.username))
        }
        try {
            val uid = currentUserId()
            val payload = JSONObject().apply {
                put("p_username", clean)
                if (excludeSelf && uid.isNotBlank()) put("p_exclude_user_id", uid)
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/rest/v1/rpc/is_username_available",
                bearer = currentAccessToken().ifBlank { null },
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException(parseErrorMessage(body) ?: "Gagal cek username ($code)"))
            }
            Result.success(body.trim().equals("true", ignoreCase = true))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun resolveEmailByUsername(identifier: String, password: String = ""): Result<String> = withContext(Dispatchers.IO) {
        val clean = identifier.trim().removePrefix("@")
        if (clean.isBlank()) return@withContext Result.failure(IllegalStateException("Username tidak valid"))
        if (!isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        }
        try {
            // Email is only returned when the password verifies server-side;
            // the old resolve RPC let anyone enumerate emails by username.
            val payload = JSONObject().apply {
                put("p_username", clean)
                put("p_password", password)
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/rest/v1/rpc/verify_username_login",
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException(parseErrorMessage(body) ?: "Username tidak ditemukan"))
            }
            val resolved = body.trim().trim('"')
            if (resolved.isBlank() || resolved == "null") {
                Result.failure(IllegalStateException("Username tidak ditemukan"))
            } else {
                Result.success(resolved)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendPasswordReset(email: String): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        val cleanEmail = email.trim()
        val remaining = GuestStorage.getEmailCooldownRemainingMs("reset", cleanEmail)
        if (remaining > 0L) {
            return@withContext Result.failure(
                IllegalStateException("Tunggu ${formatCooldownRemaining(remaining)} sebelum mengirim ulang email reset password.")
            )
        }
        try {
            val payload = JSONObject().apply { put("email", toEmailAuthAlias(cleanEmail)) }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/recover",
                body = payload.toString()
            )
            if (code !in 200..299) {
                val err = parseErrorMessage(body) ?: "Gagal mengirim email reset ($code)"
                return@withContext Result.failure(IllegalStateException(err))
            }
            GuestStorage.recordEmailSentTimestamp("reset", cleanEmail)
            Result.success("Link reset password telah dikirim ke $cleanEmail.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signUp(fullName: String, username: String, email: String, password: String): Result<AuthOutcome> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        fullNameError(fullName)?.let {
            return@withContext Result.failure(IllegalStateException(it))
        }
        try {
            val cleanUser = "@" + username.trim().removePrefix("@").lowercase()
            val avail = checkUsernameAvailable(cleanUser, excludeSelf = false)
            if (avail.isSuccess && avail.getOrNull() == false) {
                return@withContext Result.failure(IllegalStateException("Username sudah dipakai, pilih username lain."))
            }
            val cleanEmail = email.trim()
            val remaining = GuestStorage.getEmailCooldownRemainingMs("signup", cleanEmail)
            if (remaining > 0L) {
                return@withContext Result.failure(
                    IllegalStateException("Tunggu ${formatCooldownRemaining(remaining)} sebelum mengirim ulang email pendaftaran.")
                )
            }
            val authEmail = toEmailAuthAlias(cleanEmail)
            val payload = JSONObject().apply {
                put("email", authEmail)
                put("password", password)
                put("data", JSONObject().apply {
                    put("full_name", fullName.trim())
                    put("username", cleanUser)
                    put("username_confirmed", true)
                })
            }
            val redirect = java.net.URLEncoder.encode("literate://auth-callback", "UTF-8")
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/signup?redirect_to=$redirect",
                body = payload.toString()
            )
            if (code !in 200..299) {
                val err = parseErrorMessage(body) ?: "Gagal mendaftar ($code)"
                return@withContext Result.failure(IllegalStateException(err))
            }
            val json = JSONObject(body)
            val userObj = json.optJSONObject("user") ?: json
            val identities = userObj.optJSONArray("identities")
            if (identities != null && identities.length() == 0) {
                return@withContext Result.failure(IllegalStateException("Email ini sudah terdaftar. Silakan langsung Log in."))
            }
            val accessToken = json.optString("access_token", "")
            val refreshToken = json.optString("refresh_token", "")
            val userId = userObj.optString("id", "")
            if (accessToken.isNotBlank() && userId.isNotBlank()) {
                if (!saveSessionForAccount(accessToken, refreshToken, userId)) {
                    return@withContext Result.failure(
                        IllegalStateException("Akun berhasil dibuat, tetapi sesi gagal disimpan di perangkat. Silakan masuk dengan akun Anda.")
                    )
                }
                claimActiveDeviceSession(accessToken)
                pushProfileInternal(
                    NovelRepository.userProfile.copy(
                        name = fullName.trim(),
                        username = cleanUser,
                        email = authEmail,
                        usernameUpdatedAtMs = System.currentTimeMillis()
                    )
                )
                pullFromCloud()
                Result.success(AuthOutcome.Success("Akun Supabase berhasil dibuat."))
            } else {
                GuestStorage.recordEmailSentTimestamp("signup", cleanEmail)
                Result.success(AuthOutcome.Success("Cek email untuk konfirmasi pendaftaran."))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signIn(identifier: String, password: String): Result<AuthOutcome> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        try {
            val trimmed = identifier.trim()
            val isEmailInput = trimmed.contains("@") && !trimmed.startsWith("@")
            val resolvedEmail = if (isEmailInput) {
                trimmed
            } else {
                resolveEmailByUsername(trimmed, password).getOrElse {
                    return@withContext Result.failure(IllegalStateException("Username tidak ditemukan."))
                }
            }
            val primaryAuthEmail = if (isEmailInput) toEmailAuthAlias(resolvedEmail) else resolvedEmail.trim()
            val fallbackAuthEmail = if (primaryAuthEmail.contains("+literate@", ignoreCase = true)) {
                primaryAuthEmail.replace("+literate@", "@", ignoreCase = true)
            } else {
                toEmailAuthAlias(primaryAuthEmail)
            }
            var usedAuthEmail = primaryAuthEmail
            var (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/token?grant_type=password",
                body = JSONObject().apply {
                    put("email", primaryAuthEmail)
                    put("password", password)
                }.toString()
            )
            if (code !in 200..299 && !fallbackAuthEmail.equals(primaryAuthEmail, ignoreCase = true)) {
                val (fbCode, fbBody) = requestJson(
                    method = "POST",
                    url = "$baseUrl/auth/v1/token?grant_type=password",
                    body = JSONObject().apply {
                        put("email", fallbackAuthEmail)
                        put("password", password)
                    }.toString()
                )
                if (fbCode in 200..299) {
                    code = fbCode
                    body = fbBody
                    usedAuthEmail = fallbackAuthEmail
                }
            }
            if (code !in 200..299) {
                val err = parseErrorMessage(body) ?: "Username/email atau password salah ($code)"
                return@withContext Result.failure(IllegalStateException(err))
            }
            val json = JSONObject(body)
            val accessToken = json.optString("access_token", "")
            val refreshToken = json.optString("refresh_token", "")
            val userObj = json.optJSONObject("user")
            val userId = userObj?.optString("id", "") ?: ""
            if (accessToken.isBlank() || userId.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Sesi login tidak valid"))
            }

            if (!saveSessionForAccount(accessToken, refreshToken, userId)) {
                return@withContext Result.failure(IllegalStateException("Gagal menyimpan sesi di perangkat. Silakan coba masuk lagi."))
            }
            claimActiveDeviceSession(accessToken)
            pullFromCloud()
            Result.success(AuthOutcome.Success("Berhasil masuk dengan Supabase."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendEmailOtp(email: String, useAlias: Boolean = true): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        try {
            val cleanEmail = email.trim()
            val authEmail = if (useAlias) toEmailAuthAlias(cleanEmail) else cleanEmail
            val payload = JSONObject().apply {
                put("email", authEmail)
                put("create_user", false)
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/otp",
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException(parseErrorMessage(body) ?: "Gagal mengirim OTP ke email ($code)"))
            }
            Result.success("Kode OTP 6 digit telah dikirim ke ${email.trim()}.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun verifyEmailOtpAndCompleteLogin(
        email: String,
        otpCode: String
    ): Result<AuthOutcome> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        try {
            val cleanEmail = email.trim()
            val remaining = GuestStorage.getEmailCooldownRemainingMs("signup", cleanEmail)
            if (remaining > 0L) {
                return@withContext Result.failure(
                    IllegalStateException("Tunggu ${formatCooldownRemaining(remaining)} sebelum mengirim ulang email pendaftaran.")
                )
            }
            val authEmail = toEmailAuthAlias(cleanEmail)
            val payload = JSONObject().apply {
                put("email", authEmail)
                put("token", otpCode.trim())
                put("type", "email")
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/verify",
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException(parseErrorMessage(body) ?: "Kode OTP salah atau kedaluwarsa"))
            }
            val json = JSONObject(body)
            val newAccess = json.optString("access_token", "")
            val newRefresh = json.optString("refresh_token", "")
            val uid = json.optJSONObject("user")?.optString("id", "") ?: currentUserId()
            if (newAccess.isNotBlank() && uid.isNotBlank()) {
                if (!GuestStorage.saveSupabaseSession(newAccess, newRefresh, uid)) {
                    return@withContext Result.failure(IllegalStateException("Gagal menyimpan sesi di perangkat. Silakan coba masuk lagi."))
                }
                claimActiveDeviceSession(newAccess)
            }
            pullFromCloud()
            Result.success(AuthOutcome.Success("Berhasil masuk dengan verifikasi Email OTP."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveTargetAuthEmailForChange(cleanNewEmail: String, token: String): Result<String> {
        val (userCode, userBody) = requestJson(
            method = "GET",
            url = "$baseUrl/auth/v1/user",
            bearer = token
        )
        if (userCode !in 200..299) {
            return Result.failure(IllegalStateException(parseErrorMessage(userBody) ?: "Gagal memeriksa akun ($userCode)"))
        }
        val userJson = JSONObject(userBody)
        val currentAuthEmail = userJson.optString("email", "").trim()
        val provider = userJson.optJSONObject("app_metadata")?.optString("provider", "") ?: ""
        val usesLiterateAlias = currentAuthEmail.contains("+literate@", ignoreCase = true) ||
            provider.equals("email", ignoreCase = true)
        val targetAuthEmail = if (usesLiterateAlias) toEmailAuthAlias(cleanNewEmail) else cleanNewEmail
        if (targetAuthEmail.equals(currentAuthEmail, ignoreCase = true)) {
            return Result.failure(IllegalStateException("Email baru harus berbeda dari email saat ini."))
        }
        return Result.success(targetAuthEmail)
    }

    suspend fun requestEmailChange(newEmail: String): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        if (!hasSession) return@withContext Result.failure(IllegalStateException("Masuk ke akun terlebih dahulu untuk mengganti email."))
        val cleanNewEmail = newEmail.trim().lowercase()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(cleanNewEmail).matches()) {
            return@withContext Result.failure(IllegalStateException("Format email tidak valid."))
        }
        try {
            val token = currentAccessToken()
            val targetAuthEmail = resolveTargetAuthEmailForChange(cleanNewEmail, token).getOrElse {
                return@withContext Result.failure(it)
            }
            val payload = JSONObject().apply {
                put("email", targetAuthEmail)
            }
            val (code, body) = requestJson(
                method = "PUT",
                url = "$baseUrl/auth/v1/user",
                bearer = token,
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException(parseErrorMessage(body) ?: "Gagal mengirim verifikasi ke email baru ($code)")
                )
            }
            Result.success("Link konfirmasi telah dikirim ke $cleanNewEmail. Klik link di email untuk mengganti email secara otomatis.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun verifyEmailChangeOtp(
        newEmail: String,
        otpCode: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        if (!hasSession) return@withContext Result.failure(IllegalStateException("Sesi login tidak ditemukan."))
        val cleanNewEmail = newEmail.trim().lowercase()
        val cleanOtp = otpCode.trim()
        if (cleanOtp.length < 6) {
            return@withContext Result.failure(IllegalStateException("Masukkan 6 digit kode verifikasi."))
        }
        try {
            val token = currentAccessToken()
            val targetAuthEmail = resolveTargetAuthEmailForChange(cleanNewEmail, token).getOrElse {
                return@withContext Result.failure(it)
            }
            val payload = JSONObject().apply {
                put("email", targetAuthEmail)
                put("token", cleanOtp)
                put("type", "email_change")
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/verify",
                body = payload.toString()
            )
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException(parseErrorMessage(body) ?: "Kode verifikasi salah atau kedaluwarsa")
                )
            }
            val json = try { JSONObject(body) } catch (e: Exception) {
                AppLog.swallowed("SupabaseAuthClient", e)
                JSONObject()
            }
            val newAccess = json.optString("access_token", "")
            val newRefresh = json.optString("refresh_token", "")
            val newUid = json.optJSONObject("user")?.optString("id", "")?.ifBlank { currentUserId() } ?: currentUserId()
            if (newAccess.isNotBlank() && newUid.isNotBlank()) {
                // Deliberately unchecked: the email change is already committed
                // server-side here, so a failed local save must not misreport
                // the change as failed. The previous token stays usable for the
                // remaining steps of this call; a rotated refresh token that
                // was not stored fails closed on the next refresh instead of
                // creating a ghost session.
                GuestStorage.saveSupabaseSession(newAccess, newRefresh, newUid)
            }

            val latestToken = currentAccessToken()
            val latestUid = currentUserId()
            val (checkCode, checkBody) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = latestToken
            )
            if (checkCode in 200..299) {
                val checkJson = JSONObject(checkBody)
                val confirmedEmail = checkJson.optString("email", "").trim()
                val pendingEmail = checkJson.optString("new_email", "").trim()
                if (!confirmedEmail.equals(targetAuthEmail, ignoreCase = true) &&
                    pendingEmail.equals(targetAuthEmail, ignoreCase = true)
                ) {
                    return@withContext Result.failure(
                        IllegalStateException("Email baru terverifikasi, tetapi konfirmasi di email lama masih diperlukan.")
                    )
                }
            }

            val profilePatch = JSONObject().apply {
                put("email", targetAuthEmail)
            }
            val (patchCode, patchBody) = requestJson(
                method = "PATCH",
                url = "$baseUrl/rest/v1/profiles?user_id=eq.$latestUid",
                bearer = latestToken,
                prefer = "return=representation",
                body = profilePatch.toString()
            )
            if (patchCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException(parseErrorMessage(patchBody) ?: "Gagal memperbarui email di database ($patchCode)")
                )
            }

            withContext(Dispatchers.Main) {
                val p = NovelRepository.userProfile
                NovelRepository.updateUserProfile(p.name, p.username, cleanNewEmail, p.bio)
            }
            Result.success(cleanNewEmail)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun checkEmailChangeConfirmed(newEmail: String): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured || !hasSession) {
            return@withContext Result.failure(IllegalStateException("Sesi login tidak ditemukan."))
        }
        val cleanNewEmail = newEmail.trim().lowercase()
        try {
            val token = currentAccessToken()
            val uid = currentUserId()
            val targetAuthEmail = resolveTargetAuthEmailForChange(cleanNewEmail, token).getOrElse {
                return@withContext Result.failure(it)
            }
            val (checkCode, checkBody) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = token
            )
            if (checkCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Gagal memeriksa status konfirmasi email."))
            }
            val checkJson = JSONObject(checkBody)
            val confirmedEmail = checkJson.optString("email", "").trim()
            if (!confirmedEmail.equals(targetAuthEmail, ignoreCase = true)) {
                return@withContext Result.failure(
                    IllegalStateException("Email baru belum terkonfirmasi. Klik link konfirmasi atau masukkan kode OTP 6 digit.")
                )
            }
            val profilePatch = JSONObject().apply { put("email", targetAuthEmail) }
            requestJson(
                method = "PATCH",
                url = "$baseUrl/rest/v1/profiles?user_id=eq.$uid",
                bearer = token,
                prefer = "return=representation",
                body = profilePatch.toString()
            )
            withContext(Dispatchers.Main) {
                val p = NovelRepository.userProfile
                NovelRepository.updateUserProfile(p.name, p.username, cleanNewEmail, p.bio)
            }
            Result.success(cleanNewEmail)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun buildOAuthUrl(provider: String): String {
        val verifierBytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val verifier = android.util.Base64.encodeToString(
            verifierBytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        GuestStorage.savePendingPkceVerifier(verifier)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = android.util.Base64.encodeToString(
            digest,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        val stateBytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val state = android.util.Base64.encodeToString(
            stateBytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        GuestStorage.savePendingOAuthState(state)
        val redirect = java.net.URLEncoder.encode("literate://auth-callback", "UTF-8")
        return "$baseUrl/auth/v1/authorize?provider=$provider&redirect_to=$redirect&code_challenge=$challenge&code_challenge_method=s256&state=$state"
    }

    suspend fun completeOAuthFromUri(uri: android.net.Uri): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        withContext(Dispatchers.Main) { isSyncingAuthProfile = true }
        try {
            val fragmentMap = (uri.fragment ?: "").split("&")
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx > 0) part.substring(0, idx) to java.net.URLDecoder.decode(part.substring(idx + 1), "UTF-8") else null
                }.toMap()

            val expectedState = GuestStorage.loadPendingOAuthState()
            val stateSavedAt = GuestStorage.loadPendingOAuthStateTimestamp()
            GuestStorage.clearPendingOAuthState()
            val returnedState = fragmentMap["state"] ?: uri.getQueryParameter("state") ?: ""
            val stateAgeMs = System.currentTimeMillis() - stateSavedAt
            if (expectedState.isBlank() || returnedState.isBlank() || returnedState != expectedState ||
                stateSavedAt <= 0L || stateAgeMs > OAUTH_STATE_MAX_AGE_MS
            ) {
                // Clear the PKCE verifier together with the state so a failed
                // state check never leaves a stale verifier behind.
                GuestStorage.clearPendingPkceVerifier()
                return@withContext Result.failure(IllegalStateException("Sesi OAuth tidak valid atau sudah kedaluwarsa."))
            }

            val verifier = GuestStorage.loadPendingPkceVerifier()
            GuestStorage.clearPendingPkceVerifier()
            if (verifier.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Sesi OAuth tidak valid atau sudah kedaluwarsa."))
            }

            var accessToken = ""
            var refreshToken = ""

            val authCode = uri.getQueryParameter("code") ?: fragmentMap["code"] ?: ""
            if (authCode.isNotBlank()) {
                val pkcePayload = JSONObject().apply {
                    put("auth_code", authCode)
                    put("code_verifier", verifier)
                }
                val (tCode, tBody) = requestJson(
                    method = "POST",
                    url = "$baseUrl/auth/v1/token?grant_type=pkce",
                    body = pkcePayload.toString()
                )
                if (tCode in 200..299) {
                    val tJson = JSONObject(tBody)
                    accessToken = tJson.optString("access_token", "")
                    refreshToken = tJson.optString("refresh_token", "")
                } else {
                    val err = parseErrorMessage(tBody) ?: "Gagal menukar kode OAuth ($tCode)"
                    return@withContext Result.failure(IllegalStateException(err))
                }
            }

            if (accessToken.isBlank()) {
                val errDesc = fragmentMap["error_description"] ?: uri.getQueryParameter("error_description")
                return@withContext Result.failure(IllegalStateException(errDesc ?: "Login OAuth dibatalkan atau token tidak diterima."))
            }

            val (uCode, uBody) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = accessToken
            )
            if (uCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Gagal mengambil profil OAuth ($uCode)"))
            }
            val uJson = JSONObject(uBody)
            completeAuthenticatedSession(accessToken, refreshToken, uJson, isGoogleLogin = true)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            withContext(Dispatchers.Main) { isSyncingAuthProfile = false }
        }
    }

    suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("Supabase belum dikonfigurasi"))
        withContext(Dispatchers.Main) { isSyncingAuthProfile = true }
        try {
            val payload = JSONObject().apply {
                put("provider", "google")
                put("id_token", idToken)
                if (!rawNonce.isNullOrBlank()) put("nonce", rawNonce)
            }
            val (code, body) = requestJson(
                method = "POST",
                url = "$baseUrl/auth/v1/token?grant_type=id_token",
                body = payload.toString()
            )
            if (code !in 200..299) {
                val err = parseErrorMessage(body) ?: "Gagal masuk dengan Google ($code)"
                return@withContext Result.failure(IllegalStateException(err))
            }
            val json = JSONObject(body)
            val accessToken = json.optString("access_token", "")
            val refreshToken = json.optString("refresh_token", "")
            val uJson = json.optJSONObject("user")
                ?: return@withContext Result.failure(IllegalStateException("Data akun Google tidak ditemukan."))
            if (accessToken.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Token sesi Supabase tidak diterima."))
            }
            completeAuthenticatedSession(accessToken, refreshToken, uJson, isGoogleLogin = true)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            withContext(Dispatchers.Main) { isSyncingAuthProfile = false }
        }
    }

    private suspend fun completeAuthenticatedSession(
        accessToken: String,
        refreshToken: String,
        uJson: JSONObject,
        isGoogleLogin: Boolean = false
    ): Result<Boolean> {
        val userId = uJson.optString("id", "")
        val email = uJson.optString("email", "")
        val meta = uJson.optJSONObject("user_metadata")
        val fullName = meta?.optString("full_name")?.ifBlank { meta.optString("name") }
            ?: email.substringBefore("@").ifBlank { "Reader" }

        if (!saveSessionForAccount(accessToken, refreshToken, userId)) {
            return Result.failure(IllegalStateException("Gagal menyimpan sesi di perangkat. Silakan coba masuk lagi."))
        }
        claimActiveDeviceSession(accessToken)
        val metaUsernameConfirmed = meta?.optBoolean("username_confirmed", false) == true ||
            !meta?.optString("username", "").isNullOrBlank()
        val hasCustomUsername = pullFromCloud() || metaUsernameConfirmed
        refreshAuthIdentitiesInternal(accessToken)

        val currentUsername = NovelRepository.userProfile.username.trim()
        val shouldAskUsername = !hasCustomUsername && (
            currentUsername.isBlank() ||
                currentUsername == "@guest" ||
                currentUsername.startsWith("@google") ||
                currentUsername.startsWith("@facebook") ||
                !hasCustomUsername
            )
        android.util.Log.d(
            "SupabaseSync",
            "completeAuthenticatedSession uid=$userId metaConfirmed=$metaUsernameConfirmed hasCustom=$hasCustomUsername currentUsername=$currentUsername shouldAsk=$shouldAskUsername"
        )
        withContext(Dispatchers.Main) {
            val signInIdentifier = if (isGoogleLogin) {
                fullName.ifBlank { "Reader" }
            } else {
                email.ifBlank { fullName }
            }
            NovelRepository.signIn(signInIdentifier)
            needsUsernameSetup = shouldAskUsername
        }
        return Result.success(shouldAskUsername)
    }

    companion object {
        /** Max age of a pending OAuth state before the callback is rejected (10 minutes). */
        private const val OAUTH_STATE_MAX_AGE_MS = 10 * 60 * 1000L

        internal fun toEmailAuthAlias(rawEmail: String): String {
            val trimmed = rawEmail.trim().lowercase()
            val atIdx = trimmed.indexOf('@')
            if (atIdx <= 0) return trimmed
            val local = trimmed.substring(0, atIdx)
            val domain = trimmed.substring(atIdx + 1)
            if (local.endsWith("+literate")) return trimmed
            return "$local+literate@$domain"
        }

        internal fun formatCooldownRemaining(remainingMs: Long): String {
            val totalSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            val mins = totalSec / 60L
            val secs = totalSec % 60L
            return when {
                mins > 0L && secs > 0L -> "$mins menit $secs detik"
                mins > 0L -> "$mins menit"
                else -> "$secs detik"
            }
        }
    }
}
