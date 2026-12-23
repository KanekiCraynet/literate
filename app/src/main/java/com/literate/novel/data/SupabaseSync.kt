package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.literate.novel.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
object SupabaseSync {
    /** Auth identities (linked Google etc.) are refreshed at most this often. */
    private const val IDENTITY_REFRESH_MS = 5 * 60 * 1000L
    /** Progress pushes coalesce per item for this long before sending. */
    private const val PROGRESS_PUSH_DEBOUNCE_MS = 700L
    /** Polling pauses this long around a progress write (anti-poll). */
    private const val PROGRESS_PUSH_PAUSE_MS = 2_000L

    var needsUsernameSetup by mutableStateOf(false)
        private set
    var isSyncingAuthProfile by mutableStateOf(false)
        private set
    var collectionOrderVersion by mutableStateOf(0L)
        private set
    var isGoogleLinked by mutableStateOf(false)
        private set
    var linkedGoogleEmail by mutableStateOf("")
        private set
    var sessionKickedMessage by mutableStateOf<String?>(null)
        private set

    /**
     * Last cloud-sync failure, observable by the UI. Sync used to swallow
     * every error (empty catch, ignored HTTP codes), so a broken schema
     * or dead backend looked exactly like a successful sync. Set on any
     * failed push/pull. Errors are tracked per operation: a later
     * step succeeding clears only its own failure, never another
     * step's. Dismissed from Profil via [clearSyncError].
     */
    var lastSyncError by mutableStateOf<String?>(null)
        private set
    var lastSyncSuccessMs by mutableStateOf(0L)
        private set
    private val syncErrors = SyncErrorTracker()
    private val failedWrites = FailedWriteRetries()
    private val pendingProgress = PendingProgressWrites()
    private val convergenceRepushGuard = ConvergenceRepushGuard(5 * 60 * 1000L)
    private val progressPushJobs = HashMap<String, kotlinx.coroutines.Job>()

    fun clearSyncError() {
        failedWrites.clear()
        // Dismissing abandons failed deletes: their markers must go
        // too, or the item stays hidden from every pull with no
        // retry left to land the delete (Greptile PR #94). The
        // cloud row may then reappear locally, which is the honest
        // outcome of abandoning the delete.
        if (pendingProgress.clearFailedDeletes() > 0) lastProgressSnapshot = ""
        lastSyncError = syncErrors.clear()
    }

    /** Account-specific sync state must not survive sign-out or a
     * different account signing in on this device. */
    private fun clearAccountSyncState() {
        failedWrites.clear()
        // Queued progress pushes belong to the old account: cancel
        // them so they cannot land under the next session.
        synchronized(progressPushJobs) {
            progressPushJobs.values.forEach { it.cancel() }
            progressPushJobs.clear()
        }
        pendingProgress.clear()
        convergenceRepushGuard.clear()
        lastSyncError = syncErrors.clear()
    }

    /** Items whose local progress write has not landed yet. */
    fun pendingProgressPushIds(itemType: String): Set<String> =
        pendingProgress.idsFor(itemType, deleted = false)

    /** Items whose local progress delete has not landed yet. */
    fun pendingProgressDeleteIds(itemType: String): Set<String> =
        pendingProgress.idsFor(itemType, deleted = true)

    /**
     * Profil retry: resend every failed write, then re-pull so failed
     * reads retry too. Resends re-register themselves, so a write
     * that fails again stays retryable and keeps its error key.
     */
    fun retrySync() {
        if (!hasSession || !isConfigured) return
        val uid = currentUserId()
        val resends = failedWrites.takeAll()
        // Never resend one account's writes under another session.
        resends.forEach { if (currentUserId() == uid) it() }
        if (resends.isEmpty()) {
            refreshCollectionsNow()
        } else {
            // Let the resends land before pulling, or the pull would
            // re-apply stale cloud state over the local changes.
            syncPauseUntilMs = maxOf(
                syncPauseUntilMs, System.currentTimeMillis() + 8_000L
            )
            scope.launch {
                kotlinx.coroutines.delay(8_100L)
                refreshCollectionsNow()
            }
        }
    }

    private fun recordSyncSuccess(op: String, generation: Long? = null) {
        // A stale write succeeding must not drop a newer write's
        // resend or clear its error.
        if (!failedWrites.recordSuccess(op, generation)) return
        lastSyncSuccessMs = System.currentTimeMillis()
        lastSyncError = syncErrors.recordSuccess(op)
    }

    private fun recordSyncHttpError(
        op: String,
        code: Int,
        body: String,
        key: String = op,
        generation: Long? = null
    ) {
        // In-flight work finishing after sign-out must not resurrect
        // the previous account's warning on the guest profile.
        if (!hasSession) return
        // A stale write failing must not record an error over the
        // newer write that superseded it.
        if (generation != null && !failedWrites.isCurrent(key, generation)) return
        val detail = parseErrorMessage(body)
        val message =
            if (detail.isNullOrBlank()) "$op gagal ($code)" else "$op gagal ($code): $detail"
        lastSyncError = syncErrors.recordError(key, message)
        android.util.Log.w("SupabaseSync", message)
    }

    private fun recordSyncException(
        op: String,
        e: Exception,
        key: String = op,
        generation: Long? = null
    ) {
        if (!hasSession) return
        if (generation != null && !failedWrites.isCurrent(key, generation)) return
        val message = "$op gagal: ${e.message ?: e.javaClass.simpleName}"
        lastSyncError = syncErrors.recordError(key, message)
        android.util.Log.w("SupabaseSync", message, e)
    }

    /** Returns true when [code] is success (and records it), else records the error. */
    private fun recordSyncResult(
        op: String,
        code: Int,
        body: String,
        key: String = op,
        generation: Long? = null
    ): Boolean =
        if (code in 200..299) {
            recordSyncSuccess(key, generation)
            true
        } else {
            recordSyncHttpError(op, code, body, key, generation)
            false
        }

    @Volatile
    private var googleIdentityId: String = ""

    fun clearSessionKickedMessage() {
        sessionKickedMessage = null
    }

    @Volatile
    private var isClaimingSession: Boolean = false
    @Volatile
    private var lastClaimedSessionMs: Long = 0L
    private val sessionGuard = SessionGuard()
    private val claimLock = Any()
    /** Claim id whose PUT has not landed yet; retries reuse it so a
     * lost response cannot leave local and cloud ids diverged. */
    @Volatile
    private var pendingClaimId: String = ""
    private val identityCheckRunning =
        java.util.concurrent.atomic.AtomicBoolean(false)
    private val sessionRecheckScheduled =
        java.util.concurrent.atomic.AtomicBoolean(false)

    private fun claimActiveDeviceSession(token: String, forceNew: Boolean = true) {
        if (token.isBlank()) return
        // Serialized: parallel claims each minted a UUID and the
        // local save order could differ from the PUT order, leaving
        // local != cloud and kicking our own session.
        synchronized(claimLock) {
            isClaimingSession = true
            lastClaimedSessionMs = System.currentTimeMillis()
            sessionGuard.reset()
            val newSessionId = if (!forceNew && pendingClaimId.isNotBlank()) {
                pendingClaimId
            } else {
                java.util.UUID.randomUUID().toString()
            }
            pendingClaimId = newSessionId
            try {
                val payload = JSONObject().apply {
                    put("data", JSONObject().apply {
                        put("active_session_id", newSessionId)
                    })
                }
                val (code, _) = requestJson(
                    method = "PUT",
                    url = "$baseUrl/auth/v1/user",
                    bearer = token,
                    body = payload.toString()
                )
                if (code in 200..299) {
                    GuestStorage.saveActiveDeviceSessionId(newSessionId)
                    pendingClaimId = ""
                    lastClaimedSessionMs = System.currentTimeMillis()
                    requestJson(
                        method = "POST",
                        url = "$baseUrl/auth/v1/logout?scope=others",
                        bearer = token
                    )
                }
            } catch (_: Exception) {
            } finally {
                isClaimingSession = false
            }
        }
    }

