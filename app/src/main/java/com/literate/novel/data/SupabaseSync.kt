package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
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
import java.net.HttpURLConnection

sealed class AuthOutcome {
    data class Success(val message: String) : AuthOutcome()
}

/**
 * Adaptive polling interval for cloud sync. The old loop pulled every
 * 2 seconds forever (auth identities every 4s, collections every 6s),
 * burning battery and quota while nothing changed. Now the interval
 * grows while idle (linearly) or failing (doubling), capped at
 * [MAX_MS], and snaps back to
 * [INITIAL_MS] when a pull actually changes local data. Foreground
 * return and local pushes also reset it (see SupabaseSync.pollDelayMs).
 */
internal object SyncBackoff {
    const val INITIAL_MS = 5_000L
    const val MAX_MS = 120_000L

    fun nextDelayMs(currentMs: Long, changed: Boolean, failed: Boolean): Long = when {
        changed -> INITIAL_MS
        // Errors back off hard so a broken backend is not hammered:
        // doubling with a 15s floor, always ahead of the idle curve.
        failed -> (currentMs * 2).coerceIn(15_000L, MAX_MS)
        // Idle grows linearly to the cap (~10 min to reach it).
        else -> (currentMs + INITIAL_MS).coerceIn(INITIAL_MS, MAX_MS)
    }
}

/**
 * Bounded PostgREST pull pagination. Collections/progress pulls used
 * to fetch every row in one unbounded response; now they page at
 * [PAGE_SIZE] and stop at [MAX_ROWS]. The cap fails the whole pull
 * instead of applying a partial snapshot:
 * applyCloudCollections/Progress treat the result as the full cloud
 * state, so a truncated page set would read as mass deletion
 * locally.
 *
 * Keyset (id cursor), not offset: with offset paging, a reorder on
 * another device between page requests shifts rows across the page
 * boundary and an unchanged row is silently skipped — then applied
 * as a local deletion. Ids are immutable, so `id > cursor` pages
 * can neither skip nor repeat an existing row; display order is
 * restored client-side after the pull.
 */
internal object PullPagination {
    const val PAGE_SIZE = 500
    const val MAX_ROWS = 50_000

    /**
     * Collects pages via [fetch] (afterId, limit) until a short
     * page. [idOf] extracts the immutable row id used as cursor.
     * Returns null when a page fails ([fetch] returns null), the
     * cursor does not advance, or the row cap is exceeded —
     * callers must not apply a partial result.
     */
    fun <T> collect(
        pageSize: Int = PAGE_SIZE,
        maxRows: Int = MAX_ROWS,
        idOf: (T) -> Long,
        fetch: (afterId: Long?, limit: Int) -> List<T>?
    ): List<T>? {
        val all = mutableListOf<T>()
        var cursor: Long? = null
        while (true) {
            val page = fetch(cursor, pageSize) ?: return null
            all += page
            if (all.size > maxRows) return null
            if (page.size < pageSize) return all
            val next = idOf(page.last())
            if (cursor != null && next <= cursor) return null
            cursor = next
        }
    }
}

/**
 * Field caps for pulled rows, mirroring the server size-cap
 * constraints. A legacy oversized row (written before the caps,
 * or by another client) must not drag megabytes of title/cover
 * into local storage on every pull: title truncates to the cap,
 * an over-cap cover URL is dropped, and an over-cap item_id
 * makes the row unkeyable so the caller skips it (21 Dec 2026
 * re-check).
 */
internal object PullFieldCaps {
    const val MAX_ITEM_ID_LENGTH = 512
    const val MAX_TITLE_LENGTH = 1000
    const val MAX_COVER_URL_LENGTH = 4096

    // The server caps count Unicode code points
    // (char_length), Kotlin length counts UTF-16 units:
    // measuring or cutting by length would split a surrogate
    // pair at the boundary and store a broken title.
    private fun codePoints(raw: String): Int =
        raw.codePointCount(0, raw.length)

    fun itemIdOrNull(raw: String): String? =
        raw.takeIf {
            it.isNotBlank() && codePoints(it) <= MAX_ITEM_ID_LENGTH
        }

    fun title(raw: String): String =
        if (codePoints(raw) <= MAX_TITLE_LENGTH) raw
        else raw.substring(
            0, raw.offsetByCodePoints(0, MAX_TITLE_LENGTH)
        )

