package com.literate.novel.data

import android.content.Context
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * WorkManager queue for chapter downloads, extracted from
 * [DownloadManager] (review 23 Dec 2026): unique-work enqueue,
 * cancel marking, and the observer that mirrors WorkInfo state
 * into the UI snapshot maps. [DownloadManager] keeps the public
 * API and delegates here; the maps and the cancelling set are the
 * same instances it exposes, so behaviour is unchanged.
 */
internal class DownloadWorkScheduler(
    private val contextProvider: () -> Context?,
    private val scope: CoroutineScope,
    private val cancellingKeys: MutableSet<String>,
    private val activeDownloads: SnapshotStateMap<String, Boolean>,
    private val downloadProgress: SnapshotStateMap<String, Float>,
    private val setDownloadError: (String?) -> Unit,
    private val onDownloadSucceeded: () -> Unit
) {
    companion object {
        /** Tag on every chapter download work request. */
        internal const val WORK_TAG = "literate_chapter_download"
        internal const val PAYLOAD_TAG_PREFIX = "payload_"
    }

    /** One WorkInfo flattened for the pure observer reducer. */
    internal data class WorkSnapshot(
        val key: String,
        val id: java.util.UUID,
        val state: WorkInfo.State,
        val done: Int = 0,
        val total: Int = 0,
        val error: String? = null
    )

    internal data class WorkReduction(
        /** key -> progress fraction (-1f indeterminate). */
        val active: Map<String, Float>,
        /** Keys whose work is all terminal in this snapshot. */
        val terminalKeys: Set<String>,
        val succeededIds: Set<java.util.UUID>,
        val failed: List<WorkSnapshot>
    )

    /**
     * Fold one WorkManager snapshot into UI state. WorkInfos for a
     * unique name accumulate (old CANCELLED beside the fresh
     * ENQUEUED after cancel -> re-download), so state is decided
     * per key, never per info: any non-terminal work keeps the key
     * active, and terminal events (success rescan, failure
     * message) fire only when every work for the key is terminal.
     * A key in [cancelling] stays inactive even if a stale
     * RUNNING snapshot arrives after the user cancelled.
     */
    internal fun reduceWorkSnapshots(
        snapshots: List<WorkSnapshot>,
        cancelling: Set<String>
    ): WorkReduction {
        val active = mutableMapOf<String, Float>()
        val terminalKeys = mutableSetOf<String>()
        val succeeded = mutableSetOf<java.util.UUID>()
        val failed = mutableListOf<WorkSnapshot>()
        for ((key, infos) in snapshots.groupBy { it.key }) {
            val live = infos.filter {
                it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.BLOCKED
            }
            if (live.isNotEmpty()) {
                if (key !in cancelling) {
                    val current = live.firstOrNull {
                        it.state == WorkInfo.State.RUNNING
                    } ?: live.first()
                    active[key] = if (current.total > 0) {
                        current.done.toFloat() / current.total
                    } else {
                        -1f
                    }
                }
            } else {
                terminalKeys += key
                infos.forEach { info ->
                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> succeeded += info.id
                        WorkInfo.State.FAILED -> failed += info
                        else -> Unit
                    }
                }
            }
        }
        return WorkReduction(active, terminalKeys, succeeded, failed)
    }

    /**
     * Mirror WorkManager state into [activeDownloads] /
     * [downloadProgress]. WorkManager is the source of truth: it
     * persists the queue across process death, so a download
     * enqueued before a kill reappears here as active on the next
     * launch and its spinner/cancel affordance comes back with it.
     * Terminal states clear the entry; success rescans the disk so
     * the downloaded marker lands even when the worker finished in
     * a process the UI never saw; terminal failure surfaces
     * [downloadError] instead of vanishing silently.
     */
    internal fun observe(context: Context) {
        scope.launch {
            // WorkInfos stay in the list after finishing, so
            // success/failure side effects run once per work id;
            // the first emission after a restart still rescans
            // once, which restores downloaded markers.
            val knownSucceeded = mutableSetOf<java.util.UUID>()
            val knownFailed = mutableSetOf<java.util.UUID>()
            runCatching {
                WorkManager.getInstance(context)
                    .getWorkInfosByTagFlow(WORK_TAG)
                    .collect { infos ->
                        val snapshots = infos.mapNotNull { info ->
                            val key = info.tags.firstOrNull {
                                it.startsWith("novel_") ||
                                    it.startsWith("comic_")
                            } ?: return@mapNotNull null
                            WorkSnapshot(
                                key = key,
                                id = info.id,
                                state = info.state,
                                done = info.progress.getInt(
                                    ChapterDownloadWorker.KEY_DONE, 0
                                ),
                                total = info.progress.getInt(
                                    ChapterDownloadWorker.KEY_TOTAL, 0
                                ),
                                error = info.outputData.getString(
                                    ChapterDownloadWorker.KEY_ERROR
                                )
                            )
                        }
                        withContext(Dispatchers.Main) {
                            val reduction = reduceWorkSnapshots(
                                snapshots, cancellingKeys.toSet()
                            )
                            // Only keys present in this snapshot are
                            // touched: an optimistic enqueue not yet
                            // visible to WorkManager keeps its entry.
                            for (key in snapshots.map { it.key }.toSet()) {
                                val progress = reduction.active[key]
                                if (progress != null) {
                                    activeDownloads[key] = true
                                    downloadProgress[key] = progress
                                } else {
                                    activeDownloads.remove(key)
                                    downloadProgress.remove(key)
                                }
                            }
                            cancellingKeys.removeAll(
                                reduction.terminalKeys
                            )
                            var succeeded = false
                            for (id in reduction.succeededIds) {
                                if (knownSucceeded.add(id)) {
                                    succeeded = true
                                }
                            }
                            for (failure in reduction.failed) {
                                if (knownFailed.add(failure.id)) {
                                    setDownloadError(
                                        failure.error
                                            ?: "Download chapter gagal. " +
                                            "Cek koneksi lalu coba lagi."
                                    )
                                }
                            }
                            if (succeeded) {
                                // Historical successes (first
                                // emission after restart) must not
                                // erase a current failure message;
                                // enqueue clears it instead.
                                onDownloadSucceeded()
                            }
                            val currentIds =
                                snapshots.map { it.id }.toSet()
                            knownSucceeded.retainAll(currentIds)
                            knownFailed.retainAll(currentIds)
                        }
                    }
            }
        }
    }

    /**
     * Build the unique work request for one chapter. KEEP policy at
     * enqueue time (see [enqueueChapterDownload]) is what makes a
     * second tap / second screen a no-op instead of a duplicate
     * download of the same chapter. Expedited so it starts now and
     * runs as a foreground service with a progress notification;
     * when the expedited quota is exhausted it degrades to regular
     * work instead of failing. Network constraint + exponential
     * backoff: a dead connection retries instead of dying.
     */
    internal fun chapterWorkRequest(
        key: String,
        input: androidx.work.Data,
        payloadId: String? = null
    ): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(input)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS
            )
            .setExpedited(
                OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST
            )
            .addTag(WORK_TAG)
            .addTag(key)
            .apply {
                if (payloadId != null) {
                    addTag(PAYLOAD_TAG_PREFIX + payloadId)
                }
            }
            .build()

    /**
     * Enqueue [request] as unique work named [key]. Returns false
     * only when there is no context yet (download cannot start);
     * an already-queued chapter returns true because the download
     * the user asked for is already on its way. KEEP makes a
     * second tap a no-op, except right after a cancel: the old
     * work is still cancelling, KEEP would swallow the fresh
     * request and the UI would claim a download that never runs,
     * so that one case REPLACEs the cancelling work.
     */
    internal suspend fun enqueue(
        key: String,
        request: OneTimeWorkRequest
    ): Boolean {
        val ctx = contextProvider() ?: return false
        val policy = if (cancellingKeys.remove(key)) {
            ExistingWorkPolicy.REPLACE
        } else {
            ExistingWorkPolicy.KEEP
        }
        withContext(Dispatchers.Main) {
            activeDownloads[key] = true
            if (key !in downloadProgress) downloadProgress[key] = -1f
            setDownloadError(null)
        }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            key, policy, request
        )
        return true
    }

    /** True while [key]'s cancel is still in flight (see [cancellingKeys]). */
    internal fun isCancelling(key: String): Boolean = key in cancellingKeys

    /**
     * Cancel by work key: the one path every cancel affordance
     * (UI button, notification Batal) must take, because it marks
     * [cancellingKeys] before cancelling. WorkManager's own
     * createCancelPendingIntent bypassed the mark, so an immediate
     * re-download after a notification cancel was swallowed by
     * KEEP and the observer could resurrect the stale RUNNING
     * state (21 Dec 2026 re-check).
     */
    internal fun cancelWorkKey(
        key: String
    ): androidx.work.Operation? {
        val ctx = contextProvider() ?: return null
        // Mark before cancelling: the observer may still deliver
        // a RUNNING snapshot, and an immediate re-download must
        // REPLACE instead of being kept-away (see enqueue).
        cancellingKeys += key
        val operation =
            WorkManager.getInstance(ctx).cancelUniqueWork(key)
        // Clear optimistically; the observer confirms on CANCELLED.
        // A worker mid-swap keeps its integrity guarantees: staging
        // is discarded, any previous good copy stays untouched.
        activeDownloads.remove(key)
        downloadProgress.remove(key)
        return operation
    }
}
