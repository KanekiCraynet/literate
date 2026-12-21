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

        val title = inputData.getString(KEY_TITLE).orEmpty()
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

        /** Terminal failure message in the failure output data. */
        const val KEY_ERROR = "error"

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
        ): Int = notificationIdFor(workId) + 0x10000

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
        } catch (_: Exception) {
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
