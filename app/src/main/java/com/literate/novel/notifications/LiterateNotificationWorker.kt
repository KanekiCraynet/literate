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
import com.literate.novel.data.AgeGate
import com.literate.novel.data.ComicRepository
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.IndoWebNovelApi
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.NovelProviders
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one scheduled notification check (new chapters,
 * recommendation, or reading reminder) as unique WorkManager work.
 *
 * The checks used to run inside [LiterateNotificationReceiver]
 * under goAsync(): the chapter check walks every shelved novel
 * and comic with a 15 s timeout each, far past the ~10 s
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

    /**
     * Check EVERY shelved title (novels and comics), not just the
     * first few: the old take(4) + break meant titles past the
     * fourth shelf slot never notified, and only one hit per run
     * was ever reported. Checks run with bounded parallelism so a
     * large shelf still finishes inside the WorkManager window
     * without hammering one provider with dozens of requests at
     * once. All hits land in one summary notification.
     *
     * Seen counts persist per title; a title seen for the first
     * time only seeds its count (no notification flood on the
     * first run after install/restore).
     */
    private suspend fun handleNewChapters(context: Context) {
        val novelShelves = GuestStorage.loadBookshelves()
        val comicShelves = GuestStorage.loadComicBookshelves()
        if (novelShelves.isEmpty() && comicShelves.isEmpty()) return
        if (NovelRepository.novels.isEmpty()) {
            NovelRepository.initGuestData()
        }
        // Comic detail lookup needs the age gate and the bookmarked
        // metas ComicRepository seeds its lookup from; a worker may
        // be the first code running in this process.
        AgeGate.init(context)
        val pool = (NovelRepository.novels + NovelRepository.remoteNovels)
            .distinctBy { it.id }.associateBy { it.id }
        val comicMetas = GuestStorage.loadBookmarkedComicMetas()
            .associateBy { it.id }
        val statePrefs = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        val gate = Semaphore(MAX_PARALLEL_CHECKS)

        val hits = coroutineScope {
            val novelChecks = novelShelves.keys.map { novelId ->
                async {
                    gate.withPermit {
                        checkNovel(novelId, pool[novelId], statePrefs)
                    }
                }
            }
            val comicChecks = comicShelves.keys.map { comicId ->
                async {
                    gate.withPermit {
                        checkComic(comicId, comicMetas[comicId], statePrefs)
                    }
                }
            }
            (novelChecks + comicChecks).awaitAll().filterNotNull()
        }

        if (hits.isNotEmpty()) {
            LiterateNotificationManager.showNewChaptersSummary(context, hits)
        }
    }

    private suspend fun checkNovel(
        novelId: String,
        known: com.literate.novel.data.Novel?,
        statePrefs: android.content.SharedPreferences
    ): LiterateNotificationManager.ChapterHit? {
        // Locked gate: adult titles never reach a notification.
        // The comic path already gates through loadDetailIfNeeded;
        // the novel path fetched detail directly, so a shelved
        // adult novel leaked its title/count while locked.
        if (!AgeGate.isAdult() &&
            (known?.isAdult == true || AgeGate.isAdultItem(novelId))
        ) return null
        var title = known?.title
        var latestCount = known?.chapters ?: 0
        val provider = NovelProviders.byId(novelId)
        if (provider != null) {
            // Fetch even when the novel is not in the local pool:
            // shelved titles from search/cloud may never have
            // entered the catalog lists, and the detail response
            // carries both title and chapter count.
            val detail = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                runCatching {
                    provider.fetchDetail(provider.slugOf(novelId))
                }.getOrNull()
            }
            if (detail != null) {
                if (detail.isAdult) {
                    AgeGate.rememberAdultItems(listOf(novelId))
                    if (!AgeGate.isAdult()) return null
                }
                if (title.isNullOrBlank()) title = detail.title
                if (detail.chapters > latestCount) {
                    latestCount = detail.chapters
                }
            }
        }
        if (title.isNullOrBlank() || latestCount <= 0) return null
        return recordSeen(
            statePrefs = statePrefs,
            key = "seen_ch_$novelId",
            latestCount = latestCount,
            title = title,
            targetType = LiterateNotificationManager.TARGET_NOVEL,
            targetId = novelId
        )
    }

    private suspend fun checkComic(
        comicId: String,
        meta: com.literate.novel.data.ComicItem?,
        statePrefs: android.content.SharedPreferences
    ): LiterateNotificationManager.ChapterHit? {
        // loadDetailIfNeeded resolves through ComicRepository's
        // lookup (seeded from bookmarked metas) and returns null
        // for gated adult titles while locked, so locked titles
        // never leak into a notification.
        if (meta != null) ComicRepository.registerComics(listOf(meta))
        val detail = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
            runCatching { ComicRepository.loadDetailIfNeeded(comicId) }
                .getOrNull()
        } ?: return null
        val latestCount = maxOf(detail.chapters.size, detail.estimatedChapters)
        if (detail.title.isBlank() || latestCount <= 0) return null
        return recordSeen(
            statePrefs = statePrefs,
            key = "seen_ch_comic_$comicId",
            latestCount = latestCount,
            title = detail.title,
            targetType = LiterateNotificationManager.TARGET_COMIC,
            targetId = comicId
        )
    }

    /**
     * Compare [latestCount] with the persisted seen count. First
     * sight seeds silently; growth records the new count and
     * returns a hit; a provider answering with fewer chapters
     * than seen keeps the higher seen count so recovery to the
     * old total does not re-notify.
     */
    private fun recordSeen(
        statePrefs: android.content.SharedPreferences,
        key: String,
        latestCount: Int,
        title: String,
        targetType: String,
        targetId: String
    ): LiterateNotificationManager.ChapterHit? {
        if (!statePrefs.contains(key)) {
            statePrefs.edit().putInt(key, latestCount).apply()
            return null
        }
        val prevCount = statePrefs.getInt(key, latestCount)
        if (latestCount <= prevCount || prevCount <= 0) return null
        statePrefs.edit().putInt(key, latestCount).apply()
        return LiterateNotificationManager.ChapterHit(
            title = title,
            addedCount = latestCount - prevCount,
            targetType = targetType,
            targetId = targetId
        )
    }

    private suspend fun handleRecommendation(context: Context) {
        AgeGate.init(context)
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
            .filter {
                AgeGate.isAdult() ||
                    (!it.isAdult && !AgeGate.isAdultItem(it.id))
            }
            .ifEmpty {
                withTimeoutOrNull(8000L) {
                    runCatching { IndoWebNovelApi.fetchCatalog(1, "").novels }
                        .getOrDefault(emptyList())
                }.orEmpty()
                    .filter {
                        AgeGate.isAdult() ||
                            (!it.isAdult &&
                                !AgeGate.isAdultItem(it.id))
                    }
            }

        val picked = candidates.firstOrNull { n ->
            favGenres.isNotEmpty() && n.genres.any { it.lowercase() in favGenres }
        } ?: candidates.firstOrNull() ?: return

        LiterateNotificationManager.showRecommendationNotification(
            context = context,
            novelTitle = picked.title,
            genre = picked.genres.firstOrNull(),
            novelId = picked.id
        )
    }

    private fun handleReadingReminder(context: Context) {
        if (NovelRepository.novels.isEmpty()) {
            NovelRepository.initGuestData()
        }
        AgeGate.init(context)
        val progress = GuestStorage.loadReadingProgress()
        val lastEntry = progress.entries.maxByOrNull { it.value.currentChapter }
        val pool = (NovelRepository.novels + NovelRepository.remoteNovels).distinctBy { it.id }
        val lastNovel = lastEntry?.let { entry ->
            pool.firstOrNull { it.id == entry.key }
        }
        // Locked gate: neither the adult title nor a deep link
        // into it leaves in the reminder.
        val gated = lastEntry != null && !AgeGate.isAdult() &&
            (lastNovel?.isAdult == true ||
                AgeGate.isAdultItem(lastEntry.key))
        LiterateNotificationManager.showReadingReminderNotification(
            context,
            if (gated) null else lastNovel?.title,
            if (gated) null else lastEntry?.key
        )
    }

    companion object {
        const val KEY_ACTION = "action"
        private const val PREFS_STATE = "literate_notif_state_v1"
        private const val MAX_ATTEMPTS = 3
        private const val MAX_PARALLEL_CHECKS = 4
        private const val CHECK_TIMEOUT_MS = 15000L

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
