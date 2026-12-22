package com.literate.novel.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.IndoWebNovelApi
import com.literate.novel.data.NovelProviders
import com.literate.novel.data.NovelRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class LiterateNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_CHECK_NEW_CHAPTERS = "com.literate.novel.action.CHECK_NEW_CHAPTERS"
        const val ACTION_RECOMMENDATION = "com.literate.novel.action.RECOMMENDATION"
        const val ACTION_READING_REMINDER = "com.literate.novel.action.READING_REMINDER"
        private const val PREFS_STATE = "literate_notif_state_v1"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        GuestStorage.init(appCtx)
        LiterateCache.init(appCtx)

        val settings = GuestStorage.loadNotificationSettings()
        LiterateNotificationScheduler.syncSchedule(
            appCtx, settings,
            chapterFired = action == ACTION_CHECK_NEW_CHAPTERS
        )

        if (!settings.appNotification ||
            LiterateNotificationManager.isInQuietTime(settings) ||
            !LiterateNotificationManager.hasPermission(appCtx)
        ) {
            return
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_CHECK_NEW_CHAPTERS -> {
                        if (settings.newChapter) handleNewChapters(appCtx)
                        com.literate.novel.data.AppUpdater.checkForUpdate(appCtx)
                    }
                    ACTION_RECOMMENDATION -> if (settings.novelRecommendation) handleRecommendation(appCtx)
                    ACTION_READING_REMINDER -> if (settings.readingReminder) handleReadingReminder(appCtx)
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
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
}
