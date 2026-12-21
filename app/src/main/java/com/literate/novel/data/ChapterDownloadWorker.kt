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
 * data for the UI observer, and the retry decision.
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

        val title = inputData.getString(KEY_TITLE).orEmpty()
        setForeground(createForegroundInfo(title, 0, 0))
        var lastDone = -1
        val onProgress: (Int, Int) -> Unit = { done, total ->
            if (done != lastDone) {
                lastDone = done
                setProgressAsync(progressData(done, total))
                setForegroundAsync(createForegroundInfo(title, done, total))
            }
        }

        val ok = try {
            when (inputData.getString(KEY_KIND)) {
                KIND_NOVEL -> DownloadManager.runNovelDownload(
                    novelId = inputData.getString(KEY_ID).orEmpty(),
                    chapter = ChapterItem(
                        number = inputData.getInt(KEY_NUMBER, 0),
                        title = title,
                        postId = inputData.getInt(KEY_POST_ID, -1)
                            .takeIf { it >= 0 },
                        externalUrl = inputData
                            .getString(KEY_EXTERNAL_URL)
                            ?.takeIf { it.isNotBlank() }
                    ),
                    onProgress = onProgress
                )
                KIND_COMIC -> DownloadManager.runComicDownload(
                    comicId = inputData.getString(KEY_ID).orEmpty(),
                    chapter = ComicChapter(
                        number = inputData.getInt(KEY_NUMBER, 0),
                        title = title,
                        path = inputData.getString(KEY_PATH).orEmpty()
                    ),
                    onProgress = onProgress
                )
                else -> false
            }
        } catch (ce: CancellationException) {
            // Cancelled from the UI/notification: staging cleanup
            // already ran in the body; let WorkManager record the
            // cancellation instead of converting it to a retry.
            throw ce
        } catch (_: Exception) {
            false
        }
        return when {
            ok -> Result.success()
            shouldRetry(runAttemptCount) -> Result.retry()
            else -> Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(
            inputData.getString(KEY_TITLE).orEmpty(), 0, 0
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
                    WorkManager.getInstance(applicationContext)
                        .createCancelPendingIntent(id)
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

    companion object {
        const val KIND_NOVEL = "novel"
        const val KIND_COMIC = "comic"

        const val KEY_KIND = "kind"
        const val KEY_ID = "id"
        const val KEY_TITLE = "title"
        const val KEY_NUMBER = "number"
        const val KEY_POST_ID = "post_id"
        const val KEY_EXTERNAL_URL = "external_url"
        const val KEY_PATH = "path"

        /** Progress data keys read by the DownloadManager observer. */
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"

        /** Total attempts including the first; backoff is on the request. */
        const val MAX_ATTEMPTS = 3

        private const val CHANNEL_ID = "literate_downloads"
        private const val NOTIFICATION_ID_BASE = 4201

        /**
         * Stable per-work notification id: parallel chapter
         * downloads must not overwrite each other's progress
         * notification (and its chapter-specific cancel action).
         * Derived from the work UUID, so retries of the same
         * request keep the same notification.
         */
        internal fun notificationIdFor(workId: java.util.UUID): Int =
            NOTIFICATION_ID_BASE + (workId.hashCode() and 0xFFFF)

        /** Retry while attempts remain; [runAttemptCount] starts at 0. */
        internal fun shouldRetry(runAttemptCount: Int): Boolean =
            runAttemptCount < MAX_ATTEMPTS - 1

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
