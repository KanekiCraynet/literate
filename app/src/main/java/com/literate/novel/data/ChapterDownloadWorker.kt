package com.literate.novel.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.literate.novel.MainActivity
import kotlinx.coroutines.CancellationException
import com.literate.novel.core.AppLog

/**
 * Runs one chapter download (novel or comic) as expedited unique
 * work enqueued by [DownloadManager]. WorkManager persists the
 * request, so the download survives process death and device
 * reboot; a failed attempt retries with the exponential backoff
 * set on the request, up to [MAX_ATTEMPTS] attempts total.
 *
 * The worker is a thin shell: the download bodies in
 * [DownloadManager.runNovelDownload] / [DownloadManager.runComicDownload]
 * keep their staging/swap/validation integrity rules untouched.
 * This class only adds foreground progress notification, progress
 * data for the UI observer, and the retry decision: transient
 * failures retry with backoff, permanent failures stop at once,
 * and a terminal failure posts a notification plus output data
 * for the in-app message instead of failing silently.
 */
class ChapterDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // A worker can be the first thing running in a fresh
        // process (queue resumed after a kill), before MainActivity
        // ever ran its init sequence. Mirror the pieces the
        // download bodies depend on: cache dirs, download root +
        // SAF export prefs, guest settings (auto-translate), and
        // the age gate adult comic sources check.
        LiterateCache.init(applicationContext)
        DownloadManager.init(applicationContext)
        AgeGate.init(applicationContext)
        GuestStorage.init(applicationContext)
        NovelRepository.initGuestData()

        // Payload (title/path/URL) lives in a file: input Data
        // carries only kind + work key, because Data caps at
        // 10 KB and a long title/path used to crash the enqueue.
        // Work queued before this change still carries the old
        // fields in input Data; fall back to those.
        val payloadId = inputData.getString(KEY_PAYLOAD_ID).orEmpty()
        val payload = payloadId.takeIf { it.isNotBlank() }?.let {
            DownloadWorkPayloadStore.read(applicationContext, it)
        } ?: DownloadWorkPayload(
            kind = inputData.getString(KEY_KIND).orEmpty(),
            id = inputData.getString(KEY_ID).orEmpty(),
            title = inputData.getString(KEY_TITLE).orEmpty(),
            number = inputData.getInt(KEY_NUMBER, 0),
            postId = inputData.getInt(KEY_POST_ID, -1)
                .takeIf { it >= 0 },
            externalUrl = inputData.getString(KEY_EXTERNAL_URL)
                ?.takeIf { it.isNotBlank() },
            path = inputData.getString(KEY_PATH).orEmpty()
        )
        val title = payload.title.take(MAX_TITLE_LENGTH)
        // Android 12+: expedited quota exhausted + app in
        // background makes setForeground throw
        // ForegroundServiceStartNotAllowedException. That must
        // not fail the download permanently: fall back to running
        // without the foreground notification (WorkManager
        // reschedules if the system stops us) and let the normal
        // retry decision handle real failures.
        val foreground = trySetForeground {
            setForeground(createForegroundInfo(title, 0, 0))
        }
        var lastDone = -1
        val onProgress: (Int, Int) -> Unit = { done, total ->
            if (done != lastDone) {
                lastDone = done
                setProgressAsync(progressData(done, total))
                if (foreground) {
                    setForegroundAsync(
                        createForegroundInfo(title, done, total)
                    )
                }
            }
        }

        val outcome = try {
            when (payload.kind) {
                KIND_NOVEL -> DownloadManager.runNovelDownload(
                    novelId = payload.id,
                    chapter = ChapterItem(
                        number = payload.number,
                        title = payload.title,
                        postId = payload.postId,
                        externalUrl = payload.externalUrl
                    ),
                    onProgress = onProgress
                )
                KIND_COMIC -> DownloadManager.runComicDownload(
                    comicId = payload.id,
                    chapter = ComicChapter(
                        number = payload.number,
                        title = payload.title,
                        path = payload.path
                    ),
                    onProgress = onProgress
                )
                else -> DownloadManager.DownloadOutcome
                    .PERMANENT_FAILURE
            }
        } catch (ce: CancellationException) {
            // Cancelled from the UI/notification: validated
            // staging pages stay for resume; let WorkManager
            // record the cancellation instead of a retry.
            throw ce
        } catch (_: Exception) {
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
        }
        // Payload file lives until a terminal outcome; a retry
        // still needs it. Cancellation keeps it too (the next
        // enqueue of the same key overwrites, prune bounds rest).
        if (outcome == DownloadManager.DownloadOutcome.SUCCESS ||
            !shouldRetry(outcome, runAttemptCount)
        ) {
            if (payloadId.isNotBlank()) {
                DownloadWorkPayloadStore.delete(
                    applicationContext, payloadId
                )
            }
        }
        return when {
            outcome == DownloadManager.DownloadOutcome.SUCCESS ->
                Result.success()
            shouldRetry(outcome, runAttemptCount) -> Result.retry()
            else -> {
                val message = failureMessage(outcome, title)
                notifyFailure(message)
                Result.failure(
                    workDataOf(
                        KEY_ERROR to message,
                        KEY_TITLE to title
                    )
                )
            }
        }
    }

    /** Terminal-failure notification; tap opens the app. */
    private fun notifyFailure(message: String) {
        ensureChannel(applicationContext)
        val notificationId = failureNotificationIdFor(id)
        val openApp = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(
            applicationContext, CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Download gagal")
            .setContentText(message)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(message)
            )
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        runCatching {
            applicationContext.getSystemService(
                NotificationManager::class.java
            )?.notify(notificationId, notification)
        }
        // No POST_NOTIFICATIONS grant: the observer still shows
        // the message in Profil from the failure output data.
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(
            (inputData.getString(KEY_PAYLOAD_ID)
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    DownloadWorkPayloadStore.read(applicationContext, it)
                        ?.title
                }
                ?: inputData.getString(KEY_TITLE).orEmpty())
                .take(MAX_TITLE_LENGTH),
            0, 0
        )

    private fun createForegroundInfo(
        title: String,
        done: Int,
        total: Int
    ): ForegroundInfo {
        ensureChannel(applicationContext)
        val notificationId = notificationIdFor(id)
        val openApp = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification =
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Mengunduh chapter")
                .setContentText(
                    if (total > 0) {
                        "$title · $done/$total halaman"
                    } else {
                        title
                    }
                )
                .setProgress(total, done, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Batal",
                    cancelPendingIntent(notificationId)
                )
                .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    /**
     * Batal action: route through DownloadCancelReceiver so the
     * key is marked cancelling before the work is cancelled (an
     * immediate re-download must REPLACE, not be kept away).
     * Work queued before the work key entered input Data has no
     * key to mark; fall back to WorkManager's own cancel intent.
     */
    private fun cancelPendingIntent(notificationId: Int): PendingIntent {
        val workKey = inputData.getString(KEY_WORK_KEY)
            ?.takeIf { it.isNotBlank() }
            ?: return WorkManager.getInstance(applicationContext)
                .createCancelPendingIntent(id)
        val intent = Intent(
            applicationContext, DownloadCancelReceiver::class.java
        ).apply {
            action = DownloadCancelReceiver.ACTION_CANCEL_DOWNLOAD
            // Distinct data per key: PendingIntent identity ignores
            // extras, so two chapters' Batal actions must differ
            // by data (and request code) or one would cancel the
            // other chapter.
            data = android.net.Uri.parse(
                "literate://cancel-download/" +
                    android.net.Uri.encode(workKey)
            )
            putExtra(DownloadCancelReceiver.EXTRA_WORK_KEY, workKey)
        }
        return PendingIntent.getBroadcast(
            applicationContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val KIND_NOVEL = "novel"
        const val KIND_COMIC = "comic"

        const val KEY_KIND = "kind"
        /** Small bounded key for observer/cancel matching. */
        const val KEY_WORK_KEY = "work_key"
        /** Per-request payload file id (UUID). */
        const val KEY_PAYLOAD_ID = "payload_id"
        // Legacy input keys, read only for work queued before the
        // payload-file change; never written anymore.
        const val KEY_ID = "id"
        const val KEY_TITLE = "title"
        const val KEY_NUMBER = "number"
        const val KEY_POST_ID = "post_id"
        const val KEY_EXTERNAL_URL = "external_url"
        const val KEY_PATH = "path"

        /** Progress data keys read by the DownloadManager observer. */
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"

        /** Terminal failure message in the failure output data. */
        const val KEY_ERROR = "error"

        /** Total attempts including the first; backoff is on the request. */
        const val MAX_ATTEMPTS = 3

        private const val CHANNEL_ID = "literate_downloads"

        /** Notification/output titles stay bounded. */
        internal const val MAX_TITLE_LENGTH = 200

        /**
         * Stable per-work notification id: parallel chapter
         * downloads must not overwrite each other's progress
         * notification (and its chapter-specific cancel action).
         * Derived from the work UUID, so retries of the same
         * request keep the same notification. Full 30-bit hash
         * space (the old 16-bit mask collided constantly) offset
         * clear of the app's fixed notification ids (1001-1004).
         */
        internal fun notificationIdFor(workId: java.util.UUID): Int =
            NOTIFICATION_ID_OFFSET + (workId.hashCode() and 0x3FFF_FFFF)

        private const val NOTIFICATION_ID_OFFSET = 100_000

        /** Retry while attempts remain; [runAttemptCount] starts at 0. */
        internal fun shouldRetry(runAttemptCount: Int): Boolean =
            runAttemptCount < MAX_ATTEMPTS - 1

        /** Only transient failures earn another attempt. */
        internal fun shouldRetry(
            outcome: DownloadManager.DownloadOutcome,
            runAttemptCount: Int
        ): Boolean =
            outcome ==
                DownloadManager.DownloadOutcome.TRANSIENT_FAILURE &&
                shouldRetry(runAttemptCount)

        internal fun failureMessage(
            outcome: DownloadManager.DownloadOutcome,
            title: String
        ): String {
            val name = title.ifBlank { "Chapter" }
            return if (outcome ==
                DownloadManager.DownloadOutcome.PERMANENT_FAILURE
            ) {
                "Download gagal: $name tidak tersedia dari " +
                    "sumbernya, jadi tidak dicoba ulang."
            } else {
                "Download gagal: $name belum tersimpan. " +
                    "Cek koneksi lalu coba lagi."
            }
        }

        /** Distinct from the progress notification of the same work. */
        internal fun failureNotificationIdFor(
            workId: java.util.UUID
        ): Int = NOTIFICATION_ID_OFFSET +
            ((workId.hashCode() xor 0x2A2A_2A2A) and 0x3FFF_FFFF)

        /**
         * Run [block] (setForeground) without letting its failure
         * kill the download. Cancellation still propagates.
         */
        internal suspend fun trySetForeground(
            block: suspend () -> Unit
        ): Boolean = try {
            block()
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("ChapterDownloadWorker", e)
            false
        }

        internal fun progressData(done: Int, total: Int): Data =
            workDataOf(KEY_DONE to done, KEY_TOTAL to total)

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(
                NotificationManager::class.java
            ) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Download chapter",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description =
                        "Progres download chapter di latar belakang"
                }
            )
        }
    }
}
