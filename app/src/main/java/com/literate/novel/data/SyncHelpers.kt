package com.literate.novel.data

/**
 * Pure sync helpers split out of SupabaseSync.kt (21 Dec 2026
 * re-check, god-object debt): backoff, pull pagination and field
 * caps, name/bio validation, error/retry trackers, cloud
 * timestamp and progress-merge rules. No state, no I/O: every
 * declaration here is unit-tested directly, and SupabaseSync
 * keeps only the session/network/state machinery. Same package,
 * same declarations, no behavior change.
 */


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
internal class SyncBackoff {
    val INITIAL_MS = 5_000L
    val MAX_MS = 120_000L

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
internal class PullPagination {
    val PAGE_SIZE = 500
    val MAX_ROWS = 50_000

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
internal class PullFieldCaps {
    val MAX_ITEM_ID_LENGTH = 512
    val MAX_TITLE_LENGTH = 1000
    val MAX_COVER_URL_LENGTH = 4096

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

/**
 * A bio that is really empty. JSONObject.optString turns a
 * JSON null into the literal text "null" (the profile screen
 * showed exactly that, 24 Dec 2026), and the old placeholder
 * "No bio yet" is not a bio either. Both sanitize to empty at
 * every data boundary so the value never reaches the UI, local
 * storage, or the cloud again.
 */
internal fun cleanBio(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    return if (
        trimmed.equals("null", ignoreCase = true) ||
        trimmed.equals("No bio yet", ignoreCase = true)
    ) {
        ""
    } else {
        trimmed
    }
}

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

/**
 * Single-active-session guard (22 Dec 2026 auto-logout report).
 *
 * The old check kicked after any two mismatch observations. That
 * fired on the user's own session: foreground return starts both
 * the poll loop and an immediate refresh, so two parallel checks
 * counted the same transient mismatch twice; and a claim whose
 * local save raced another claim left local != cloud permanently.
 * A mismatch now only kicks when the SAME foreign session id is
 * still there after [CONFIRM_MS], so parallel duplicates and
 * claim races resolve instead of logging the user out. A blank
 * local id with a valid token adopts the cloud id: the token
 * would already be revoked if another device had claimed and
 * logged out others, so blank local means our own id was lost
 * (update, process death), not a foreign login.
 */
internal class SessionGuard {
    enum class Decision { KEEP, ADOPT_CLOUD, KICK }

    private var mismatchCloudId: String = ""
    private var firstMismatchMs: Long = 0L

    @Synchronized
    fun observe(cloudId: String, localId: String, nowMs: Long): Decision {
        val cloud = cloudId.trim()
        val local = localId.trim()
        if (cloud.isBlank()) {
            reset()
            return Decision.KEEP
        }
        if (local.isBlank()) {
            reset()
            return Decision.ADOPT_CLOUD
        }
        if (cloud == local) {
            reset()
            return Decision.KEEP
        }
        if (cloud != mismatchCloudId) {
            mismatchCloudId = cloud
            firstMismatchMs = nowMs
            return Decision.KEEP
        }
        if (nowMs - firstMismatchMs >= CONFIRM_MS) {
            reset()
            return Decision.KICK
        }
        return Decision.KEEP
    }

    @Synchronized
    fun reset() {
        mismatchCloudId = ""
        firstMismatchMs = 0L
    }

    companion object {
        /** Foreign id must persist this long before it proves a
         * login on another device. */
        const val CONFIRM_MS = 60_000L
    }
}

/**
 * A refresh-token failure only proves the session is revoked when
 * the auth server says the grant itself is invalid. Network loss
 * (code 0), rate limits, 5xx and WAF 403s are transient: after a
 * night idle the access token is expired, the first request 401s,
 * and treating a transient refresh failure as a foreign login
 * logged the user out on flaky networks (22 Dec 2026 report).
 */
internal fun refreshFailureIsRevoked(code: Int, body: String): Boolean {
    if (code != 400 && code != 401) return false
    val text = body.lowercase()
    return "invalid_grant" in text ||
        "refresh_token_not_found" in text ||
        "refresh token not found" in text ||
        "session_not_found" in text ||
        "session not found" in text ||
        "invalid refresh token" in text
}