    fun coverUrl(raw: String): String =
        if (codePoints(raw) <= MAX_COVER_URL_LENGTH) raw else ""
}

/** Mirrors the profiles name/display_name cap in the size-cap
 * migration, so signup fails with a readable message instead of a
 * database error from the provisioning trigger. */
internal const val MAX_FULL_NAME_LENGTH = 200

// PostgreSQL char_length counts Unicode code points; Kotlin
// String.length counts UTF-16 units, so an emoji outside the BMP
// would count double here and valid names/bios would be rejected.
private fun String.codePointLength(): Int =
    codePointCount(0, length)

internal fun fullNameError(fullName: String): String? =
    if (fullName.trim().codePointLength() > MAX_FULL_NAME_LENGTH) {
        "Nama terlalu panjang (maksimal $MAX_FULL_NAME_LENGTH karakter)."
    } else {
        null
    }

/** Mirrors the profiles.bio cap (initial schema) for profile edits. */
internal const val MAX_BIO_LENGTH = 500

internal fun bioError(bio: String): String? =
    if (bio.trim().codePointLength() > MAX_BIO_LENGTH) {
        "Bio terlalu panjang (maksimal $MAX_BIO_LENGTH karakter)."
    } else {
        null
    }

/** Failures keyed by operation: one step succeeding must not hide
 * another step's failure in the same sync (collections vs progress). */
internal class SyncErrorTracker {
    private val errors = LinkedHashMap<String, String>()

    @Synchronized
    fun recordError(key: String, message: String): String? {
        errors[key] = message
        return errors.values.firstOrNull()
    }

    @Synchronized
    fun recordSuccess(key: String): String? {
        errors.remove(key)
        return errors.values.firstOrNull()
    }

    @Synchronized
    fun clear(): String? {
        errors.clear()
        return null
    }

    @Synchronized
    fun current(): String? = errors.values.firstOrNull()

    @Synchronized
    fun keys(): Set<String> = errors.keys.toSet()
}

/**
 * Resend actions for failed cloud writes, keyed like [SyncErrorTracker].
 * The Profil retry button used to only re-pull, so a failed profile /
 * settings / shelf / progress write was never sent again and its error
 * key could never clear. Each push registers its resend; success for
 * that key drops it; retry runs every standing action once.
 *
 * Writes for one key run in separate coroutines, so each registration
 * returns a generation token: an older write finishing after a newer
 * one registered must not drop the newer resend or clear/record its
 * error. Only the latest generation for a key reports its outcome.
 */
internal class FailedWriteRetries {
    private val actions = LinkedHashMap<String, () -> Unit>()
    private val latestGeneration = HashMap<String, Long>()
    private var nextGeneration = 0L

    @Synchronized
    fun register(key: String, action: () -> Unit): Long {
        val generation = ++nextGeneration
        actions[key] = action
        latestGeneration[key] = generation
        return generation
    }

    /** True while [generation] is the newest write registered for [key]. */
    @Synchronized
    fun isCurrent(key: String, generation: Long): Boolean =
        latestGeneration[key] == generation

    /**
     * Drops the resend for [key] when the succeeding write is the one
     * that registered it. Returns false for a stale generation, whose
     * outcome must not touch the newer write's retry or error.
     */
    @Synchronized
    fun recordSuccess(key: String, generation: Long? = null): Boolean {
        if (generation != null && !isCurrent(key, generation)) return false
        actions.remove(key)
        return true
    }

    /** Standing actions; resends re-register themselves when run. */
    @Synchronized
    fun takeAll(): List<() -> Unit> {
        val result = actions.values.toList()
        actions.clear()
        return result
    }

    @Synchronized
    fun clear() {
        actions.clear()
        // In-flight writes from before the clear are stale now: their
        // outcome must not resurrect errors or drop new resends.
        latestGeneration.clear()
    }

    @Synchronized
    fun keys(): Set<String> = actions.keys.toSet()
}

/**
 * Parse a PostgREST timestamptz ("2026-12-21T10:00:00.123456+00:00",
 * "...Z", optional fraction/offset) to epoch ms; 0 when absent or
 * unparseable. Manual Calendar math: minSdk 24 predates java.time
 * and SimpleDateFormat 'X' offset patterns are unreliable there.
 */
