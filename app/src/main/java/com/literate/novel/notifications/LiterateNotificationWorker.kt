package com.literate.novel.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.IndoWebNovelApi
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.NovelProviders
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one scheduled notification check (new chapters,
 * recommendation, or reading reminder) as unique WorkManager work.
 *
 * The checks used to run inside [LiterateNotificationReceiver]
 * under goAsync(): the chapter check walks up to 4 novels
 * sequentially with a 15 s timeout each, far past the ~10 s
 * broadcast window, so the process could be killed mid-check and
 * the notification (and its seen-count state) lost. WorkManager
 * persists the request and gives the check a real execution
 * window; the receiver now only enqueues.
 */
class LiterateNotificationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_ACTION) ?: return Result.failure()
        val appCtx = applicationContext
        // A worker can be the first thing running in a fresh
        // process, before MainActivity ran its init sequence.
        GuestStorage.init(appCtx)
        LiterateCache.init(appCtx)

        // Fresh settings at execution time: the alarm may have
        // been armed hours ago and the user may since have turned
        // notifications off, entered quiet time, or revoked the
        // permission. (The receiver already re-armed the chain.)
        val settings = GuestStorage.loadNotificationSettings()

        if (!settings.appNotification ||
            LiterateNotificationManager.isInQuietTime(settings) ||
            !LiterateNotificationManager.hasPermission(appCtx)
        ) {
            return Result.success()
        }

        return try {
            when (action) {
                LiterateNotificationReceiver.ACTION_CHECK_NEW_CHAPTERS -> {
                    if (settings.newChapter) handleNewChapters(appCtx)
                    // Await the check: it launches on AppUpdater's own
                    // scope, and returning success before it finishes
                    // would let WorkManager stop the process and lose
                    // the update notification.
                    com.literate.novel.data.AppUpdater.checkForUpdate(appCtx)?.join()
                }
                LiterateNotificationReceiver.ACTION_RECOMMENDATION ->
                    if (settings.novelRecommendation) handleRecommendation(appCtx)
                LiterateNotificationReceiver.ACTION_READING_REMINDER ->
                    if (settings.readingReminder) handleReadingReminder(appCtx)
                else -> return Result.failure()
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Transient provider/network failures get WorkManager's
            // backoff; a permanently broken check stops instead of
            // retrying until the next alarm supersedes it anyway.
            if (runAttemptCount < MAX_ATTEMPTS - 1) Result.retry() else Result.failure()
        }
    }

    private suspend fun handleNewChapters(context: Context) {
        val shelves = GuestStorage.loadBookshelves()
        if (shelves.isEmpty()) return
        if (NovelRepository.novels.isEmpty()) {
            NovelRepository.initGuestData()
        }
        val pool = (NovelRepository.novels + NovelRepository.remoteNovels).distinctBy { it.id }
        val statePrefs = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)

        for (novelId in shelves.keys.take(4)) {
            val novel = pool.firstOrNull { it.id == novelId } ?: continue
            val knownKey = "seen_ch_$novelId"
            val prevCount = statePrefs.getInt(knownKey, novel.chapters)
            var latestCount = novel.chapters

            val provider = NovelProviders.byId(novel.id)
            if (provider != null) {
                val detail = withTimeoutOrNull(15000L) {
                    runCatching {
                        provider.fetchDetail(provider.slugOf(novel.id))
                    }.getOrNull()
                }
                if (detail != null && detail.chapters > latestCount) {
                    latestCount = detail.chapters
                }
            }

            if (latestCount > prevCount && prevCount > 0) {
                statePrefs.edit().putInt(knownKey, latestCount).apply()
                LiterateNotificationManager.showNewChapterNotification(
                    context = context,
                    title = novel.title,
                    addedCount = latestCount - prevCount
                )
                break
            } else if (!statePrefs.contains(knownKey) && latestCount > 0) {
                statePrefs.edit().putInt(knownKey, latestCount).apply()
            }
        }
    }

    private suspend fun handleRecommendation(context: Context) {
        if (NovelRepository.novels.isEmpty()) {
            NovelRepository.initGuestData()
        }
        val profile = GuestStorage.loadProfile().first
        val favGenres = profile.favoriteGenres.map { it.lowercase() }.toSet()
        val shelves = GuestStorage.loadBookshelves().keys
        val progress = GuestStorage.loadReadingProgress().keys

        val candidates = (NovelRepository.remoteNovels + NovelRepository.novels)
            .distinctBy { it.id }
            .filter { it.id !in shelves && it.id !in progress }
            .ifEmpty {
                withTimeoutOrNull(8000L) {
                    runCatching { IndoWebNovelApi.fetchCatalog(1, "").novels }
                        .getOrDefault(emptyList())
                }.orEmpty()
            }

        val picked = candidates.firstOrNull { n ->
            favGenres.isNotEmpty() && n.genres.any { it.lowercase() in favGenres }
        } ?: candidates.firstOrNull() ?: return

        LiterateNotificationManager.showRecommendationNotification(
            context = context,
            novelTitle = picked.title,
            genre = picked.genres.firstOrNull()
        )
    }

    private fun handleReadingReminder(context: Context) {
        if (NovelRepository.novels.isEmpty()) {
            NovelRepository.initGuestData()
        }
        val progress = GuestStorage.loadReadingProgress()
        val lastEntry = progress.entries.maxByOrNull { it.value.currentChapter }
        val pool = (NovelRepository.novels + NovelRepository.remoteNovels).distinctBy { it.id }
        val lastTitle = lastEntry?.let { entry ->
            pool.firstOrNull { it.id == entry.key }?.title
        }
        LiterateNotificationManager.showReadingReminderNotification(context, lastTitle)
    }

    companion object {
        const val KEY_ACTION = "action"
        private const val PREFS_STATE = "literate_notif_state_v1"
        private const val MAX_ATTEMPTS = 3

        /**
         * Enqueue one check as unique work. KEEP: a duplicate alarm
         * (or a boot catch-up racing the regular alarm) must not
         * run the same check twice; the already-queued run reads
         * fresh settings when it executes.
         * Chapter/recommendation checks need the network, so they
         * wait for connectivity instead of failing offline; the
         * reminder is local and runs immediately.
         */
        fun enqueue(context: Context, action: String) {
            val needsNetwork =
                action != LiterateNotificationReceiver.ACTION_READING_REMINDER
            val request = OneTimeWorkRequestBuilder<LiterateNotificationWorker>()
                .setInputData(workDataOf(KEY_ACTION to action))
                .apply {
                    if (needsNetwork) {
                        setConstraints(
                            Constraints.Builder()
                                .setRequiredNetworkType(NetworkType.CONNECTED)
                                .build()
                        )
                    }
                }
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork("literate-notif-$action", ExistingWorkPolicy.KEEP, request)
        }
    }
}
