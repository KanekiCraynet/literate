package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Parse one saved-order key (`c_<id>` / `n_<id>`) into
 * (itemType, itemId); null for unknown prefixes, blank ids, and
 * the device-local legacy recovery entries that must never be
 * disclosed to the cloud.
 */
internal fun parseCollectionOrderKey(
    key: String
): Pair<String, String>? {
    val itemType = when {
        key.startsWith("c_") -> "comic"
        key.startsWith("n_") -> "novel"
        else -> return null
    }
    val itemId = key.drop(2)
    if (itemId.isBlank() || itemId.startsWith("legacy_offline__")) {
        return null
    }
    return itemType to itemId
}

/**
 * Cloud write path of [SupabaseSync] (review 23 Dec 2026):
 * collection upsert/delete/order, reading-progress push/delete
 * with debounce and anti-poll pause, and settings push. Moved
 * verbatim from the god object; every host interaction goes
 * through the constructor callbacks, and the retry/pending
 * trackers are the same instances [SupabaseSync] owns, so wire
 * format, generations, and timing are unchanged.
 */
internal class CloudWriteSync(
    private val baseUrl: String,
    private val scope: CoroutineScope,
    private val failedWrites: FailedWriteRetries,
    private val pendingProgress: PendingProgressWrites,
    private val convergenceRepushGuard: ConvergenceRepushGuard,
    private val progressPushJobs: HashMap<String, kotlinx.coroutines.Job>,
    private val hasSession: () -> Boolean,
    private val isConfigured: () -> Boolean,
    private val currentUserId: () -> String,
    private val currentAccessToken: () -> String,
    private val requestJson: (
        method: String,
        url: String,
        bearer: String?,
        prefer: String?,
        body: String?
    ) -> Pair<Int, String>,
    private val recordSyncResult: (
        op: String,
        code: Int,
        body: String,
        key: String,
        generation: Long?
    ) -> Boolean,
    private val recordSyncHttpError: (
        op: String,
        code: Int,
        body: String,
        key: String,
        generation: Long?
    ) -> Unit,
    private val recordSyncException: (
        op: String,
        e: Exception,
        key: String,
        generation: Long?
    ) -> Unit,
    private val recordSyncSuccess: (
        op: String,
        generation: Long?
    ) -> Unit,
    private val syncPauseUntil: () -> Long,
    private val setSyncPauseUntil: (Long) -> Unit,
    private val clearCollectionsSnapshot: () -> Unit,
    private val clearProgressSnapshot: () -> Unit,
    private val resetPollDelay: () -> Unit,
    private val bumpCollectionOrderVersion: () -> Unit,
    private val bumpProgressDeleteEpoch: () -> Unit
) {
    private val syncPayloads = SyncPayloads()
    companion object {
        /** Progress pushes coalesce per item for this long. */
        private const val PROGRESS_PUSH_DEBOUNCE_MS = 700L
        /** Polling pauses this long around a progress write. */
        private const val PROGRESS_PUSH_PAUSE_MS = 2_000L
    }

    fun pushCollectionItem(
        itemType: String,
        itemId: String,
        title: String,
        coverUrl: String,
        bookshelf: BookshelfType?,
        sortOrder: Int = 0
    ) {
        if (!hasSession()) return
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
        setSyncPauseUntil(System.currentTimeMillis() + 2000L)
        scope.launch {
            try {
                setSyncPauseUntil(System.currentTimeMillis() + 2000L)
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
                    "POST",
                    "$baseUrl/rest/v1/collections?on_conflict=user_id,item_type,item_id",
                    currentAccessToken(),
                    "resolution=merge-duplicates",
                    payload.toString()
                )
                recordSyncResult(
                    "Sinkron koleksi", code, body,
                    key, generation
                )
                clearCollectionsSnapshot()
                resetPollDelay()
            } catch (e: Exception) {
                recordSyncException(
                    "Sinkron koleksi", e, key, generation
                )
            }
        }
    }

    /** Collection-row delete only; its resend never touches progress. */
    private fun deleteCollectionCloud(itemType: String, itemId: String) {
        if (!hasSession()) return
        val key = "collection:$itemType:$itemId"
        val generation = failedWrites.register(key) {
            deleteCollectionCloud(itemType, itemId)
        }
        setSyncPauseUntil(System.currentTimeMillis() + 2000L)
        scope.launch {
            try {
                setSyncPauseUntil(System.currentTimeMillis() + 2000L)
                val encType = java.net.URLEncoder.encode(itemType, "UTF-8")
                val encId = java.net.URLEncoder.encode(itemId, "UTF-8")
                val (code, body) = requestJson(
                    "DELETE",
                    "$baseUrl/rest/v1/collections?user_id=eq.${currentUserId()}&item_type=eq.$encType&item_id=eq.$encId",
                    currentAccessToken(),
                    null,
                    null
                )
                recordSyncResult(
                    "Hapus koleksi cloud", code, body,
                    key, generation
                )
                clearCollectionsSnapshot()
                resetPollDelay()
            } catch (e: Exception) {
                recordSyncException(
                    "Hapus koleksi cloud", e, key, generation
                )
            }
        }
    }

    /** Last local collection-order edit; pulls skip order
     * overwrite briefly after it (read by the pull path). */
    @Volatile
    var lastLocalOrderEditMs = 0L
        private set

    fun pushCollectionOrder(orderedKeys: List<String>) {
        lastLocalOrderEditMs = System.currentTimeMillis()
        if (!hasSession() || !isConfigured()) return
        val generation = failedWrites.register("Sinkron urutan koleksi") {
            pushCollectionOrder(orderedKeys)
        }
        setSyncPauseUntil(System.currentTimeMillis() + 8000L)
        scope.launch {
            try {
                setSyncPauseUntil(System.currentTimeMillis() + 8000L)
                val uid = currentUserId()
                val token = currentAccessToken()
                if (uid.isBlank() || token.isBlank()) return@launch
                coroutineScope {
                    orderedKeys.filterNot {
                        it.drop(2).startsWith("legacy_offline__")
                    }.mapIndexedNotNull { idx, key ->
                        val (itemType, itemId) =
                            parseCollectionOrderKey(key)
                                ?: return@mapIndexedNotNull null
                        async {
                            val encType = java.net.URLEncoder.encode(itemType, "UTF-8")
                            val encId = java.net.URLEncoder.encode(itemId, "UTF-8")
                            val body = JSONObject().apply { put("sort_order", idx) }.toString()
                            requestJson(
                                "PATCH",
                                "$baseUrl/rest/v1/collections?user_id=eq.$uid&item_type=eq.$encType&item_id=eq.$encId",
                                token,
                                null,
                                body
                            )
                        }
                    }.awaitAll().firstOrNull { it.first !in 200..299 }?.let { (code, body) ->
                        recordSyncHttpError(
                            "Sinkron urutan koleksi", code, body,
                            "Sinkron urutan koleksi", generation
                        )
                    } ?: recordSyncSuccess("Sinkron urutan koleksi", generation)
                }
                clearCollectionsSnapshot()
                resetPollDelay()
            } catch (e: Exception) {
                recordSyncException(
                        "Sinkron urutan koleksi", e,
                        "Sinkron urutan koleksi", generation
                    )
            } finally {
                setSyncPauseUntil(System.currentTimeMillis() + 2000L)
            }
        }
    }

    fun notifyCollectionChanged() {
        bumpCollectionOrderVersion()
    }

    /**
     * Anti-poll pause after a progress write: collections already
     * paused polling for 2s, progress did not, so a poll could pull
     * the pre-push cloud row and overwrite the chapter just read.
     * Never shorten an existing pause (retrySync sets a longer one).
     */
    private fun pausePollingForProgressWrite(extraMs: Long = 0L) {
        setSyncPauseUntil(maxOf(
            syncPauseUntil(),
            System.currentTimeMillis() + PROGRESS_PUSH_PAUSE_MS + extraMs
        ))
    }

    fun deleteReadingProgress(itemType: String, itemId: String) {
        if (itemId.startsWith("legacy_offline__")) return
        bumpCollectionOrderVersion()
        val key = "progress:$itemType:$itemId"
        // A debounced push for this item must not resurrect the row
        // after the delete lands.
        synchronized(progressPushJobs) { progressPushJobs.remove(key)?.cancel() }
        if (!hasSession()) return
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
                    "DELETE",
                    "$baseUrl/rest/v1/reading_progress?user_id=eq.$uid&item_type=eq.$encType&item_id=eq.$encId",
                    currentAccessToken(),
                    null,
                    null
                )
                deleted = recordSyncResult(
                    "Hapus progres cloud", code, body,
                    key, generation
                )
            } catch (e: Exception) {
                recordSyncException(
                    "Hapus progres cloud", e, key, generation
                )
            } finally {
                // On failure the cloud row still exists and the
                // delete stays in failedWrites for retry: keep the
                // marker so pulls do not resurrect the progress
                // meanwhile. A newer local write (push) or the
                // retry's own marker replaces it.
                if (deleted) {
                    bumpProgressDeleteEpoch()
                    if (pendingProgress.clearIfCurrent(key, generation)) {
                        clearProgressSnapshot()
                    }
                } else if (!failedWrites.isCurrent(key, generation)) {
                    // Dismissed while running: no retry stands, so
                    // the marker must not block pulls forever.
                    if (pendingProgress.clearIfCurrent(key, generation)) {
                        clearProgressSnapshot()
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
        if (!hasSession()) return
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
                    "POST",
                    "$baseUrl/rest/v1/reading_progress?on_conflict=user_id,item_type,item_id",
                    token,
                    "resolution=merge-duplicates",
                    payload.toString()
                )
                recordSyncResult(
                    "Sinkron progres baca", code, body,
                    key, generation
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                recordSyncException(
                    "Sinkron progres baca", e, key, generation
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
                    clearProgressSnapshot()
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
        if (!hasSession()) return
        val generation = failedWrites.register("Sinkron pengaturan") {
            pushSettings(appSettings, notificationSettings, privacySettings)
        }
        scope.launch {
            try {
                val uid = currentUserId()
                val token = currentAccessToken()
                val payload = syncPayloads.settings(
                    uid, appSettings, notificationSettings, privacySettings
                )
                val (code, body) = requestJson(
                    "POST",
                    "$baseUrl/rest/v1/user_settings?on_conflict=user_id",
                    token,
                    "resolution=merge-duplicates",
                    payload.toString()
                )
                recordSyncResult(
                    "Sinkron pengaturan", code, body,
                    "Sinkron pengaturan", generation
                )
            } catch (e: Exception) {
                recordSyncException(
                    "Sinkron pengaturan", e,
                    "Sinkron pengaturan", generation
                )
            }
        }
    }
}