internal fun parseCloudTimestampMs(raw: String?): Long {
    val text = raw?.trim().orEmpty()
    if (text.isBlank() || text == "null") return 0L
    val m = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$"""
    ).matchEntire(text) ?: return 0L
    val g = m.groupValues
    val fractionMs = g[7].padEnd(3, '0').take(3).toIntOrNull() ?: 0
    val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(
            g[1].toInt(), g[2].toInt() - 1, g[3].toInt(),
            g[4].toInt(), g[5].toInt(), g[6].toInt()
        )
        set(java.util.Calendar.MILLISECOND, fractionMs)
    }
    var ms = cal.timeInMillis
    val offset = g[8]
    if (offset.isNotBlank() && offset != "Z") {
        val sign = if (offset[0] == '-') -1 else 1
        val digits = offset.drop(1).replace(":", "")
        val offsetMs = (digits.take(2).toInt() * 60 + digits.drop(2).toInt()) * 60_000L
        ms -= sign * offsetMs
    }
    return ms
}

/** Client version stamp written to reading_progress.last_read_at. */
internal fun formatCloudTimestampMs(ms: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }.format(java.util.Date(ms))

/**
 * Per-item progress merge decision (21 Dec 2026 review: a pull used
 * to replace local progress wholesale, so reading done while a push
 * was still in flight on a slow network vanished). Cloud wins only
 * when its stamp is at least the local stamp (tie = our own push
 * echoed back) and no local write for the item is still queued or
 * in flight. An unstamped cloud row (0) never beats stamped local
 * progress; unstamped local progress yields to any cloud row.
 */
internal fun cloudProgressWins(
    localUpdatedAtMs: Long,
    cloudUpdatedAtMs: Long,
    localWritePending: Boolean
): Boolean = when {
    localWritePending -> false
    cloudUpdatedAtMs <= 0L -> localUpdatedAtMs <= 0L
    else -> cloudUpdatedAtMs >= localUpdatedAtMs
}

/**
 * Version stamp for a cloud progress row. New clients write the
 * client stamp to last_read_at in the same upsert that fires the
 * server updated_at trigger, so the two agree within clock skew.
 * Legacy rows are the trap: last_read_at defaulted to now() at
 * insert and old clients never updated it, so it reads as the
 * row's creation time while updated_at tracks the latest write.
 * A last_read_at far behind updated_at is therefore legacy (or a
 * badly skewed clock) and updated_at wins; otherwise the client
 * stamp wins so our own push echoes back as a tie.
 */
internal fun cloudProgressStampMs(lastReadAtMs: Long, updatedAtMs: Long): Long =
    when {
        lastReadAtMs <= 0L -> updatedAtMs
        updatedAtMs <= 0L -> lastReadAtMs
        lastReadAtMs >= updatedAtMs - LEGACY_STAMP_TOLERANCE_MS -> lastReadAtMs
        else -> updatedAtMs
    }

internal const val LEGACY_STAMP_TOLERANCE_MS = 5 * 60 * 1000L

/**
 * Throttles convergence re-pushes (local winner re-sent after a
 * pull) per item+stamp: if that push keeps failing, every pull
 * would otherwise re-trigger it and reset the poll backoff.
 */
internal class ConvergenceRepushGuard(private val minIntervalMs: Long) {
    private val lastAttemptMs = HashMap<String, Long>()

    @Synchronized
    fun shouldAttempt(key: String, stampMs: Long, nowMs: Long): Boolean {
        val guardKey = "$key@$stampMs"
        val last = lastAttemptMs[guardKey]
        if (last != null && nowMs - last < minIntervalMs) return false
        lastAttemptMs[guardKey] = nowMs
        return true
    }

    @Synchronized
    fun clear() = lastAttemptMs.clear()
}

/**
 * A progress pull may only apply if no delete landed while its GET
 * was in flight: the response predates the DELETE, so applying it
 * resurrects the deleted item as local-only progress that later
 * pulls then preserve. The epoch bumps on every successful delete.
 */
internal fun shouldApplyProgressPull(capturedEpoch: Long, currentEpoch: Long): Boolean =
    capturedEpoch == currentEpoch

/** Merge novel progress per item; local-only rows survive a pull. */
internal fun mergeNovelProgress(
    local: Map<String, ReadingProgress>,
    cloud: Map<String, ReadingProgress>,
    pendingPushIds: Set<String>,
    pendingDeleteIds: Set<String>
): Map<String, ReadingProgress> {
    val merged = LinkedHashMap<String, ReadingProgress>()
    for ((id, prog) in local) {
        if (id !in pendingDeleteIds) merged[id] = prog
    }
    for ((id, cloudProg) in cloud) {
        if (id in pendingDeleteIds) continue
        val localProg = merged[id]
        if (localProg == null || cloudProgressWins(
                localProg.updatedAtMs, cloudProg.updatedAtMs,
                id in pendingPushIds
            )
        ) {
            merged[id] = cloudProg
        }
    }
    return merged
}

/**
 * Progress writes queued (debounced) or in flight, keyed like
 * the failed-write registry ("progress:type:id"). A pull must not overwrite an item whose local write
 * has not landed yet, nor resurrect one whose delete has not
 * landed. Generations scope clearing: a superseded write finishing
 * late must not clear the newer write's marker.
 */
internal class PendingProgressWrites {
    data class Entry(val generation: Long, val deleted: Boolean, val failed: Boolean = false)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun mark(key: String, generation: Long, deleted: Boolean) {
        entries[key] = Entry(generation, deleted)
    }

    @Synchronized
    fun clearIfCurrent(key: String, generation: Long): Boolean {
        if (entries[key]?.generation != generation) return false
        entries.remove(key)
        return true
    }

    @Synchronized
    fun idsFor(itemType: String, deleted: Boolean): Set<String> {
        // Keys are the failed-write keys: "progress:<type>:<id>".
        val prefix = "progress:$itemType:"
        return entries.entries
            .filter { it.key.startsWith(prefix) && it.value.deleted == deleted }
            .map { it.key.removePrefix(prefix) }
            .toSet()
    }

    @Synchronized
    fun clear() = entries.clear()

    /** A delete that finished with failure: marker stays, but is
     * now abandonable via clearFailedDeletes. */
    @Synchronized
    fun markDeleteFailed(key: String, generation: Long) {
        val entry = entries[key] ?: return
        if (entry.generation == generation && entry.deleted) {
            entries[key] = entry.copy(failed = true)
        }
    }

    /** Drop failed-delete markers only; running deletes and
     * in-flight pushes keep theirs. */
    @Synchronized
    fun clearFailedDeletes(): Int {
        val before = entries.size
        entries.entries.removeAll { it.value.deleted && it.value.failed }
        return before - entries.size
    }
}

/** Avatar and banner update different columns: separate sync keys, so
 * one upload cannot replace or clear the other's retry and error. */
internal fun profileMediaSyncOp(isAvatar: Boolean): String =
    if (isAvatar) "Sinkron avatar profil" else "Sinkron banner profil"

object SupabaseSync {
    /** Max age of a pending OAuth state before the callback is rejected (10 minutes). */
    private const val OAUTH_STATE_MAX_AGE_MS = 10 * 60 * 1000L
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
    @Volatile
    private var sessionMismatchCount: Int = 0

    private fun claimActiveDeviceSession(token: String) {
        if (token.isBlank()) return
        isClaimingSession = true
        lastClaimedSessionMs = System.currentTimeMillis()
        sessionMismatchCount = 0
        val newSessionId = java.util.UUID.randomUUID().toString()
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
    private val refreshLock = Any()
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val anonKey: String = BuildConfig.SUPABASE_ANON_KEY.trim()

    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && anonKey.isNotBlank()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    private fun toEmailAuthAlias(rawEmail: String): String {
        val trimmed = rawEmail.trim().lowercase()
        val atIdx = trimmed.indexOf('@')
        if (atIdx <= 0) return trimmed
        val local = trimmed.substring(0, atIdx)
        val domain = trimmed.substring(atIdx + 1)
        if (local.endsWith("+literate")) return trimmed
        return "$local+literate@$domain"
    }

    private fun formatCooldownRemaining(remainingMs: Long): String {
        val totalSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return when {
            mins > 0L && secs > 0L -> "$mins menit $secs detik"
            mins > 0L -> "$mins menit"
            else -> "$secs detik"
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
            val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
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

    suspend fun refreshAuthIdentities() = withContext(Dispatchers.IO) {
        if (!isConfigured || !hasSession) return@withContext
        refreshAuthIdentitiesInternal(currentAccessToken())
    }

    private suspend fun refreshAuthIdentitiesInternal(token: String) {
        if (token.isBlank()) return
        try {
            val (code, body) = requestJson(
                method = "GET",
                url = "$baseUrl/auth/v1/user",
                bearer = token
            )
            if (code == 401 || code == 403) {
                GuestStorage.saveActiveDeviceSessionId("")
                withContext(Dispatchers.Main) {
                    NovelRepository.signOut()
                    sessionKickedMessage = "Akun Anda telah masuk di perangkat lain. Perangkat ini otomatis keluar."
                }
                return
            }
            if (code !in 200..299) return
            val userObj = JSONObject(body)
            val authEmail = userObj.optString("email", "").trim()
            val cloudSessionId = userObj.optJSONObject("user_metadata")
                ?.optString("active_session_id", "").orEmpty().trim()
            val localSessionId = GuestStorage.loadActiveDeviceSessionId().trim()
            if (isClaimingSession) return
            val inClaimGrace = (System.currentTimeMillis() - lastClaimedSessionMs) < 15_000L
            if (!inClaimGrace && cloudSessionId.isNotBlank() && localSessionId.isNotBlank() && cloudSessionId != localSessionId) {
                sessionMismatchCount++
                if (sessionMismatchCount >= 2) {
                    sessionMismatchCount = 0
                    GuestStorage.saveActiveDeviceSessionId("")
                    withContext(Dispatchers.Main) {
                        NovelRepository.signOut()
                        sessionKickedMessage = "Akun Anda telah masuk di perangkat lain. Perangkat ini otomatis keluar."
                    }
                    return
                }
            } else {
                sessionMismatchCount = 0
                if (localSessionId.isBlank()) {
                    claimActiveDeviceSession(token)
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

    fun pushProfileMedia(isAvatar: Boolean, localPath: String) {
        if (!hasSession) return
        val op = profileMediaSyncOp(isAvatar)
        val generation = failedWrites.register(op) {
            pushProfileMedia(isAvatar, localPath)
        }
        scope.launch {
            try {
                val uid = currentUserId()
                val token = currentAccessToken()
                if (uid.isBlank() || token.isBlank()) return@launch
                val column = if (isAvatar) "avatar_url" else "banner_url"
                var finalUrl = ""
                if (localPath.isNotBlank()) {
                    val file = java.io.File(localPath)
                    if (file.exists()) {
                        val isPng = localPath.endsWith(".png", ignoreCase = true)
                        val ext = if (isPng) "png" else "jpg"
                        val contentType = if (isPng) "image/png" else "image/jpeg"
                        val objectPath = "$uid/${if (isAvatar) "avatar" else "banner"}.$ext"
                        // Bound the upload: an oversized local file skips the
                        // raw upload (uCode 0) and falls through to the
                        // compressed data-URL fallback below.
                        val bytes = if (file.length() > MAX_RESPONSE_BYTES) null else file.readBytes()
                        val (uCode, uBody) = if (bytes != null) {
                            uploadBinary(
                                url = "$baseUrl/storage/v1/object/profile-media/$objectPath",
                                bearer = token,
                                contentType = contentType,
                                bytes = bytes
                            )
                        } else {
                            0 to ""
                        }
                        if (uCode in 200..299) {
                            finalUrl = "$baseUrl/storage/v1/object/public/profile-media/$objectPath?t=${System.currentTimeMillis()}"
                        } else {
                            android.util.Log.e("SupabaseSync", "uploadBinary failed ($uCode); falling back to inline data URL")
                            val compressed = compressImageForCloud(file, if (isAvatar) 320 else 720)
                            if (compressed != null) {
                                val b64 = android.util.Base64.encodeToString(compressed, android.util.Base64.NO_WRAP)
                                finalUrl = "data:image/jpeg;base64,$b64"
                            } else {
                                recordSyncException(
                                    op,
                                    IllegalStateException(
                                        "Upload media gagal dan gambar tidak bisa dikompresi"
                                    ),
                                    generation = generation
                                )
                                return@launch
                            }
                        }
                    }
                }
                val patchBody = JSONObject().apply { put(column, finalUrl) }.toString()
                val (pCode, pBody) = requestJson(
                    method = "PATCH",
                    url = "$baseUrl/rest/v1/profiles?user_id=eq.$uid",
                    bearer = token,
                    body = patchBody
                )
                recordSyncResult(op, pCode, pBody, generation = generation)
            } catch (e: Exception) {
                recordSyncException(op, e, generation = generation)
            }
        }
    }

    private fun uploadBinary(
        url: String,
        bearer: String,
        contentType: String,
        bytes: ByteArray
    ): Pair<Int, String> {
        // Fixed host (the app's own Supabase project URL from BuildConfig);
        // the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection(
            url,
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("apikey", anonKey)
                c.setRequestProperty("Authorization", "Bearer $bearer")
                c.setRequestProperty("Content-Type", contentType)
                c.setRequestProperty("x-upsert", "true")
                c.doOutput = true
            },
            writeBody = { c -> c.outputStream.use { it.write(bytes) } }
        ) ?: return 0 to ""
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = try { stream?.use { it.readCappedText() } ?: "" } catch (_: Exception) { "" }
        conn.disconnect()
        return code to resp
    }

    private fun compressImageForCloud(file: java.io.File, maxDim: Int): ByteArray? {
        return try {
            // Stage 1: read dimensions only — no pixel allocation. A 24 MP
            // photo decodes to ~96 MB in ARGB_8888, enough to OOM a 2 GB
            // device before the downscale below ever runs.
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            // Stage 2: downsample so the longest side is ~maxDim, and decode
            // in RGB_565 (JPEG has no alpha, so no quality loss for upload).
            var sample = 1
            while (maxOf(srcW, srcH) / sample > maxDim) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val raw = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val scale = minOf(1f, maxDim.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1))
            val bmp = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else raw
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, baos)
            if (bmp !== raw) bmp.recycle()
            raw.recycle()
            baos.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadMediaToLocal(url: String, filePrefix: String): String {
        if (url.isBlank()) return ""
        val dir = GuestStorage.getAppFilesDir() ?: return ""
        return try {
            dir.listFiles()?.filter { it.name.startsWith(filePrefix) }?.forEach { it.delete() }
            val outFile = java.io.File(dir, "${filePrefix}_${System.currentTimeMillis()}.jpg")
            if (url.startsWith("data:image/")) {
                val b64 = url.substringAfter("base64,", "")
                if (b64.isBlank()) return ""
                // Bound the decode: base64 expands ~4/3, so reject anything
                // that could decode past the 10 MB cap before allocating.
                if (b64.length.toLong() > MAX_RESPONSE_BYTES * 4 / 3 + 4) return ""
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                if (bytes.size.toLong() > MAX_RESPONSE_BYTES) return ""
                outFile.writeBytes(bytes)
                return outFile.absolutePath
            }
            val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
                c.requestMethod = "GET"
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
            } ?: return ""
            val code = conn.responseCode
            if (code in 200..299) {
                val maxBytes = 10 * 1024 * 1024
                var total = 0
                conn.inputStream.use { input ->
                    outFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            total += n
                            if (total > maxBytes) {
                                conn.disconnect()
                                outFile.delete()
                                return ""
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
                conn.disconnect()
                outFile.absolutePath
            } else {
                conn.disconnect()
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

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
                    orderedKeys.mapIndexedNotNull { idx, key ->
                        val itemType = when {
                            key.startsWith("c_") -> "comic"
                            key.startsWith("n_") -> "novel"
                            else -> return@mapIndexedNotNull null
                        }
                        val itemId = key.drop(2)
                        if (itemId.isBlank()) return@mapIndexedNotNull null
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

    private fun parseErrorMessage(body: String): String? {
        return try {
            val obj = JSONObject(body)
            obj.optString("error_description").ifBlank {
                obj.optString("msg").ifBlank { obj.optString("message") }
            }.ifBlank { null }
        } catch (_: Exception) {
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
                if (code == 400 || code == 401 || code == 403) {
                    GuestStorage.saveActiveDeviceSessionId("")
                    scope.launch(Dispatchers.Main) {
                        NovelRepository.signOut()
                        sessionKickedMessage = "Akun Anda telah masuk di perangkat lain. Perangkat ini otomatis keluar."
                    }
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
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun requestJson(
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
        val resp = try { stream?.use { it.readCappedText() } ?: "" } catch (_: Exception) { "" }
        conn.disconnect()
        return code to resp
    }
}
