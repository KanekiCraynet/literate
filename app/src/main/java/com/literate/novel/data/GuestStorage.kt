package com.literate.novel.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.literate.novel.data.db.LiterateDatabase
import com.literate.novel.data.db.BookshelfDao
import com.literate.novel.data.db.BookshelfEntity
import com.literate.novel.data.db.ReadingProgressEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SavedUserReview(
    val novelId: String,
    val novelTitle: String,
    val review: ReviewItem
)

data class ReaderPrefs(
    val themeName: String = "DARK",
    val fontSizeSp: Int = 16,
    val lineHeightMultiplier: Float = 1.7f,
    val useSerifFont: Boolean = true
)

data class AppSettings(
    val appTheme: String = "AMOLED",
    val customFontName: String = "",
    val customFontPath: String = "",
    val readerFontStyle: String = "SANS",
    val autoNextChapterScroll: Boolean = true,
    val fullscreenReader: Boolean = true,
    val keepScreenOn: Boolean = true,
    val autoTranslateId: Boolean = true,
    val autoPreloadNext: Boolean = true
)

data class ReaderScrollPosition(
    val chapterNumber: Int,
    val itemIndex: Int,
    val scrollOffset: Int
)

data class WordReplaceRule(
    val from: String,
    val to: String,
    val wholeWord: Boolean = true
)

object GuestStorage {
    private const val PREFS_NAME = "literate_guest_storage_v1"

    /**
     * Local JSON caps. Comic progress and bookmarked meta have no
     * Room table (shelves/progress maps do), so these blobs are
     * the only local copy: the old caps (50 progress, 100 meta)
     * silently dropped older entries, and shelf items past the
     * meta cap had no title/cover to render with, so they
     * vanished from the library while still on the shelf.
     * Entries are a few hundred bytes each, so 500/1000 stays
     * well under a megabyte of prefs JSON while covering any
     * realistic library; newest entries are always kept.
     */
    internal const val MAX_COMIC_PROGRESS_ENTRIES = 500
    internal const val MAX_BOOKMARKED_COMIC_METAS = 1000

    /** Dedupe by comic (newest wins), newest first, capped. */
    internal fun cappedComicProgress(
        entries: List<ComicProgressEntry>
    ): List<ComicProgressEntry> = entries
        .groupBy { it.comicId }
        .values
        .map { dupes -> dupes.maxByOrNull { it.updatedAt }!! }
        .sortedByDescending { it.updatedAt }
        .take(MAX_COMIC_PROGRESS_ENTRIES)

    /** Input is newest-first; dedupe keeps the newest copy. */
    internal fun cappedBookmarkedMetas(
        metas: List<ComicItem>
    ): List<ComicItem> = metas
        .distinctBy { it.id }
        .take(MAX_BOOKMARKED_COMIC_METAS)

    /**
     * Set when a cap above actually drops entries, persisted
     * until dismissed and shown in Perpustakaan. The caps used
     * to drop the oldest progress/meta silently (21 Dec 2026
     * re-check): the user lost resume points and shelf covers
     * with no signal anything was gone.
     */
    var capDropNotice by mutableStateOf<String?>(null)
        private set

    // Pending dropped counts per category, accumulated until
    // dismissed: a pull that exceeds both caps, or repeated
    // single drops, must not replace the earlier warning.
    private fun composeCapDropNotice(): String? {
        val p = prefs ?: return capDropNotice
        val progress = p.getInt("cap_dropped_progress", 0)
        val meta = p.getInt("cap_dropped_meta", 0)
        if (progress <= 0 && meta <= 0) {
            return p.getString("cap_drop_notice", null)
        }
        val parts = mutableListOf<String>()
        if (progress > 0) {
            parts += "$progress progres baca komik tertua " +
                "(maksimal $MAX_COMIC_PROGRESS_ENTRIES)"
        }
        if (meta > 0) {
            parts += "$meta data komik tersimpan tertua " +
                "(maksimal $MAX_BOOKMARKED_COMIC_METAS)"
        }
        return "Batas penyimpanan lokal tercapai: " +
            parts.joinToString(" dan ") +
            " dihapus. Yang terbaru tetap tersimpan."
    }