    @Volatile
    private var isForegroundActive: Boolean = true
    @Volatile
    private var syncPauseUntilMs: Long = 0L
    @Volatile
    private var lastCollectionsSnapshot: String = ""
    @Volatile
    private var lastProgressSnapshot: String = ""
    @Volatile
    private var progressDeleteEpoch: Long = 0L
    @Volatile
    private var realtimeSyncJob: kotlinx.coroutines.Job? = null
    /** Current adaptive poll interval; reset on foreground/local push. */
    @Volatile
    private var pollDelayMs: Long = SyncBackoff.INITIAL_MS
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val anonKey: String = BuildConfig.SUPABASE_ANON_KEY.trim()

    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && anonKey.isNotBlank()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient = SupabaseHttpClient(
        baseUrl = baseUrl,
        anonKey = anonKey,
        isConfiguredProvider = { isConfigured },
        currentAccessToken = { currentAccessToken() },
        currentUserId = { currentUserId() },
        scope = scope,
        onSessionRevoked = {
            NovelRepository.signOut()
            sessionKickedMessage = "Sesi berakhir. Silakan masuk lagi."
        }
    )
    private val authClient = SupabaseAuthClient(
        baseUrl = baseUrl,
        httpClient = httpClient,
        isConfiguredProvider = { isConfigured },
        hasSessionProvider = { hasSession },
        currentAccessToken = { currentAccessToken() },
        currentUserId = { currentUserId() },
        claimSession = { token, forceNew -> claimActiveDeviceSession(token, forceNew) },
        saveSessionForAccount = { access, refresh, uid ->
            saveSessionForAccount(access, refresh, uid)
        },
        pullFromCloud = { pullFromCloud() },
        pushProfile = { profile, generation -> pushProfileInternal(profile, generation) },
        refreshAuthIdentitiesInternal = { token -> refreshAuthIdentitiesInternal(token) },
        needsUsernameSetupProvider = { needsUsernameSetup },
        setNeedsUsernameSetup = { needsUsernameSetup = it },
        isSyncingAuthProfileProvider = { isSyncingAuthProfile },
        setSyncingAuthProfile = { isSyncingAuthProfile = it }
    )
    private val profileMediaSync = ProfileMediaSync(
        baseUrl = baseUrl,
        anonKey = anonKey,
        scope = scope,
        httpClient = httpClient,
        failedWrites = failedWrites,
        hasSessionProvider = { hasSession },
        currentAccessToken = { currentAccessToken() },
        currentUserId = { currentUserId() },
        recordResult = { op, code, body, key, generation ->
            recordSyncResult(op, code, body, key, generation)
        },
        recordException = { op, e, key, generation ->
            recordSyncException(op, e, key, generation)
        }
    )

    private val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /**
     * Save a login/signup session, dropping the previous account's
     * sync errors and failed-write retries when the uid changes
     * (including guest -> account). Token refresh keeps the same
     * uid and does not go through here.
     */
    private fun saveSessionForAccount(
        accessToken: String,
        refreshToken: String,
        userId: String
    ): Boolean {
        val previousUid = currentUserId()
        val saved = GuestStorage.saveSupabaseSession(accessToken, refreshToken, userId)
        if (saved && previousUid != userId) {
            clearAccountSyncState()
            // Switching accounts without logout locks the gate
            // (birth date owner mismatch) until the new account's
            // date loads; adult caches from the old account go
            // now. Guest -> account keeps them: a guest unlock
            // may still bind to the account.
            if (previousUid.isNotBlank() && !AgeGate.isAdult()) {
                AgeGate.purgeAdultCaches()
            }
        }
        return saved
    }

    private fun currentAccessToken(): String = GuestStorage.loadSupabaseAccessToken()
    private fun currentUserId(): String = GuestStorage.loadSupabaseUserId().trim().takeIf { uuidRegex.matches(it) } ?: ""

    val hasSession: Boolean
        get() = isConfigured && currentAccessToken().isNotBlank() && currentUserId().isNotBlank()

    /** Mirror the locked birth date to the profile row; server trigger locks it. */
    fun syncBirthDate(isoDate: String) {
        if (!hasSession) return
        val generation = failedWrites.register("Sinkron tanggal lahir") { syncBirthDate(isoDate) }
        scope.launch {
            try {
                val (code, body) = requestJson(
                    method = "PATCH",
                    url = "$baseUrl/rest/v1/profiles?user_id=eq.${currentUserId()}",
                    bearer = currentAccessToken(),
                    prefer = "return=minimal",
                    body = JSONObject().put("birth_date", isoDate).toString()
                )
                recordSyncResult("Sinkron tanggal lahir", code, body, generation = generation)
            } catch (e: Exception) {
                recordSyncException("Sinkron tanggal lahir", e, generation = generation)
            }
        }
    }

    // Auth flows live in SupabaseAuthClient; these delegates keep
    // the public SupabaseSync API unchanged.
    suspend fun checkUsernameAvailable(username: String, excludeSelf: Boolean = false): Result<Boolean> =
        authClient.checkUsernameAvailable(username, excludeSelf)

    suspend fun resolveEmailByUsername(identifier: String, password: String = ""): Result<String> =
        authClient.resolveEmailByUsername(identifier, password)

    suspend fun sendPasswordReset(email: String): Result<String> =
        authClient.sendPasswordReset(email)

    suspend fun signUp(fullName: String, username: String, email: String, password: String): Result<AuthOutcome> =
        authClient.signUp(fullName, username, email, password)

    suspend fun signIn(identifier: String, password: String): Result<AuthOutcome> =
        authClient.signIn(identifier, password)

    suspend fun sendEmailOtp(email: String, useAlias: Boolean = true): Result<String> =
        authClient.sendEmailOtp(email, useAlias)

    suspend fun verifyEmailOtpAndCompleteLogin(
        email: String,
        otpCode: String
    ): Result<AuthOutcome> = authClient.verifyEmailOtpAndCompleteLogin(email, otpCode)

    suspend fun requestEmailChange(newEmail: String): Result<String> =
        authClient.requestEmailChange(newEmail)

    suspend fun verifyEmailChangeOtp(
        newEmail: String,
        otpCode: String
    ): Result<String> = authClient.verifyEmailChangeOtp(newEmail, otpCode)

    suspend fun checkEmailChangeConfirmed(newEmail: String): Result<String> =
        authClient.checkEmailChangeConfirmed(newEmail)

    fun buildOAuthUrl(provider: String): String = authClient.buildOAuthUrl(provider)

    suspend fun completeOAuthFromUri(uri: android.net.Uri): Result<Boolean> =
        authClient.completeOAuthFromUri(uri)

    suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String? = null): Result<Boolean> =
        authClient.signInWithGoogleIdToken(idToken, rawNonce)

    suspend fun refreshAuthIdentities() = withContext(Dispatchers.IO) {
        if (!isConfigured || !hasSession) return@withContext
        refreshAuthIdentitiesInternal(currentAccessToken())
    }

    private suspend fun refreshAuthIdentitiesInternal(token: String) {
        if (token.isBlank()) return
        // One check at a time: foreground return starts the poll
        // loop and an immediate refresh together, and parallel
        // checks used to count one transient mismatch twice.
        if (!identityCheckRunning.compareAndSet(false, true)) return
        try {
            val (code, body) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = token
            )
            // 401 here means the access token expired and the
            // refresh attempt inside requestJson did not produce a
            // usable token. That is transient (network, 5xx, rate
            // limit) unless the refresh grant itself was rejected,
            // which refreshAccessTokenSync already handles as a
            // revoked session. Never kick on this alone: after a
            // night idle this path logged the user out on any
            // flaky network.
            if (code !in 200..299) return
            val userObj = JSONObject(body)
            val authEmail = userObj.optString("email", "").trim()
            val cloudSessionId = userObj.optJSONObject("user_metadata")
                ?.optString("active_session_id", "").orEmpty().trim()
            val localSessionId = GuestStorage.loadActiveDeviceSessionId().trim()
            if (isClaimingSession) return
            val inClaimGrace = (System.currentTimeMillis() - lastClaimedSessionMs) < 15_000L
            if (!inClaimGrace && pendingClaimId.isNotBlank() &&
                System.currentTimeMillis() - lastClaimedSessionMs >= 60_000L
            ) {
                // A login claim whose PUT failed or whose response
                // was lost: reconcile it before adopting or
                // rejecting the cloud id, or the previous device
                // stays signed in sharing this id (Greptile P1).
                // Retrying the same pending id is idempotent and
                // reaches logout?scope=others once it lands.
                claimActiveDeviceSession(token, forceNew = false)
                return
            }
            if (!inClaimGrace) {
                when (sessionGuard.observe(
                    cloudSessionId, localSessionId,
                    System.currentTimeMillis()
                )) {
                    SessionGuard.Decision.KICK -> {
                        GuestStorage.saveActiveDeviceSessionId("")
                        withContext(Dispatchers.Main) {
                            NovelRepository.signOut()
                            sessionKickedMessage = "Akun Anda telah masuk di perangkat lain. Perangkat ini otomatis keluar."
                        }
                        return
                    }
                    SessionGuard.Decision.ADOPT_CLOUD ->
                        GuestStorage.saveActiveDeviceSessionId(cloudSessionId)
                    SessionGuard.Decision.KEEP -> {
                        if (cloudSessionId.isBlank() && localSessionId.isBlank()) {
                            claimActiveDeviceSession(token, forceNew = false)
                        } else if (cloudSessionId.isNotBlank() &&
                            localSessionId.isNotBlank() &&
                            cloudSessionId != localSessionId
                        ) {
                            // First sighting of a foreign id: recheck
                            // after the confirm window instead of
                            // waiting for the next poll cycle.
                            scheduleSessionRecheck()
                        }
                    }
                }
            }
            val identities = userObj.optJSONArray("identities")

            var foundGoogleId = ""
            var foundGoogleEmail = ""
            var hasEmailProvider = false
            if (identities != null) {
                for (i in 0 until identities.length()) {
                    val idObj = identities.optJSONObject(i) ?: continue
                    val provider = idObj.optString("provider", "")
                    if (provider == "google") {
                        foundGoogleId = idObj.optString("id", "")
                        foundGoogleEmail = idObj.optJSONObject("identity_data")?.optString("email", "").orEmpty().trim()
                    } else if (provider == "email") {
                        hasEmailProvider = true
                    }
                }
            }

            withContext(Dispatchers.Main) {
                isGoogleLinked = foundGoogleId.isNotBlank()
                linkedGoogleEmail = foundGoogleEmail
                googleIdentityId = foundGoogleId

                val cur = NovelRepository.userProfile
                if (hasEmailProvider && authEmail.isNotBlank() && !authEmail.contains("+literate@", ignoreCase = true)) {
                    if (!cur.email.equals(authEmail, ignoreCase = true)) {
                        NovelRepository.updateUserProfile(cur.name, cur.username, authEmail, cur.bio)
                    }
                } else if (!hasEmailProvider && foundGoogleEmail.isNotBlank() &&
                    cur.email.equals(foundGoogleEmail, ignoreCase = true)
                ) {
                    NovelRepository.updateUserProfile(cur.name, cur.username, "", cur.bio)
                }
            }
        } catch (_: Exception) {
        } finally {
            identityCheckRunning.set(false)
        }
    }

    /** Recheck a first-seen foreign session id once the guard's
     * confirm window has passed; a real foreign login is then
     * kicked without waiting for the next poll cycle. */
    private fun scheduleSessionRecheck() {
        if (!sessionRecheckScheduled.compareAndSet(false, true)) return
        scope.launch {
            kotlinx.coroutines.delay(SessionGuard.CONFIRM_MS + 5_000L)
            // Clear before running: if this check sees a different
            // foreign id and starts a new confirm window, its own
            // scheduleSessionRecheck call must not be dropped
            // (Greptile P2).
            sessionRecheckScheduled.set(false)
            if (hasSession) refreshAuthIdentitiesInternal(currentAccessToken())
        }
    }

    suspend fun unbindGoogleIdentity(): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured || !hasSession) {
            return@withContext Result.failure(IllegalStateException("Sesi login tidak ditemukan."))
        }
        try {
            val token = currentAccessToken()
            val (uCode, uBody) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = token
            )
            if (uCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Gagal memeriksa tautan akun Google."))
            }
            val userObj = JSONObject(uBody)
            val identities = userObj.optJSONArray("identities")
            var gId = ""
            val count = identities?.length() ?: 0
            if (identities != null) {
                for (i in 0 until count) {
                    val idObj = identities.optJSONObject(i) ?: continue
                    if (idObj.optString("provider") == "google") {
                        gId = idObj.optString("id", "")
                        break
                    }
                }
            }
            if (gId.isBlank()) {
                withContext(Dispatchers.Main) {
                    isGoogleLinked = false
                    linkedGoogleEmail = ""
                    googleIdentityId = ""
                }
                return@withContext Result.failure(IllegalStateException("Akun Google tidak tertaut."))
            }
            if (count <= 1) {
                return@withContext Result.failure(
                    IllegalStateException("Tambahkan email terlebih dahulu sebelum melepas akun Google agar akun tetap bisa diakses.")
                )
            }
            val (dCode, dBody) = requestJson(
                method = "DELETE",
                url = "$baseUrl/auth/v1/user/identities/$gId",
                bearer = token
            )
            if (dCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException(parseErrorMessage(dBody) ?: "Gagal melepas akun Google ($dCode)")
                )
            }
            withContext(Dispatchers.Main) {
                isGoogleLinked = false
                linkedGoogleEmail = ""
                googleIdentityId = ""
            }
            Result.success("Akun Google berhasil dilepas (unbind).")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun completeUsernameSetup(newUsername: String, displayName: String): Result<Unit> = withContext(Dispatchers.IO) {
        val clean = newUsername.trim().removePrefix("@").lowercase()
        if (clean.length < 3) return@withContext Result.failure(IllegalStateException("Username minimal 3 karakter."))
        val avail = checkUsernameAvailable(clean, excludeSelf = true)
        if (avail.getOrNull() != true) {
            return@withContext Result.failure(IllegalStateException(avail.exceptionOrNull()?.message ?: "Username sudah dipakai."))
        }
        val email = NovelRepository.userProfile.email
        val finalName = displayName.trim().ifBlank { NovelRepository.userProfile.name }
        val nowMs = System.currentTimeMillis()
        val updatedProfile = NovelRepository.userProfile.copy(
            name = finalName,
            username = "@$clean",
            email = email,
            usernameUpdatedAtMs = nowMs
        )
        val pushRes = pushProfileInternal(updatedProfile)
        if (pushRes.isFailure) {
            return@withContext Result.failure(
                pushRes.exceptionOrNull() ?: IllegalStateException("Gagal menyimpan username ke database.")
            )
        }
        try {
            val token = currentAccessToken()
            if (token.isNotBlank()) {
                val metaPayload = JSONObject().apply {
                    put("data", JSONObject().apply {
                        put("full_name", finalName)
                        put("username", "@$clean")
                        put("username_confirmed", true)
                    })
                }
                requestJson(
                    method = "PUT",
                    url = "$baseUrl/auth/v1/user",
                    bearer = token,
                    body = metaPayload.toString()
                )
            }
        } catch (_: Exception) {
        }
        withContext(Dispatchers.Main) {
            NovelRepository.updateUserProfile(finalName, "@$clean", email, NovelRepository.userProfile.bio)
            needsUsernameSetup = false
        }
        Result.success(Unit)
    }

    fun signOut() {
        val token = currentAccessToken()
        clearAccountSyncState()
        AgeGate.clearOnLogout()
        GuestStorage.clearSupabaseSession()
        if (!isConfigured || token.isBlank()) return
        scope.launch {
            try {
                requestJson(
                    method = "POST",
                    url = "$baseUrl/auth/v1/logout",
                    bearer = token,
                    body = "{}"
                )
            } catch (_: Exception) {
            }
        }
    }

    fun pushProfile(profile: UserProfile) {
        if (!hasSession) return
        val generation = failedWrites.register("Sinkron profil") { pushProfile(profile) }
        scope.launch {
            pushProfileInternal(profile, generation).onFailure { e ->
                recordSyncException(
                    "Sinkron profil", e as? Exception ?: Exception(e),
                    generation = generation
                )
            }
        }
    }

    fun pushProfileMedia(isAvatar: Boolean, localPath: String) =
        profileMediaSync.pushProfileMedia(isAvatar, localPath)

    private fun downloadMediaToLocal(url: String, filePrefix: String): String =
        profileMediaSync.downloadMediaToLocal(url, filePrefix)

    fun setForegroundActive(active: Boolean) {
        isForegroundActive = active
        if (active) {
            // Coming back to the app is the moment fresh data matters:
            // poll promptly again instead of waiting out the idle cap.
            pollDelayMs = SyncBackoff.INITIAL_MS
            if (hasSession) {
                startRealtimeCollectionSync()
                refreshCollectionsNow()
            }
        }
    }

    fun startRealtimeCollectionSync() {
        if (!isConfigured || realtimeSyncJob?.isActive == true) return
        realtimeSyncJob = scope.launch {
            var lastIdentityRefreshMs = 0L
            while (true) {
                var changed = false
                var failed = false
                if (hasSession && isForegroundActive && System.currentTimeMillis() >= syncPauseUntilMs) {
                    val uid = currentUserId()
                    val token = currentAccessToken()
                    val now = System.currentTimeMillis()
                    // Identities change rarely; the old loop refreshed
                    // them every 4 seconds.
                    if (now - lastIdentityRefreshMs >= IDENTITY_REFRESH_MS) {
                        refreshAuthIdentitiesInternal(token)
                        lastIdentityRefreshMs = now
                    }
                    val snapshotBefore = lastCollectionsSnapshot + "|" + lastProgressSnapshot
                    val pullOk = pullCloudCollectionsAndProgress(
                        uid, token, forceApplyCollections = false
                    )
                    changed = snapshotBefore != lastCollectionsSnapshot + "|" + lastProgressSnapshot
                    // This cycle's combined result decides backoff;
                    // a standing error from another operation must
                    // not mark a healthy pull as failed (or vice versa).
                    failed = !pullOk
                }
                pollDelayMs = SyncBackoff.nextDelayMs(pollDelayMs, changed, failed)
                kotlinx.coroutines.delay(pollDelayMs)
            }
        }
    }

    fun refreshCollectionsNow() {
        if (!hasSession || !isConfigured) return
        scope.launch {
            val token = currentAccessToken()
            refreshAuthIdentitiesInternal(token)
            if (System.currentTimeMillis() >= syncPauseUntilMs) {
                pullCloudCollectionsAndProgress(currentUserId(), token, forceApplyCollections = false)
            }
        }
    }

    fun pushCollectionItem(
        itemType: String,
        itemId: String,
        title: String,
        coverUrl: String,
        bookshelf: BookshelfType?,
        sortOrder: Int = 0
    ) {
        if (!hasSession) return
        // Device-local recovery entry: never disclose to cloud,
        // including dismissal deletes.
        if (itemId.startsWith("legacy_offline__")) return
        if (bookshelf == null) {
            // Separate resends per delete: if the collection delete
            // lands but the progress delete fails, retry must resend
            // only the progress delete. One combined resend under the
            // progress key would delete a shelf the user restored in
            // the meantime (restoring replaces only the collection key).
            deleteCollectionCloud(itemType, itemId)
            deleteReadingProgress(itemType, itemId)
            return
        }
        val key = "collection:$itemType:$itemId"
        val generation = failedWrites.register(key) {
            pushCollectionItem(itemType, itemId, title, coverUrl, bookshelf, sortOrder)
        }
        syncPauseUntilMs = System.currentTimeMillis() + 2000L
        scope.launch {
            try {
                syncPauseUntilMs = System.currentTimeMillis() + 2000L
                val payload = JSONObject().apply {
                    put("user_id", currentUserId())
                    put("item_type", itemType)
                    put("item_id", itemId)
                    put("title", title)
                    put("cover_url", coverUrl)
                    put("bookshelf", bookshelf.name)
                    put("sort_order", sortOrder)
                }
                val (code, body) = requestJson(
                    method = "POST",
                    url = "$baseUrl/rest/v1/collections?on_conflict=user_id,item_type,item_id",
                    bearer = currentAccessToken(),
                    prefer = "resolution=merge-duplicates",
                    body = payload.toString()
                )
                recordSyncResult(
                    "Sinkron koleksi", code, body,
                    key = key, generation = generation
                )
                lastCollectionsSnapshot = ""
                pollDelayMs = SyncBackoff.INITIAL_MS
            } catch (e: Exception) {
                recordSyncException(
                    "Sinkron koleksi", e, key = key, generation = generation
                )
            }
        }
    }

    /** Collection-row delete only; its resend never touches progress. */
    private fun deleteCollectionCloud(itemType: String, itemId: String) {
        if (!hasSession) return
        val key = "collection:$itemType:$itemId"
        val generation = failedWrites.register(key) {
            deleteCollectionCloud(itemType, itemId)
        }
        syncPauseUntilMs = System.currentTimeMillis() + 2000L
        scope.launch {
            try {
                syncPauseUntilMs = System.currentTimeMillis() + 2000L
                val encType = java.net.URLEncoder.encode(itemType, "UTF-8")
                val encId = java.net.URLEncoder.encode(itemId, "UTF-8")
                val (code, body) = requestJson(
                    method = "DELETE",
                    url = "$baseUrl/rest/v1/collections?user_id=eq.${currentUserId()}&item_type=eq.$encType&item_id=eq.$encId",
                    bearer = currentAccessToken()
                )
                recordSyncResult(
                    "Hapus koleksi cloud", code, body,
                    key = key, generation = generation
                )
                lastCollectionsSnapshot = ""
                pollDelayMs = SyncBackoff.INITIAL_MS
            } catch (e: Exception) {
                recordSyncException(
                    "Hapus koleksi cloud", e, key = key, generation = generation
                )
            }
        }
    }

    @Volatile
    private var lastLocalOrderEditMs = 0L

    fun pushCollectionOrder(orderedKeys: List<String>) {
        lastLocalOrderEditMs = System.currentTimeMillis()
        if (!hasSession || !isConfigured) return
        val generation = failedWrites.register("Sinkron urutan koleksi") {
            pushCollectionOrder(orderedKeys)
        }
        syncPauseUntilMs = System.currentTimeMillis() + 8000L
        scope.launch {
            try {
                syncPauseUntilMs = System.currentTimeMillis() + 8000L
                val uid = currentUserId()
                val token = currentAccessToken()
                if (uid.isBlank() || token.isBlank()) return@launch
                coroutineScope {
                    orderedKeys.filterNot {
                        it.drop(2).startsWith("legacy_offline__")
                    }.mapIndexedNotNull { idx, key ->
                        val itemType = when {
                            key.startsWith("c_") -> "comic"
                            key.startsWith("n_") -> "novel"
                            else -> return@mapIndexedNotNull null
                        }
                        val itemId = key.drop(2)
                        if (itemId.isBlank() ||
                            itemId.startsWith("legacy_offline__")
                        ) return@mapIndexedNotNull null
                        async {
                            val encType = java.net.URLEncoder.encode(itemType, "UTF-8")
                            val encId = java.net.URLEncoder.encode(itemId, "UTF-8")
                            val body = JSONObject().apply { put("sort_order", idx) }.toString()
                            requestJson(
                                method = "PATCH",
                                url = "$baseUrl/rest/v1/collections?user_id=eq.$uid&item_type=eq.$encType&item_id=eq.$encId",
                                bearer = token,
                                body = body
                            )
                        }
                    }.awaitAll().firstOrNull { it.first !in 200..299 }?.let { (code, body) ->
                        recordSyncHttpError(
                            "Sinkron urutan koleksi", code, body,
                            generation = generation
                        )
                    } ?: recordSyncSuccess("Sinkron urutan koleksi", generation)
                }
                lastCollectionsSnapshot = ""
                pollDelayMs = SyncBackoff.INITIAL_MS
            } catch (e: Exception) {
                recordSyncException("Sinkron urutan koleksi", e, generation = generation)
            } finally {
                syncPauseUntilMs = System.currentTimeMillis() + 2000L
            }
        }
    }

    fun notifyCollectionChanged() {
        collectionOrderVersion++
    }

    /**
     * Anti-poll pause after a progress write: collections already
     * paused polling for 2s, progress did not, so a poll could pull
     * the pre-push cloud row and overwrite the chapter just read.
     * Never shorten an existing pause (retrySync sets a longer one).
     */
    private fun pausePollingForProgressWrite(extraMs: Long = 0L) {
        syncPauseUntilMs = maxOf(
            syncPauseUntilMs,
            System.currentTimeMillis() + PROGRESS_PUSH_PAUSE_MS + extraMs
        )
    }

    fun deleteReadingProgress(itemType: String, itemId: String) {
        if (itemId.startsWith("legacy_offline__")) return
        collectionOrderVersion++
        val key = "progress:$itemType:$itemId"
        // A debounced push for this item must not resurrect the row
        // after the delete lands.
        synchronized(progressPushJobs) { progressPushJobs.remove(key)?.cancel() }
        if (!hasSession) return
        val generation = failedWrites.register(key) {
            deleteReadingProgress(itemType, itemId)
        }
        pendingProgress.mark(key, generation, deleted = true)
        pausePollingForProgressWrite()
        val uid = currentUserId()
        scope.launch {
            var deleted = false
            try {
                val encType = java.net.URLEncoder.encode(itemType, "UTF-8")
                val encId = java.net.URLEncoder.encode(itemId, "UTF-8")
                val (code, body) = requestJson(
                    method = "DELETE",
                    url = "$baseUrl/rest/v1/reading_progress?user_id=eq.$uid&item_type=eq.$encType&item_id=eq.$encId",
                    bearer = currentAccessToken()
                )
                deleted = recordSyncResult(
                    "Hapus progres cloud", code, body,
                    key = key, generation = generation
                )
            } catch (e: Exception) {
                recordSyncException(
                    "Hapus progres cloud", e, key = key,
                    generation = generation
                )
            } finally {
                // On failure the cloud row still exists and the
                // delete stays in failedWrites for retry: keep the
                // marker so pulls do not resurrect the progress
                // meanwhile. A newer local write (push) or the
                // retry's own marker replaces it.
                if (deleted) {
                    progressDeleteEpoch++
                    if (pendingProgress.clearIfCurrent(key, generation)) {
                        lastProgressSnapshot = ""
                    }
                } else if (!failedWrites.isCurrent(key, generation)) {
                    // Dismissed while running: no retry stands, so
                    // the marker must not block pulls forever.
                    if (pendingProgress.clearIfCurrent(key, generation)) {
                        lastProgressSnapshot = ""
                    }
                } else {
                    pendingProgress.markDeleteFailed(key, generation)
                }
                pausePollingForProgressWrite()
            }
        }
    }

    fun pushReadingProgress(
        itemType: String,
        itemId: String,
        currentChapter: Int,
        totalChapters: Int,
        scrollItemIndex: Int = 0,
        scrollOffset: Int = 0,
        clientUpdatedAtMs: Long = System.currentTimeMillis(),
        isConvergenceRepush: Boolean = false
    ) {
        if (!hasSession) return
        if (itemId.startsWith("legacy_offline__")) return
        val key = "progress:$itemType:$itemId"
        if (isConvergenceRepush && !convergenceRepushGuard.shouldAttempt(
                key, clientUpdatedAtMs, System.currentTimeMillis()
            )
        ) return
        val generation = failedWrites.register(key) {
            pushReadingProgress(
                itemType, itemId, currentChapter, totalChapters,
                scrollItemIndex, scrollOffset, clientUpdatedAtMs
            )
        }
        pendingProgress.mark(key, generation, deleted = false)
        pausePollingForProgressWrite(PROGRESS_PUSH_DEBOUNCE_MS)
        // Debounce per item: flipping chapters quickly used to fire
        // one upsert per chapter, racing each other and the poll
        // loop. Only the latest value is sent; the pending marker
        // above protects it from pulls until it lands. A resend
        // keeps the original client stamp, so a retry cannot pose
        // as newer than a write from another device.
        val job = scope.launch {
            kotlinx.coroutines.delay(PROGRESS_PUSH_DEBOUNCE_MS)
            try {
                val uid = currentUserId()
                val token = currentAccessToken()
                val payload = JSONObject().apply {
                    put("user_id", uid)
                    put("item_type", itemType)
                    put("item_id", itemId)
                    put("current_chapter", currentChapter)
                    put("total_chapters", totalChapters)
                    put("scroll_item_index", scrollItemIndex)
                    put("scroll_offset", scrollOffset)
                    put("last_read_at", formatCloudTimestampMs(clientUpdatedAtMs))
                }
                val (code, body) = requestJson(
                    method = "POST",
                    url = "$baseUrl/rest/v1/reading_progress?on_conflict=user_id,item_type,item_id",
                    bearer = token,
                    prefer = "resolution=merge-duplicates",
                    body = payload.toString()
                )
                recordSyncResult(
                    "Sinkron progres baca", code, body,
                    key = key, generation = generation
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                recordSyncException(
                    "Sinkron progres baca", e, key = key,
                    generation = generation
                )
            } finally {
                // A cancelled (superseded) job must not clear the
                // newer write's marker or extend the pause for it;
                // clearIfCurrent scopes both to this generation.
                if (pendingProgress.clearIfCurrent(key, generation)) {
                    // A poll during the pending window may have
                    // cached a cloud snapshot it was not allowed
                    // to apply; without invalidation the unchanged
                    // snapshot would skip the merge forever and a
                    // newer cloud row would stay hidden.
                    lastProgressSnapshot = ""
                    pausePollingForProgressWrite()
                }
                synchronized(progressPushJobs) {
                    if (progressPushJobs[key]?.isActive != true) {
                        progressPushJobs.remove(key)
                    }
                }
            }
        }
        synchronized(progressPushJobs) {
            progressPushJobs.put(key, job)?.cancel()
        }
    }

    fun pushSettings(
        appSettings: AppSettings,
        notificationSettings: NotificationSettings,
        privacySettings: PrivacySettings
    ) {
        if (!hasSession) return
        val generation = failedWrites.register("Sinkron pengaturan") {
            pushSettings(appSettings, notificationSettings, privacySettings)
        }
        scope.launch {
            try {
                val uid = currentUserId()
                val token = currentAccessToken()
                val payload = JSONObject().apply {
                    put("user_id", uid)
                    put("app_settings_json", JSONObject().apply {
                        put("appTheme", appSettings.appTheme)
                        put("customFontName", appSettings.customFontName)
                        put("customFontPath", appSettings.customFontPath)
                        put("readerFontStyle", appSettings.readerFontStyle)
                        put("fullscreenReader", appSettings.fullscreenReader)
                        put("keepScreenOn", appSettings.keepScreenOn)
                        put("autoTranslateId", appSettings.autoTranslateId)
                        put("autoPreloadNext", appSettings.autoPreloadNext)
                        put("autoNextChapterScroll", appSettings.autoNextChapterScroll)
                    })
                    put("notification_settings_json", JSONObject().apply {
                        put("appNotification", notificationSettings.appNotification)
                        put("emailNotification", notificationSettings.emailNotification)
                        put("newChapter", notificationSettings.newChapter)
                        put("novelRecommendation", notificationSettings.novelRecommendation)
                        put("readingReminder", notificationSettings.readingReminder)
                        put("appUpdate", notificationSettings.appUpdate)
                        put("quietTimeEnabled", notificationSettings.quietTimeEnabled)
                        put("quietTimeRange", notificationSettings.quietTimeRange)
                    })
                    put("privacy_settings_json", JSONObject().apply {
                        put("profileVisibility", privacySettings.profileVisibility)
                        put("showLibrary", privacySettings.showLibrary)
                        put("showReadingProgress", privacySettings.showReadingProgress)
                    })
                }
                val (code, body) = requestJson(
                    method = "POST",
                    url = "$baseUrl/rest/v1/user_settings?on_conflict=user_id",
                    bearer = token,
                    prefer = "resolution=merge-duplicates",
                    body = payload.toString()
                )
                recordSyncResult("Sinkron pengaturan", code, body, generation = generation)
            } catch (e: Exception) {
                recordSyncException("Sinkron pengaturan", e, generation = generation)
            }
        }
    }

    private suspend fun pullFromCloud(): Boolean {
        val uid = currentUserId()
        val token = currentAccessToken()
        if (uid.isBlank() || token.isBlank()) return false
        try {
            val (pCode, pBody) = requestJson(
                method = "GET",
                url = "$baseUrl/rest/v1/profiles?user_id=eq.$uid&select=*&limit=1",
                bearer = token
            )
            if (pCode in 200..299) {
                val arr = JSONArray(pBody)
                if (arr.length() > 0) {
                    val obj = arr.getJSONObject(0)
                    val favArr = obj.optJSONArray("favorite_genres")
                    val genres = buildList {
                        if (favArr != null) {
                            for (i in 0 until favArr.length()) {
                                val g = favArr.optString(i, "")
                                if (g.isNotBlank()) add(g)
                            }
                        }
                    }
                    val serverBirthDate = obj.optString("birth_date", "").trim()
                    if (serverBirthDate.isNotBlank() && serverBirthDate != "null") {
                        AgeGate.applyServerBirthDate(serverBirthDate, uid)
                    } else {
                        AgeGate.bindGuestToAccount(uid)?.let { syncBirthDate(it) }
                    }
                    val cloudUsername = obj.optString("username", "").trim()
                    val usernameUpdatedAtRaw = obj.optString("username_updated_at", "").trim()
                    val hasCustomUsername = usernameUpdatedAtRaw.isNotBlank() &&
                        usernameUpdatedAtRaw != "null" &&
                        cloudUsername.isNotBlank() &&
                        cloudUsername != "@guest"
                    android.util.Log.d(
                        "SupabaseSync",
                        "pullFromCloud uid=$uid user=$cloudUsername updatedAt=$usernameUpdatedAtRaw hasCustom=$hasCustomUsername"
                    )
                    val avatarUrl = obj.optString("avatar_url", "").trim().let { if (it == "null") "" else it }
                    val bannerUrl = obj.optString("banner_url", "").trim().let { if (it == "null") "" else it }
                    val localAvatarPath = downloadMediaToLocal(avatarUrl, "cloud_avatar_${uid}")
                    val localBannerPath = downloadMediaToLocal(bannerUrl, "cloud_banner_${uid}")
                    val musicObj = obj.optJSONObject("profile_music_json")
                    val cloudMusic = musicObj?.let { m ->
                        val vid = m.optString("videoId", "")
                        if (vid.isBlank()) null
                        else {
                            val startSec = m.optInt("startSeconds", 0)
                            ProfileMusicTrack(
                                videoId = vid,
                                title = m.optString("title", ""),
                                artist = m.optString("artist", ""),
                                thumbnailUrl = m.optString("thumbnailUrl", ""),
                                durationText = m.optString("durationText", "3:00"),
                                durationSeconds = m.optInt("durationSeconds", 180),
                                startSeconds = startSec,
                                provider = m.optString("provider", ""),
                                trackId = m.optString("trackId", ""),
                                previewUrl = m.optString("previewUrl", ""),
                                lyricOffsetMs = m.optLong("lyricOffsetMs", startSec * 1000L)
                            )
                        }
                    }
                    withContext(Dispatchers.Main) {
                        NovelRepository.applyCloudProfile(
                            name = obj.optString("name", ""),
                            username = cloudUsername,
                            email = obj.optString("email", ""),
                            bio = obj.optString("bio", ""),
                            favoriteGenres = genres,
                            uid = obj.optLong("uid", 80000001L),
                            cloudAvatarColor = obj.optLong("avatar_color", 0L),
                            cloudBannerColor = obj.optLong("banner_color", 0L)
                        )
                        NovelRepository.applyCloudProfileMedia(localAvatarPath, localBannerPath)
                        NovelRepository.applyCloudProfileMusic(cloudMusic)
                    }
                    pullCloudSettings(uid, token)
                    pullCloudCollectionsAndProgress(uid, token)
                    recordSyncSuccess("Tarik profil cloud")
                    return hasCustomUsername
                }
            } else {
                recordSyncHttpError("Tarik profil cloud", pCode, pBody)
            }
        } catch (e: Exception) {
            recordSyncException("Tarik profil cloud", e)
        }
        return false
    }

    private suspend fun pullCloudSettings(uid: String, token: String) {
        try {
            val (sCode, sBody) = requestJson(
                method = "GET",
                url = "$baseUrl/rest/v1/user_settings?user_id=eq.$uid" +
                    "&select=app_settings_json,notification_settings_json,privacy_settings_json&limit=1",
                bearer = token
            )
            if (sCode !in 200..299) {
                recordSyncHttpError("Tarik pengaturan cloud", sCode, sBody)
                return
            }
            val arr = JSONArray(sBody)
            if (arr.length() == 0) return
            val obj = arr.getJSONObject(0)
            val appObj = obj.optJSONObject("app_settings_json")
            val notifObj = obj.optJSONObject("notification_settings_json")
            val privObj = obj.optJSONObject("privacy_settings_json")

            val rawCloudFontPath = appObj?.optString("customFontPath", "") ?: ""
            val validCloudFontPath = if (rawCloudFontPath.isNotBlank()) {
                val f = java.io.File(rawCloudFontPath)
                if (f.exists() && LiterateCache.isSafeLocalMediaFile(f)) rawCloudFontPath else ""
            } else ""
            val app = AppSettings(
                appTheme = appObj?.optString("appTheme", "AMOLED")?.ifBlank { "AMOLED" } ?: "AMOLED",
                customFontName = if (validCloudFontPath.isNotBlank()) (appObj?.optString("customFontName", "") ?: "") else "",
                customFontPath = validCloudFontPath,
                readerFontStyle = (appObj?.optString("readerFontStyle", "SANS")?.ifBlank { "SANS" } ?: "SANS").let {
                    if (it == "CUSTOM" && validCloudFontPath.isBlank()) "SANS" else it
                },
                autoNextChapterScroll = appObj?.optBoolean("autoNextChapterScroll", true) ?: true,
                fullscreenReader = appObj?.optBoolean("fullscreenReader", true) ?: true,
                keepScreenOn = appObj?.optBoolean("keepScreenOn", true) ?: true,
                autoTranslateId = appObj?.optBoolean("autoTranslateId", true) ?: true,
                autoPreloadNext = appObj?.optBoolean("autoPreloadNext", true) ?: true
            )
            val notif = NotificationSettings(
                appNotification = notifObj?.optBoolean("appNotification", true) ?: true,
                emailNotification = notifObj?.optBoolean("emailNotification", false) ?: false,
                newChapter = notifObj?.optBoolean("newChapter", true) ?: true,
                novelRecommendation = notifObj?.optBoolean("novelRecommendation", true) ?: true,
                readingReminder = notifObj?.optBoolean("readingReminder", false) ?: false,
                appUpdate = notifObj?.optBoolean("appUpdate", true) ?: true,
                quietTimeEnabled = notifObj?.optBoolean("quietTimeEnabled", false) ?: false,
                quietTimeRange = notifObj?.optString("quietTimeRange", "22:00 - 07:00")?.ifBlank { "22:00 - 07:00" } ?: "22:00 - 07:00"
            )
            val priv = PrivacySettings(
                profileVisibility = privObj?.optString("profileVisibility", "Publik")?.ifBlank { "Publik" } ?: "Publik",
                showLibrary = privObj?.optBoolean("showLibrary", true) ?: true,
                showReadingProgress = privObj?.optBoolean("showReadingProgress", true) ?: true
            )
            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudSettings(app, notif, priv)
            }
            recordSyncSuccess("Tarik pengaturan cloud")
        } catch (e: Exception) {
            recordSyncException("Tarik pengaturan cloud", e)
        }
    }

    private suspend fun syncCollectionsFromCloudInternal(
        uid: String,
        token: String,
        forceApply: Boolean = false
    ): Pair<List<ComicItem>, Boolean> {
        val comicItems = mutableListOf<ComicItem>()
        try {
            // Keyset-paged pull (see PullPagination): only the
            // columns read below; display order is restored after.
            var pageError: Pair<Int, String>? = null
            val fetched = PullPagination.collect(
                idOf = { row -> row?.optLong("id", -1L) ?: -1L }
            ) { afterId, limit ->
                val (code, body) = requestJson(
                    method = "GET",
                    url = "$baseUrl/rest/v1/collections?user_id=eq.$uid" +
                        "&select=id,item_type,item_id,title,cover_url,sort_order,bookshelf,updated_at" +
                        "&order=id.asc&limit=$limit" +
                        (afterId?.let { "&id=gt.$it" } ?: ""),
                    bearer = token
                )
                if (code !in 200..299) {
                    pageError = code to body
                    null
                } else {
                    val arr = JSONArray(body)
                    // Keep nulls: page size must reflect the server
                    // row count, not the parseable subset.
                    (0 until arr.length()).map { arr.optJSONObject(it) }
                }
            }
            if (fetched == null) {
                val error = pageError
                if (error != null) {
                    recordSyncHttpError("Tarik koleksi cloud", error.first, error.second)
                } else {
                    recordSyncException(
                        "Tarik koleksi cloud",
                        IllegalStateException(
                            "Koleksi cloud melebihi batas ${PullPagination.MAX_ROWS} baris"
                        )
                    )
                }
                return comicItems to false
            }

            // Restore display order (was the server order before
            // keyset paging): sort_order, then newest first.
            val rows = fetched.sortedWith(
                compareBy<JSONObject?> { it?.optInt("sort_order", 0) ?: 0 }
                    .thenByDescending {
                        parseCloudTimestampMs(it?.optString("updated_at", "") ?: "")
                    }
                    .thenBy { it?.optLong("id", 0L) ?: 0L }
            )

            val novelItems = mutableListOf<Triple<String, String, String>>()
            val novelShelves = mutableMapOf<String, BookshelfType>()
            val comicShelves = mutableMapOf<String, BookshelfType>()
            val orderedKeys = mutableListOf<String>()
            val snapshotBuilder = StringBuilder()

            for ((i, row) in rows.withIndex()) {
                val obj = row ?: continue
                val itemType = obj.optString("item_type", "")
                val itemId = PullFieldCaps.itemIdOrNull(
                    obj.optString("item_id", "")
                ) ?: continue
                val title = PullFieldCaps.title(
                    obj.optString("title", "")
                )
                val coverUrl = PullFieldCaps.coverUrl(
                    obj.optString("cover_url", "")
                )
                val sortOrder = obj.optInt("sort_order", i)
                val shelfStr = obj.optString("bookshelf", "").trim()
                val shelf = BookshelfType.entries.find { it.name == shelfStr }
                if (shelf == null) continue

                snapshotBuilder.append(itemType).append('|')
                    .append(itemId).append('|')
                    .append(shelf.name).append('|')
                    .append(sortOrder).append(';')

                if (itemType == "novel") {
                    novelItems.add(Triple(itemId, title, coverUrl))
                    novelShelves[itemId] = shelf
                    orderedKeys.add("n_$itemId")
                } else if (itemType == "comic") {
                    comicItems.add(
                        ComicItem(
                            id = itemId,
                            title = title.ifBlank { itemId },
                            type = ComicType.MANGA,
                            path = "",
                            coverUrl = coverUrl,
                            status = "Ongoing",
                            genres = emptyList(),
                            estimatedChapters = 0
                        )
                    )
                    comicShelves[itemId] = shelf
                    orderedKeys.add("c_$itemId")
                }
            }

            val snapshot = snapshotBuilder.toString()
            if (!forceApply && snapshot == lastCollectionsSnapshot) {
                recordSyncSuccess("Tarik koleksi cloud")
                return comicItems to true
            }
            lastCollectionsSnapshot = snapshot

            val now = System.currentTimeMillis()
            val skipOrderOverwrite = !forceApply && (now - lastLocalOrderEditMs < 15_000L || now < syncPauseUntilMs)
            if (!skipOrderOverwrite) {
                val localOrder = GuestStorage.loadCollectionOrder()
                val mergedOrder = if (localOrder.isNotEmpty() && orderedKeys.size < localOrder.size) {
                    (orderedKeys + localOrder.filter { it !in orderedKeys }).distinct()
                } else {
                    orderedKeys
                }
                GuestStorage.saveCollectionOrder(mergedOrder)
                GuestStorage.saveSavedOrder(mergedOrder)
            }

            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudCollections(novelItems, novelShelves)
                ComicRepository.applyCloudCollections(comicItems, comicShelves)
                collectionOrderVersion++
            }
            recordSyncSuccess("Tarik koleksi cloud")
            return comicItems to true
        } catch (e: Exception) {
            recordSyncException("Tarik koleksi cloud", e)
        }
        return comicItems to false
    }

    private suspend fun pullCloudCollectionsAndProgress(
        uid: String,
        token: String,
        forceApplyCollections: Boolean = true
    ): Boolean {
        var collectionsOk = false
        try {
            val (comicItems, ok) =
                syncCollectionsFromCloudInternal(uid, token, forceApply = forceApplyCollections)
            collectionsOk = ok

            val pullEpoch = progressDeleteEpoch
            // Keyset-paged pull (see PullPagination).
            var pageError: Pair<Int, String>? = null
            val rows = PullPagination.collect(
                idOf = { row -> row?.optLong("id", -1L) ?: -1L }
            ) { afterId, limit ->
                val (code, body) = requestJson(
                    method = "GET",
                    url = "$baseUrl/rest/v1/reading_progress?user_id=eq.$uid" +
                        "&select=id,item_type,item_id,current_chapter,total_chapters,last_read_at,updated_at" +
                        "&order=id.asc&limit=$limit" +
                        (afterId?.let { "&id=gt.$it" } ?: ""),
                    bearer = token
                )
                if (code !in 200..299) {
                    pageError = code to body
                    null
                } else {
                    val arr = JSONArray(body)
                    // Keep nulls: page size must reflect the server
                    // row count, not the parseable subset.
                    (0 until arr.length()).map { arr.optJSONObject(it) }
                }
            }
            if (rows == null) {
                val error = pageError
                if (error != null) {
                    recordSyncHttpError("Tarik progres cloud", error.first, error.second)
                } else {
                    recordSyncException(
                        "Tarik progres cloud",
                        IllegalStateException(
                            "Progres cloud melebihi batas ${PullPagination.MAX_ROWS} baris"
                        )
                    )
                }
                return false
            }

            val novelProgress = mutableMapOf<String, ReadingProgress>()
            val comicProgress = mutableListOf<GuestStorage.ComicProgressEntry>()
            val progSnap = StringBuilder()

            for (row in rows) {
                val obj = row ?: continue
                val itemType = obj.optString("item_type", "")
                val itemId = PullFieldCaps.itemIdOrNull(
                    obj.optString("item_id", "")
                ) ?: continue
                val curCh = obj.optInt("current_chapter", 1).coerceAtLeast(1)
                val totCh = obj.optInt("total_chapters", 1).coerceAtLeast(curCh)
                // Client version stamp (last_read_at, written by
                // pushReadingProgress); legacy rows only carry the
                // server updated_at. Stamping entries with now()
                // here made every pull look newer than any local
                // write, which is how progress was lost wholesale.
                val cloudUpdatedAtMs = cloudProgressStampMs(
                    parseCloudTimestampMs(obj.optString("last_read_at", "")),
                    parseCloudTimestampMs(obj.optString("updated_at", ""))
                )

                progSnap.append(itemType).append('|').append(itemId)
                    .append('|').append(curCh).append('|').append(totCh)
                    .append('|').append(cloudUpdatedAtMs).append(';')

                if (itemType == "novel") {
                    novelProgress[itemId] = ReadingProgress(
                        currentChapter = curCh,
                        totalChapters = totCh,
                        lastReadText = "Chapter $curCh/$totCh",
                        updatedAtMs = cloudUpdatedAtMs
                    )
                } else if (itemType == "comic") {
                    val matchedComic = comicItems.find { it.id == itemId }
                    comicProgress.add(
                        GuestStorage.ComicProgressEntry(
                            comicId = itemId,
                            title = matchedComic?.title ?: itemId,
                            coverUrl = matchedComic?.coverUrl ?: "",
                            // Cloud current_chapter is positional for
                            // comics; identity is restored locally,
                            // never stored as the position.
                            currentChapter = 0,
                            currentPosition = curCh,
                            identityResolved = false,
                            totalChapters = totCh,
                            path = matchedComic?.path ?: "",
                            updatedAt = cloudUpdatedAtMs
                        )
                    )
                }
            }

            if (!shouldApplyProgressPull(pullEpoch, progressDeleteEpoch)) {
                // A delete landed while this GET was in flight; the
                // response still carries the deleted row. Discard
                // it without caching the snapshot: the next poll
                // re-pulls the post-delete state.
                recordSyncSuccess("Tarik progres cloud")
                return collectionsOk
            }
            val snapStr = progSnap.toString()
            if (!forceApplyCollections && snapStr == lastProgressSnapshot) {
                recordSyncSuccess("Tarik progres cloud")
                return collectionsOk
            }
            lastProgressSnapshot = snapStr

            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudReadingProgress(novelProgress)
                ComicRepository.applyCloudReadingProgress(comicProgress)
                collectionOrderVersion++
            }
            recordSyncSuccess("Tarik progres cloud")
            return collectionsOk
        } catch (e: Exception) {
            recordSyncException("Tarik progres cloud", e)
        }
        return false
    }

    private fun pushProfileInternal(
        profile: UserProfile,
        generation: Long? = null
    ): Result<Unit> {
        return try {
            val uid = currentUserId()
            val token = currentAccessToken()
            if (uid.isBlank() || token.isBlank()) {
                return Result.failure(IllegalStateException("Sesi login tidak ditemukan."))
            }
            val payload = JSONObject().apply {
                put("user_id", uid)
                put("name", profile.name)
                put("username", profile.username)
                if (profile.email.contains("+literate@", ignoreCase = true)) {
                    put("email", profile.email)
                }
                put("bio", profile.bio)
                put("avatar_color", NovelRepository.avatarColor)
                put("banner_color", NovelRepository.bannerColor)
                put("favorite_genres", JSONArray(profile.favoriteGenres))
                val music = NovelRepository.profileMusic
                if (music != null) {
                    put("profile_music_json", JSONObject().apply {
                        put("videoId", music.videoId)
                        put("title", music.title)
                        put("artist", music.artist)
                        put("thumbnailUrl", music.thumbnailUrl)
                        put("durationText", music.durationText)
                        put("durationSeconds", music.durationSeconds)
                        put("startSeconds", music.startSeconds)
                        put("provider", music.provider)
                        put("trackId", music.trackId)
                        put("previewUrl", music.previewUrl)
                        put("lyricOffsetMs", music.lyricOffsetMs)
                    })
                } else {
                    put("profile_music_json", JSONObject.NULL)
                }
                if (profile.usernameUpdatedAtMs > 0L) {
                    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }
                    put("username_updated_at", sdf.format(java.util.Date(profile.usernameUpdatedAtMs)))
                }
            }
            val (patchCode, patchBody) = requestJson(
                method = "PATCH",
                url = "$baseUrl/rest/v1/profiles?user_id=eq.$uid",
                bearer = token,
                prefer = "return=representation",
                body = payload.toString()
            )
            val updatedRows = if (patchCode in 200..299) {
                try { JSONArray(patchBody).length() } catch (_: Exception) { 0 }
            } else -1

            val (code, body) = if (patchCode in 200..299 && updatedRows > 0) {
                patchCode to patchBody
            } else {
                requestJson(
                    method = "POST",
                    url = "$baseUrl/rest/v1/profiles?on_conflict=user_id",
                    bearer = token,
                    prefer = "resolution=merge-duplicates",
                    body = payload.toString()
                )
            }
            if (code !in 200..299) {
                recordSyncHttpError("Sinkron profil", code, body, generation = generation)
                Result.failure(IllegalStateException(parseErrorMessage(body) ?: "Gagal menyimpan profil ($code)"))
            } else {
                recordSyncSuccess("Sinkron profil", generation)
                Result.success(Unit)
            }
        } catch (e: Exception) {
            recordSyncException("Sinkron profil", e, generation = generation)
            Result.failure(e)
        }
    }

    private fun parseErrorMessage(body: String): String? =
        httpClient.parseErrorMessage(body)

    private fun requestJson(
        method: String,
        url: String,
        bearer: String? = null,
        prefer: String? = null,
        body: String? = null
    ): Pair<Int, String> = httpClient.requestJson(method, url, bearer, prefer, body)
}