    private fun recordCapDrop(category: String, dropped: Int) {
        if (dropped <= 0) return
        val p = prefs ?: return
        val key = "cap_dropped_$category"
        p.edit()
            .putInt(key, p.getInt(key, 0) + dropped)
            .remove("cap_drop_notice")
            .apply()
        capDropNotice = composeCapDropNotice()
    }

    fun dismissCapDropNotice() {
        capDropNotice = null
        prefs?.edit()
            ?.remove("cap_drop_notice")
            ?.remove("cap_dropped_progress")
            ?.remove("cap_dropped_meta")
            ?.apply()
    }

    private var prefs: SharedPreferences? = null

    // Settings + reader scroll persistence, extracted from this
    // god object (review 23 Dec 2026); delegation keeps every
    // existing call site and prefs key identical.
    private val settingsStore = GuestSettingsStore { prefs }
    private val sessionStore = GuestSessionStore { prefs }
    private val profileStore = GuestProfileStore { prefs }
    private val socialStore = GuestSocialStore { prefs }
    private val comicLibraryStore = GuestComicLibraryStore(
        prefsProvider = { prefs },
        recordCapDrop = { category, dropped ->
            recordCapDrop(category, dropped)
        }
    )
    private var appFilesDir: java.io.File? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        if (appFilesDir == null) {
            appFilesDir = context.applicationContext.filesDir
        }
        appContext = context.applicationContext
        capDropNotice = composeCapDropNotice()
        // Seed generations past any dirty marker a previous process
        // left, so a fresh save never reuses its number and hydration
        // cannot clear the new save's marker by mistake.
        prefs?.let { p ->
            shelfProgressStore.progressGen.set(
                maxOf(shelfProgressStore.progressGen.get(), p.getLong("room_progress_dirty_gen", 0L).toInt())
            )
            shelfProgressStore.novelShelfGen.set(
                maxOf(shelfProgressStore.novelShelfGen.get(), p.getLong("room_bookshelves_dirty_gen_novel", 0L).toInt())
            )
            shelfProgressStore.comicShelfGen.set(
                maxOf(shelfProgressStore.comicShelfGen.get(), p.getLong("room_bookshelves_dirty_gen_comic", 0L).toInt())
            )
        }
        hydrateRoomReadSource()
    }

    fun loadRemovedLegacyOffline(): Set<String> =
        prefs?.getStringSet("removed_legacy_offline", emptySet())
            ?.toSet().orEmpty()

    fun saveRemovedLegacyOffline(ids: Set<String>) {
        prefs?.edit()?.putStringSet("removed_legacy_offline", ids)
            ?.commit()
    }

    /** Novels whose stored progress/downloads already moved
     * from positional chapter numbers to source numbers
     * (23 Dec 2026). Migration runs once per novel, when a
     * complete detail list first loads. */
    fun loadSourceNumberMigrated(): Set<String> =
        prefs?.getStringSet("source_number_migrated", emptySet())
            ?.toSet().orEmpty()

    fun saveSourceNumberMigrated(ids: Set<String>) {
        prefs?.edit()?.putStringSet("source_number_migrated", ids)
            ?.commit()
    }

    private var appContext: Context? = null

    fun appContextOrNull(): Context? = appContext

    // All Room progress/bookshelf work (hydration, mirrors, logout
    // clear) runs on one FIFO writer thread so it commits in call
    // order: a pending import cannot resurrect a removed item, and an
    // older snapshot cannot overwrite a newer save. (A
    // limitedParallelism(1) view does not promise that order once a
    // job suspends.)
    private val roomScope = CoroutineScope(
        SupervisorJob() +
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "literate-room-writer").apply { isDaemon = true }
            }.asCoroutineDispatcher()
    )

    // Serializes Room job bodies across suspension points: the FIFO
    // dispatcher alone frees its thread while hydration waits in a
    // DAO call, letting a newer mirror commit before hydration's
    // older snapshot replaces it. Fair mutex keeps call order.
    private val roomMutex = Mutex()

    // Guards cache + generation updates so hydration cannot pass its
    // generation check and then publish over a concurrent save/clear.
    private val cacheLock = Any()

    // Serializes generation check + JSON commit on the writer with
    // the logout clear's generation bump + removal commit, so an
    // admitted save cannot restore JSON after logout removed it.
    private val commitLock = Any()

    // Bookshelf/progress caches, generations, and persistence live
    // in GuestShelfProgressStore; the Room mirrors stay here and
    // are passed in as callbacks.
    private val shelfProgressStore = GuestShelfProgressStore(
        prefsProvider = { prefs },
        cacheLock = cacheLock,
        commitLock = commitLock,
        roomScope = roomScope,
        roomMutex = roomMutex,
        mirrorBookshelves = { type, map, gen ->
            mirrorBookshelves(type, map, gen)
        },
        mirrorBookshelvesLocked = { type, map, gen ->
            mirrorBookshelvesLocked(type, map, gen)
        },
        mirrorProgress = { map, gen -> mirrorProgress(map, gen) },
        mirrorProgressLocked = { map, gen ->
            mirrorProgressLocked(map, gen)
        }
    )
    @Volatile private var hydrationQueued = false
    @Volatile private var hydrated = false
    private val hydrationListeners =
        java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /**
     * Repositories snapshot shelves/progress synchronously at startup,
     * before Room hydration can land; this lets them re-read once the
     * Room state is in. Fires immediately if hydration already ran.
     */
    fun addRoomHydrationListener(listener: () -> Unit) {
        hydrationListeners.add(listener)
        if (hydrated) notifyHydrationListener(listener)
    }

    // Listeners mutate repository UI state; run them on the main
    // thread so they serialize with reader actions instead of racing
    // them from the writer thread.
    private fun notifyHydrationListener(listener: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { listener() }
    }

    /**
     * Which copy wins at hydration. Legacy installs (pre read-source)
     * and domains whose last Room mirror failed trust JSON: the old
     * progress mirror was upsert-only, so Room can hold deleted rows
     * and mislabeled itemTypes that JSON never had. Otherwise Room
     * wins, with JSON as fallback when Room is empty (lost database,
     * failed import) but JSON still has data.
     */
    internal fun <V> reconcileRoomState(
        room: Map<String, V>,
        json: Map<String, V>,
        jsonWins: Boolean
    ): Map<String, V> = when {
        jsonWins -> json
        room.isEmpty() -> json
        else -> room
    }

    /**
     * Pre-upgrade Room stamps are not read times: the old mirror
     * stamped every novel with the moment of any full-map save, so
     * untouched progress looked freshly read and could beat a newer
     * cloud row in the per-item merge. Until the one-time flag is
     * set, treat Room stamps as unknown (0); JSON stamps only exist
     * if the new code wrote them, so they stay trusted.
     */
    internal fun sanitizeLegacyRoomStamps(
        room: Map<String, ReadingProgress>,
        stampsTrusted: Boolean
    ): Map<String, ReadingProgress> =
        if (stampsTrusted) room
        else room.mapValues { (_, prog) -> prog.copy(updatedAtMs = 0L) }

    /**
     * One-time legacy migration plus per-startup hydration: reconcile
     * Room against JSON, write the winner back to Room (full replace,
     * so deletions and the novel itemType label are repaired), then
     * serve reads from the hydrated caches. Queued first on the serial
     * writer; saves made while it runs bump their generation so their
     * newer cache is never overwritten, and their full-state mirrors
     * commit after this task and converge Room.
     */
    private fun hydrateRoomReadSource() {
        val ctx = appContext ?: return
        val p = prefs ?: return
        if (hydrationQueued) return
        hydrationQueued = true
        val genProgress = shelfProgressStore.progressGen.get()
        val genNovel = shelfProgressStore.novelShelfGen.get()
        val genComic = shelfProgressStore.comicShelfGen.get()
        roomScope.launch {
          roomMutex.withLock {
            try {
                // Read JSON inside the queued block, after earlier
                // queued saves commit: a snapshot captured before
                // queuing could roll a retry hydration back over a
                // save that persisted while this task waited.
                val dirtyShelfGenAtStart = mapOf(
                    "novel" to p.getLong(
                        "room_bookshelves_dirty_gen_novel", 0L
                    ),
                    "comic" to p.getLong(
                        "room_bookshelves_dirty_gen_comic", 0L
                    )
                )
                val jsonProgress = shelfProgressStore.loadReadingProgressJson()
                val jsonNovels = shelfProgressStore.loadShelfMap("bookshelves_json")
                val jsonComics = shelfProgressStore.loadShelfMap("comic_bookshelves_json")
                val db = LiterateDatabase.get(ctx)
                val legacy = !p.getBoolean("room_read_source_v1", false)

                val progressDao = db.readingProgressDao()
                val stampsTrusted = p.getBoolean("room_progress_stamps_v2", false)
                val roomProgress = sanitizeLegacyRoomStamps(
                    progressDao.getAll().associate {
                        it.itemId to ReadingProgress(
                            it.currentChapter, it.totalChapters, it.lastReadText,
                            updatedAtMs = it.updatedAtMs
                        )
                    },
                    stampsTrusted
                )
                val progressDirtyGen = p.getLong("room_progress_dirty_gen", 0L)
                val progressJsonWins = legacy || progressDirtyGen > 0L ||
                    p.getBoolean("room_progress_dirty", false)
                val progress = reconcileRoomState(
                    roomProgress, jsonProgress, progressJsonWins
                )
                if (progressJsonWins || progress != roomProgress || !stampsTrusted) {
                    mirrorProgressToRoom(progressDao, progress)
                }

                val shelfDao = db.bookshelfDao()
                suspend fun reconcileShelf(
                    itemType: String,
                    json: Map<String, BookshelfType>
                ): Map<String, BookshelfType> {
                    val room = shelfDao.getByType(itemType).mapNotNull { row ->
                        BookshelfType.entries.find { it.name == row.shelf }
                            ?.let { row.itemId to it }
                    }.toMap()
                    val jsonWins = legacy ||
                        p.getLong("room_bookshelves_dirty_gen_$itemType", 0L) > 0L ||
                        p.getBoolean("room_bookshelves_dirty_$itemType", false)
                    val winner = reconcileRoomState(room, json, jsonWins)
                    if (jsonWins || winner != room) {
                        mirrorBookshelvesToRoom(shelfDao, itemType, winner)
                    }
                    return winner
                }
                val novels = reconcileShelf("novel", jsonNovels)
                val comics = reconcileShelf("comic", jsonComics)

                // Clear dirty markers only for the generations this
                // hydration reconciled; a save that landed meanwhile
                // set a newer marker its own mirror must clear.
                val editor = p.edit()
                    .putBoolean("room_progress_stamps_v2", true)
                    .putBoolean("room_read_source_v1", true)
                    .putBoolean("room_progress_imported", true)
                    .putBoolean("room_bookshelves_imported", true)
                if (p.getLong("room_progress_dirty_gen", 0L) == progressDirtyGen) {
                    editor.remove("room_progress_dirty_gen")
                        .remove("room_progress_dirty")
                }
                for (type in listOf("novel", "comic")) {
                    val key = "room_bookshelves_dirty_gen_$type"
                    if (p.getLong(key, 0L) ==
                        dirtyShelfGenAtStart.getValue(type)
                    ) {
                        editor.remove(key)
                            .remove("room_bookshelves_dirty_$type")
                    }
                }
                editor.apply()

                var applied = false
                synchronized(cacheLock) {
                    if (shelfProgressStore.progressGen.get() == genProgress) {
                        shelfProgressStore.progressCache = progress; applied = true
                    }
                    if (shelfProgressStore.novelShelfGen.get() == genNovel) {
                        shelfProgressStore.novelShelfCache = novels; applied = true
                    }
                    if (shelfProgressStore.comicShelfGen.get() == genComic) {
                        shelfProgressStore.comicShelfCache = comics; applied = true
                    }
                }
                hydrated = true
                if (applied) hydrationListeners.forEach { notifyHydrationListener(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Room unreadable: JSON fallback keeps serving reads and
                // the next init retries hydration/migration.
                hydrationQueued = false
            }
          }
        }
    }

    /**
     * Full-state progress mirror: rows absent from [map] are deleted,
     * so removals and clear-all reach Room. The progress map is
     * novel-only (comic progress has its own store), so itemType is
     * always "novel" — novel ids (nf_/syo_/cm_/slugs) never carried a
     * "novel" prefix for the old heuristic to find.
     */
    internal suspend fun mirrorProgressToRoom(
        dao: com.literate.novel.data.db.ReadingProgressDao,
        map: Map<String, ReadingProgress>
    ) {
        // Preserve each item's own stamp: stamping every row with
        // now() made untouched legacy progress look freshly written,
        // which would win per-item merges against newer cloud rows.
        dao.replaceAll(map.map { (id, prog) ->
            ReadingProgressEntity(
                itemId = id,
                itemType = "novel",
                currentChapter = prog.currentChapter,
                totalChapters = prog.totalChapters,
                lastReadText = prog.lastReadText,
                updatedAtMs = prog.updatedAtMs
            )
        })
    }

    private fun mirrorProgress(map: Map<String, ReadingProgress>, gen: Int) {
        val snapshot = map.toMap()
        roomScope.launch {
            roomMutex.withLock { mirrorProgressLocked(snapshot, gen) }
        }
    }

    /** Caller holds [roomMutex] on the serial writer thread. */
    private suspend fun mirrorProgressLocked(
        snapshot: Map<String, ReadingProgress>,
        gen: Int
    ) {
        val ctx = appContext ?: return
        try {
            mirrorProgressToRoom(
                LiterateDatabase.get(ctx).readingProgressDao(), snapshot
            )
            // Clear the dirty marker only if no newer save has
            // claimed it since; that save's mirror clears its own.
            val p = prefs
            if (p != null &&
                p.getLong("room_progress_dirty_gen", 0L) == gen.toLong()
            ) {
                p.edit().remove("room_progress_dirty_gen").apply()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Dirty marker was committed before queueing; the next
            // hydration reconciles from JSON.
        }
    }

    internal suspend fun importBookshelvesToRoom(
        dao: BookshelfDao,
        novels: Map<String, BookshelfType>,
        comics: Map<String, BookshelfType>
    ) {
        val now = System.currentTimeMillis()
        dao.insertIfAbsent(
            novels.map { (id, shelf) -> BookshelfEntity(id, "novel", shelf.name, now) } +
                comics.map { (id, shelf) -> BookshelfEntity(id, "comic", shelf.name, now) }
        )
    }

    /**
     * Dual-write: the saved map is the full state for its type, so Room
     * rows for that type are replaced wholesale. That keeps removals and
     * clear-all in sync without per-item diffing.
     */
    internal suspend fun mirrorBookshelvesToRoom(
        dao: BookshelfDao,
        itemType: String,
        map: Map<String, BookshelfType>
    ) {
        val now = System.currentTimeMillis()
        dao.replaceByType(
            itemType,
            map.map { (id, shelf) -> BookshelfEntity(id, itemType, shelf.name, now) }
        )
    }

    private fun mirrorBookshelves(
        itemType: String,
        map: Map<String, BookshelfType>,
        gen: Int
    ) {
        val snapshot = map.toMap()
        roomScope.launch {
            roomMutex.withLock {
                mirrorBookshelvesLocked(itemType, snapshot, gen)
            }
        }
    }

    /** Caller holds [roomMutex] on the serial writer thread. */
    private suspend fun mirrorBookshelvesLocked(
        itemType: String,
        snapshot: Map<String, BookshelfType>,
        gen: Int
    ) {
        val ctx = appContext ?: return
        val dirtyGenKey = "room_bookshelves_dirty_gen_$itemType"
        try {
            mirrorBookshelvesToRoom(
                LiterateDatabase.get(ctx).bookshelfDao(), itemType, snapshot
            )
            val p = prefs
            if (p != null && p.getLong(dirtyGenKey, 0L) == gen.toLong()) {
                p.edit().remove(dirtyGenKey).apply()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Dirty marker was committed before queueing; the next
            // hydration reconciles this type from JSON.
        }
    }

    fun getAppFilesDir(): java.io.File? = appFilesDir

    // Profile/music/order persistence lives in
    // GuestProfileStore; delegation keeps call sites and
    // prefs keys identical.
    fun saveProfile(
        profile: UserProfile,
        isLoggedIn: Boolean,
        avatarText: String,
        avatarColor: Long
    ) = profileStore.saveProfile(profile, isLoggedIn, avatarText, avatarColor)

    fun loadProfile(): Quadruple<UserProfile, Boolean, String, Long> =
        profileStore.loadProfile()

    fun saveProfileMedia(avatarImagePath: String, bannerImagePath: String) =
        profileStore.saveProfileMedia(avatarImagePath, bannerImagePath)

    fun loadProfileMedia(): Pair<String, String> =
        profileStore.loadProfileMedia()

    fun saveProfileBannerColor(bannerColor: Long) =
        profileStore.saveProfileBannerColor(bannerColor)

    fun loadProfileBannerColor(): Long =
        profileStore.loadProfileBannerColor()

    fun saveSavedOrder(keys: List<String>) =
        profileStore.saveSavedOrder(keys)

    fun loadSavedOrder(): List<String> = profileStore.loadSavedOrder()

    fun saveCollectionOrder(keys: List<String>) =
        profileStore.saveCollectionOrder(keys)

    fun loadCollectionOrder(): List<String> =
        profileStore.loadCollectionOrder()

    fun saveProfileMusic(track: ProfileMusicTrack?) =
        profileStore.saveProfileMusic(track)

    fun loadProfileMusic(): ProfileMusicTrack? =
        profileStore.loadProfileMusic()

    fun saveSavedMusicTracks(tracks: List<ProfileMusicTrack>) =
        profileStore.saveSavedMusicTracks(tracks)

    fun loadSavedMusicTracks(): List<ProfileMusicTrack> =
        profileStore.loadSavedMusicTracks()

    // Bookshelf + reading-progress persistence, extracted to
    // GuestShelfProgressStore (plain class, not a singleton);
    // delegation keeps call sites, prefs keys, and generation
    // rules identical.
    fun saveBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) = shelfProgressStore.saveBookshelves(map, durable)

    fun loadBookshelves(): Map<String, BookshelfType> =
        shelfProgressStore.loadBookshelves()

    fun saveComicBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) = shelfProgressStore.saveComicBookshelves(map, durable)

    fun loadComicBookshelves(): Map<String, BookshelfType> =
        shelfProgressStore.loadComicBookshelves()

    // Bookmarked-meta/comic-progress/word-replacement
    // persistence lives in GuestComicLibraryStore.
    fun saveBookmarkedComicMeta(comic: ComicItem) =
        comicLibraryStore.saveBookmarkedComicMeta(comic)

    fun saveBookmarkedComicMetas(comics: List<ComicItem>) =
        comicLibraryStore.saveBookmarkedComicMetas(comics)

    fun loadBookmarkedComicMetas(): List<ComicItem> =
        comicLibraryStore.loadBookmarkedComicMetas()

    fun saveReadingProgress(
        map: Map<String, ReadingProgress>,
        durable: Boolean = false
    ) = shelfProgressStore.saveReadingProgress(map, durable)

    fun loadReadingProgress(): Map<String, ReadingProgress> =
        shelfProgressStore.loadReadingProgress()

    // Review/comment persistence lives in GuestSocialStore.
    fun saveUserReviews(list: List<SavedUserReview>) =
        socialStore.saveUserReviews(list)

    fun loadUserReviews(): List<SavedUserReview> =
        socialStore.loadUserReviews()

    fun saveNotificationSettings(s: NotificationSettings) =
        settingsStore.saveNotificationSettings(s)

    fun loadNotificationSettings(): NotificationSettings =
        settingsStore.loadNotificationSettings()

    fun savePrivacySettings(s: PrivacySettings) =
        settingsStore.savePrivacySettings(s)

    fun loadPrivacySettings(): PrivacySettings =
        settingsStore.loadPrivacySettings()

    fun saveComments(map: Map<String, List<CommentItem>>) =
        socialStore.saveComments(map)

    fun loadComments(): Map<String, MutableList<CommentItem>> =
        socialStore.loadComments()

    fun saveReaderPrefs(r: ReaderPrefs) =
        settingsStore.saveReaderPrefs(r)

    fun loadReaderPrefs(): ReaderPrefs =
        settingsStore.loadReaderPrefs()

    fun saveAppSettings(s: AppSettings) =
        settingsStore.saveAppSettings(s)

    fun loadAppSettings(): AppSettings =
        settingsStore.loadAppSettings()

    fun saveReaderScrollPosition(novelId: String, pos: ReaderScrollPosition) =
        settingsStore.saveReaderScrollPosition(novelId, pos)

    fun loadReaderScrollPosition(novelId: String): ReaderScrollPosition? =
        settingsStore.loadReaderScrollPosition(novelId)

    fun saveComicScrollPosition(comicId: String, pos: ReaderScrollPosition) =
        settingsStore.saveComicScrollPosition(comicId, pos)

    fun loadComicScrollPosition(comicId: String): ReaderScrollPosition? =
        settingsStore.loadComicScrollPosition(comicId)

    data class ComicProgressEntry(
        val comicId: String,
        val title: String,
        val coverUrl: String,
        /** Provider chapter identity, e.g. 50; 0 while [identityResolved] is false. */
        val currentChapter: Int,
        val totalChapters: Int,
        val path: String,
        val updatedAt: Long,
        /** 1-based position in the chapter list; 0 = legacy row. */
        val currentPosition: Int = 0,
        /**
         * False when only the cloud position is known and the chapter
         * list has not loaded yet: [currentChapter] must not be read
         * as an identity (position 3 of [3, 7, 9] is chapter 9).
         */
        val identityResolved: Boolean = true,
        /**
         * Path of the chapter read, "" on legacy/cloud rows.
         * Resume resolves by path first: a provider adding a
         * decimal/duplicate chapter can renumber identities,
         * but the path still names the same chapter.
         */
        val chapterPath: String = ""
    ) {
        /** Position for percent/completion; legacy rows were positional. */
        val effectivePosition: Int
            get() = currentPosition.takeIf { it > 0 }
                ?: currentChapter.coerceIn(1, totalChapters.coerceAtLeast(1))

        /** Legacy rows stored the position in [currentChapter] too. */
        val resumeIsPosition: Boolean
            get() = !identityResolved || currentPosition <= 0

        /** Resume target: identity when resolved, else the position. */
        val resumeChapterOrPosition: Int
            get() = if (resumeIsPosition) effectivePosition else currentChapter

        val displayChapter: Int
            get() = if (
                !resumeIsPosition &&
                currentChapter >= DoujinDesuApi.SYNTHETIC_IDENTITY_BASE
            ) {
                // Synthetic decimal/duplicate identity is not a
                // chapter label; show the position instead.
                effectivePosition
            } else {
                resumeChapterOrPosition
            }
    }

    fun saveComicProgressEntry(entry: ComicProgressEntry) =
        comicLibraryStore.saveComicProgressEntry(entry)

    fun replaceAllComicProgress(entries: List<ComicProgressEntry>) =
        comicLibraryStore.replaceAllComicProgress(entries)

    fun removeComicProgressEntry(comicId: String) =
        comicLibraryStore.removeComicProgressEntry(comicId)

    fun loadAllComicProgress(): List<ComicProgressEntry> =
        comicLibraryStore.loadAllComicProgress()

    fun saveWordReplacements(novelId: String, rules: List<WordReplaceRule>) =
        comicLibraryStore.saveWordReplacements(novelId, rules)

    fun loadWordReplacements(novelId: String): List<WordReplaceRule> =
        comicLibraryStore.loadWordReplacements(novelId)

    /**
     * Persists the Supabase session. Returns false when the session could not
     * be stored (e.g. local encryption failed): callers must treat that as a
     * failed login, not a success — otherwise the app would report a login
     * that is gone after restart (ghost session). Nothing is written when any
     * non-blank value fails to encrypt, so a partial session is never left
     * behind. Blank inputs encrypt to "" by design and are not failures.
     */
    // Session/account persistence lives in GuestSessionStore
    // (extracted from this god object); delegation keeps every
    // existing call site and prefs key identical.
    fun saveSupabaseSession(accessToken: String, refreshToken: String, userId: String): Boolean =
        sessionStore.saveSupabaseSession(accessToken, refreshToken, userId)

    fun loadSupabaseAccessToken(): String = sessionStore.loadSupabaseAccessToken()

    fun loadSupabaseRefreshToken(): String = sessionStore.loadSupabaseRefreshToken()

    fun loadSupabaseUserId(): String = sessionStore.loadSupabaseUserId()

    fun saveActiveDeviceSessionId(sessionId: String) =
        sessionStore.saveActiveDeviceSessionId(sessionId)

    fun loadActiveDeviceSessionId(): String = sessionStore.loadActiveDeviceSessionId()

    fun savePendingPkceVerifier(verifier: String) =
        sessionStore.savePendingPkceVerifier(verifier)

    fun loadPendingPkceVerifier(): String = sessionStore.loadPendingPkceVerifier()

    fun clearPendingPkceVerifier() = sessionStore.clearPendingPkceVerifier()

    fun savePendingOAuthState(state: String) = sessionStore.savePendingOAuthState(state)

    fun loadPendingOAuthState(): String = sessionStore.loadPendingOAuthState()

    fun loadPendingOAuthStateTimestamp(): Long =
        sessionStore.loadPendingOAuthStateTimestamp()

    fun clearPendingOAuthState() = sessionStore.clearPendingOAuthState()

    fun getEmailCooldownRemainingMs(purpose: String, email: String): Long =
        sessionStore.getEmailCooldownRemainingMs(purpose, email)

    fun recordEmailSentTimestamp(purpose: String, email: String) =
        sessionStore.recordEmailSentTimestamp(purpose, email)

    fun saveCloudKey(keyBytes: ByteArray) = sessionStore.saveCloudKey(keyBytes)

    fun saveCloudKeySalt(salt: ByteArray) = sessionStore.saveCloudKeySalt(salt)

    fun loadCloudKeySalt(): ByteArray? = sessionStore.loadCloudKeySalt()

    fun loadCloudKey(): ByteArray? = sessionStore.loadCloudKey()

    fun clearSupabaseSession() = sessionStore.clearSupabaseSession()

    fun clearAccountLocalData() {
        capDropNotice = null
        val p = prefs ?: return
        val editor = p.edit()
            .remove("bookshelves_json")
            .remove("reading_progress_json")
            .remove("comic_bookshelves_json")
            .remove("comic_bookmarked_meta_json")
            .remove("comic_library_progress_json")
            .remove("profile_avatar_image_path")
            .remove("profile_banner_image_path")
            .remove("profile_banner_color")
            .remove("profile_music_json")
            .remove("saved_music_tracks_json")
            .remove("user_reviews_json")
            // The cap-drop warning belongs to the account whose
            // library hit the cap, not the next one.
            .remove("cap_drop_notice")
            .remove("cap_dropped_progress")
            .remove("cap_dropped_meta")
        // Only per-account reading positions are swept here. App settings
        // (app_*, notif_*, priv_*) are NOT account data and must survive a
        // logout — the old loop reset theme, font and notification settings.
        for (key in p.all.keys) {
            if (key.startsWith("reader_scroll_") ||
                key.startsWith("comic_scroll_")
            ) {
                editor.remove(key)
            }
        }
        // Room is the read source: clear its rows and the read caches,
        // progress included, or the next hydration resurrects the
        // previous account. Queued on the serial writer after any
        // pending hydration/mirror, so neither can repopulate rows
        // after logout. Dirty markers commit with the JSON removals:
        // death before the queued Room clears still leaves JSON (now
        // empty) trusted over the previous account's rows.
        // Generation bump + removal commit hold commitLock so a
        // writer save admitted before the bump commits first and
        // is then removed, and one admitted after is superseded.
        val gens = synchronized(commitLock) {
            val bumped = synchronized(cacheLock) {
                shelfProgressStore.progressCache = emptyMap()
                shelfProgressStore.novelShelfCache = emptyMap()
                shelfProgressStore.comicShelfCache = emptyMap()
                Triple(
                    shelfProgressStore.progressGen.incrementAndGet(),
                    shelfProgressStore.novelShelfGen.incrementAndGet(),
                    shelfProgressStore.comicShelfGen.incrementAndGet()
                )
            }
            editor
                .putLong("room_progress_dirty_gen", bumped.first.toLong())
                .putLong(
                    "room_bookshelves_dirty_gen_novel",
                    bumped.second.toLong()
                )
                .putLong(
                    "room_bookshelves_dirty_gen_comic",
                    bumped.third.toLong()
                )
                .commit()
            bumped
        }
        mirrorProgress(emptyMap(), gens.first)
        mirrorBookshelves("novel", emptyMap(), gens.second)
        mirrorBookshelves("comic", emptyMap(), gens.third)
    }

    fun allocateNextLocalUid(): Long = sessionStore.allocateNextLocalUid()

    fun registerLocalAccount(username: String, email: String) =
        sessionStore.registerLocalAccount(username, email)

    fun replaceLocalUsername(oldUsername: String, newUsername: String, email: String) =
        sessionStore.replaceLocalUsername(oldUsername, newUsername, email)

    fun isLocalUsernameTaken(username: String, currentUsername: String): Boolean =
        sessionStore.isLocalUsernameTaken(username, currentUsername)

}

data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
