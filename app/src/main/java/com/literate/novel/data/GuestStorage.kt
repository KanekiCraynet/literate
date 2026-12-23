package com.literate.novel.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import com.literate.novel.data.db.LiterateDatabase
import com.literate.novel.data.db.BookshelfDao
import com.literate.novel.data.db.BookshelfEntity
import com.literate.novel.data.db.ReadingProgressEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    val useSerifFont: Boolean = false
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
            progressGen.set(
                maxOf(progressGen.get(), p.getLong("room_progress_dirty_gen", 0L).toInt())
            )
            novelShelfGen.set(
                maxOf(novelShelfGen.get(), p.getLong("room_bookshelves_dirty_gen_novel", 0L).toInt())
            )
            comicShelfGen.set(
                maxOf(comicShelfGen.get(), p.getLong("room_bookshelves_dirty_gen_comic", 0L).toInt())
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

    // Room is the read source for progress/bookshelves; these caches
    // hold the hydrated Room state for the synchronous load APIs.
    // Null until hydration lands, when loads fall back to the legacy
    // JSON blob. Every save updates its cache synchronously, writes
    // JSON as fallback, and mirrors the full state to Room.
    @Volatile private var progressCache: Map<String, ReadingProgress>? = null
    @Volatile private var novelShelfCache: Map<String, BookshelfType>? = null
    @Volatile private var comicShelfCache: Map<String, BookshelfType>? = null
    private val progressGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val novelShelfGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val comicShelfGen = java.util.concurrent.atomic.AtomicInteger(0)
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
        val genProgress = progressGen.get()
        val genNovel = novelShelfGen.get()
        val genComic = comicShelfGen.get()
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
                val jsonProgress = loadReadingProgressJson()
                val jsonNovels = loadShelfMap("bookshelves_json")
                val jsonComics = loadShelfMap("comic_bookshelves_json")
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
                    if (progressGen.get() == genProgress) {
                        progressCache = progress; applied = true
                    }
                    if (novelShelfGen.get() == genNovel) {
                        novelShelfCache = novels; applied = true
                    }
                    if (comicShelfGen.get() == genComic) {
                        comicShelfCache = comics; applied = true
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

    fun saveProfile(
        profile: UserProfile,
        isLoggedIn: Boolean,
        avatarText: String,
        avatarColor: Long
    ) {
        val p = prefs ?: return
        p.edit()
            .putString("profile_name", CryptoVault.encryptLocal(profile.name))
            .putString("profile_username", profile.username)
            .putString("profile_email", CryptoVault.encryptLocal(profile.email))
            .putString("profile_bio", CryptoVault.encryptLocal(profile.bio))
            .putLong("profile_uid", profile.uid)
            .putLong("profile_username_updated_at", profile.usernameUpdatedAtMs)
            .putString("profile_genres", JSONArray(profile.favoriteGenres).toString())
            .putBoolean("is_logged_in", isLoggedIn)
            .putString("avatar_text", avatarText)
            .putLong("avatar_color", avatarColor)
            .apply()
    }

    fun loadProfile(): Quadruple<UserProfile, Boolean, String, Long> {
        val p = prefs
        val defaultProfile = UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "No bio yet",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList()
        )
        if (p == null || !p.contains("profile_name")) {
            return Quadruple(defaultProfile, false, "G", 0xFF1F1E2E)
        }
        val genres = mutableListOf<String>()
        try {
            val arr = JSONArray(p.getString("profile_genres", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val g = arr.optString(i)
                if (g.isNotBlank()) genres.add(g)
            }
        } catch (_: Exception) {
        }
        val rawName = p.getString("profile_name", defaultProfile.name) ?: defaultProfile.name
        val rawEmail = p.getString("profile_email", "") ?: ""
        val rawBio = p.getString("profile_bio", defaultProfile.bio) ?: defaultProfile.bio
        val profile = UserProfile(
            name = CryptoVault.decryptLocal(rawName).ifBlank { defaultProfile.name },
            username = p.getString("profile_username", defaultProfile.username) ?: defaultProfile.username,
            email = CryptoVault.decryptLocal(rawEmail),
            bio = CryptoVault.decryptLocal(rawBio).ifBlank { defaultProfile.bio },
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = genres,
            uid = p.getLong("profile_uid", 80000001L),
            usernameUpdatedAtMs = p.getLong("profile_username_updated_at", 0L)
        )
        return Quadruple(
            profile,
            p.getBoolean("is_logged_in", false),
            p.getString("avatar_text", "G") ?: "G",
            p.getLong("avatar_color", 0xFF1F1E2E)
        )
    }

    fun saveProfileMedia(avatarImagePath: String, bannerImagePath: String) {
        val p = prefs ?: return
        p.edit()
            .putString("profile_avatar_image_path", avatarImagePath)
            .putString("profile_banner_image_path", bannerImagePath)
            .apply()
    }

    fun loadProfileMedia(): Pair<String, String> {
        val p = prefs ?: return "" to ""
        val avatar = p.getString("profile_avatar_image_path", "") ?: ""
        val banner = p.getString("profile_banner_image_path", "") ?: ""
        return avatar to banner
    }

    fun saveProfileBannerColor(bannerColor: Long) {
        val p = prefs ?: return
        p.edit().putLong("profile_banner_color", bannerColor).apply()
    }

    fun loadProfileBannerColor(): Long {
        val p = prefs ?: return 0xFF2B2D31L
        return p.getLong("profile_banner_color", 0xFF2B2D31L)
    }

    fun saveSavedOrder(keys: List<String>) {
        val p = prefs ?: return
        p.edit().putString("saved_collection_order", keys.joinToString("|")).apply()
    }

    fun loadSavedOrder(): List<String> {
        val p = prefs ?: return emptyList()
        val raw = p.getString("saved_collection_order", "") ?: ""
        return if (raw.isBlank()) emptyList() else raw.split("|").filter { it.isNotBlank() }
    }

    fun saveCollectionOrder(keys: List<String>) {
        val p = prefs ?: return
        p.edit().putString("profile_collection_order", keys.joinToString("|")).apply()
    }

    fun loadCollectionOrder(): List<String> {
        val p = prefs ?: return emptyList()
        val raw = p.getString("profile_collection_order", "") ?: ""
        return if (raw.isBlank()) emptyList() else raw.split("|").filter { it.isNotBlank() }
    }

    fun saveProfileMusic(track: ProfileMusicTrack?) {
        val p = prefs ?: return
        if (track == null) {
            p.edit().remove("profile_music_json").apply()
            return
        }
        val obj = JSONObject().apply {
            put("videoId", track.videoId)
            put("title", track.title)
            put("artist", track.artist)
            put("thumbnailUrl", track.thumbnailUrl)
            put("durationText", track.durationText)
            put("durationSeconds", track.durationSeconds)
            put("startSeconds", track.startSeconds)
            put("provider", track.provider)
            put("trackId", track.trackId)
            put("previewUrl", track.previewUrl)
            put("lyricOffsetMs", track.lyricOffsetMs)
        }
        p.edit().putString("profile_music_json", obj.toString()).apply()
    }

    fun loadProfileMusic(): ProfileMusicTrack? {
        val p = prefs ?: return null
        val raw = p.getString("profile_music_json", null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val vid = obj.optString("videoId")
            if (vid.isBlank()) return null
            val startSec = obj.optInt("startSeconds", 0)
            ProfileMusicTrack(
                videoId = vid,
                title = obj.optString("title"),
                artist = obj.optString("artist"),
                thumbnailUrl = obj.optString("thumbnailUrl"),
                durationText = obj.optString("durationText", "3:00"),
                durationSeconds = obj.optInt("durationSeconds", 180),
                startSeconds = startSec,
                provider = obj.optString("provider", ""),
                trackId = obj.optString("trackId", ""),
                previewUrl = obj.optString("previewUrl", ""),
                lyricOffsetMs = obj.optLong("lyricOffsetMs", startSec * 1000L)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveSavedMusicTracks(tracks: List<ProfileMusicTrack>) {
        val p = prefs ?: return
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(JSONObject().apply {
                put("videoId", t.videoId)
                put("title", t.title)
                put("artist", t.artist)
                put("thumbnailUrl", t.thumbnailUrl)
                put("durationText", t.durationText)
                put("durationSeconds", t.durationSeconds)
                put("startSeconds", t.startSeconds)
                put("provider", t.provider)
                put("trackId", t.trackId)
                put("previewUrl", t.previewUrl)
                put("lyricOffsetMs", t.lyricOffsetMs)
            })
        }
        p.edit().putString("saved_music_tracks_json", arr.toString()).apply()
    }

    fun loadSavedMusicTracks(): List<ProfileMusicTrack> {
        val p = prefs ?: return emptyList()
        val raw = p.getString("saved_music_tracks_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ProfileMusicTrack>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val vid = obj.optString("videoId")
                if (vid.isBlank()) continue
                val startSec = obj.optInt("startSeconds", 0)
                list.add(
                    ProfileMusicTrack(
                        videoId = vid,
                        title = obj.optString("title"),
                        artist = obj.optString("artist"),
                        thumbnailUrl = obj.optString("thumbnailUrl"),
                        durationText = obj.optString("durationText", "3:00"),
                        durationSeconds = obj.optInt("durationSeconds", 180),
                        startSeconds = startSec,
                        provider = obj.optString("provider", ""),
                        trackId = obj.optString("trackId", ""),
                        previewUrl = obj.optString("previewUrl", ""),
                        lyricOffsetMs = obj.optLong("lyricOffsetMs", startSec * 1000L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    // JSON fallback and its dirty marker commit together, before the
    // Room mirror is queued: if the process dies in between, the next
    // hydration sees the marker and trusts JSON instead of stale Room
    // rows (which would resurrect cleared shelves).
    private fun serializeShelfMap(
        map: Map<String, BookshelfType>
    ): String {
        val obj = JSONObject()
        for ((id, shelf) in map) {
            obj.put(id, shelf.name)
        }
        return obj.toString()
    }

    /** Caller holds [commitLock] and has validated [gen]. */
    private fun commitShelfMap(
        key: String,
        json: String,
        dirtyGenKey: String,
        gen: Int
    ) {
        prefs?.edit()
            ?.putString(key, json)
            ?.putLong(dirtyGenKey, gen.toLong())
            ?.commit()
    }

    private fun loadShelfMap(key: String): Map<String, BookshelfType> {
        val raw = prefs?.getString(key, null) ?: return emptyMap()
        val result = mutableMapOf<String, BookshelfType>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val shelfName = obj.optString(id, "")
                val shelf = BookshelfType.entries.find { it.name == shelfName }
                if (shelf != null) result[id] = shelf
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun saveBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            novelShelfCache = snapshot
            novelShelfGen.incrementAndGet()
        }
        // JSON serialize + commit + Room mirror run on the serial
        // writer, never the caller's (main) thread: a synchronous
        // commit on every progress update froze the reader (ANR,
        // 22 Dec 2026). Order is preserved: dirty marker commits
        // with the JSON before the mirror, inside the same queued
        // job, so process death mid-queue leaves the previous
        // consistent JSON+Room pair instead of stale Room trusted.
        // Durable saves (library removal) commit synchronously
        // before returning, as before the ANR change, so a removal
        // the UI already showed cannot resurrect after process
        // death; only their Room mirror stays queued.
        if (durable) {
            val json = serializeShelfMap(snapshot)
            synchronized(commitLock) {
                if (novelShelfGen.get() == gen) {
                    commitShelfMap(
                        "bookshelves_json", json,
                        "room_bookshelves_dirty_gen_novel", gen
                    )
                }
            }
            mirrorBookshelves("novel", snapshot, gen)
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                val json = serializeShelfMap(snapshot)
                // Superseded (newer save or logout clear) while
                // queued: writing now would resurrect stale data
                // over the clear's synchronous JSON removal. The
                // check and commit hold commitLock so logout
                // cannot slip its removal between them.
                val admitted = synchronized(commitLock) {
                    if (novelShelfGen.get() != gen) {
                        false
                    } else {
                        commitShelfMap(
                            "bookshelves_json", json,
                            "room_bookshelves_dirty_gen_novel", gen
                        )
                        true
                    }
                }
                if (admitted) {
                    mirrorBookshelvesLocked("novel", snapshot, gen)
                }
            }
        }
    }

    /** Room-hydrated state once available; legacy JSON before that. */
    fun loadBookshelves(): Map<String, BookshelfType> {
        return novelShelfCache ?: loadShelfMap("bookshelves_json")
    }

    fun saveComicBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            comicShelfCache = snapshot
            comicShelfGen.incrementAndGet()
        }
        if (durable) {
            val json = serializeShelfMap(snapshot)
            synchronized(commitLock) {
                if (comicShelfGen.get() == gen) {
                    commitShelfMap(
                        "comic_bookshelves_json", json,
                        "room_bookshelves_dirty_gen_comic", gen
                    )
                }
            }
            mirrorBookshelves("comic", snapshot, gen)
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                val json = serializeShelfMap(snapshot)
                val admitted = synchronized(commitLock) {
                    if (comicShelfGen.get() != gen) {
                        false
                    } else {
                        commitShelfMap(
                            "comic_bookshelves_json", json,
                            "room_bookshelves_dirty_gen_comic", gen
                        )
                        true
                    }
                }
                if (admitted) {
                    mirrorBookshelvesLocked("comic", snapshot, gen)
                }
            }
        }
    }

    fun loadComicBookshelves(): Map<String, BookshelfType> {
        return comicShelfCache ?: loadShelfMap("comic_bookshelves_json")
    }

    fun saveBookmarkedComicMeta(comic: ComicItem) =
        saveBookmarkedComicMetas(listOf(comic))

    /**
     * Bulk meta save for cloud imports: one read/rebuild/write
     * for the whole batch instead of one per comic on the main
     * thread. Incoming order is newest-first and wins dedupe;
     * existing metas not in the batch keep their order after it.
     */
    fun saveBookmarkedComicMetas(comics: List<ComicItem>) {
        if (comics.isEmpty()) return
        val p = prefs ?: return
        val incomingIds = comics.map { it.id }.toSet()
        val existing = loadBookmarkedComicMetas()
            .filter { it.id !in incomingIds }
        val updated = cappedBookmarkedMetas(comics + existing)
        recordCapDrop(
            "meta",
            (comics + existing).distinctBy { it.id }.size - updated.size
        )
        val arr = JSONArray()
        for (c in updated) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("title", c.title)
                    put("type", c.type.name)
                    put("path", c.path)
                    put("coverUrl", c.coverUrl)
                    put("status", c.status)
                    put("estimatedChapters", c.chapters.size.coerceAtLeast(c.estimatedChapters))
                }
            )
        }
        p.edit().putString("comic_bookmarked_meta_json", arr.toString()).apply()
    }

    fun loadBookmarkedComicMetas(): List<ComicItem> {
        val raw = prefs?.getString("comic_bookmarked_meta_json", null) ?: return emptyList()
        val list = ArrayList<ComicItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val title = obj.optString("title", "")
                if (id.isBlank() || title.isBlank()) continue
                val type = ComicType.entries.find { it.name == obj.optString("type", "") } ?: ComicType.MANGA
                list.add(
                    ComicItem(
                        id = id,
                        title = title,
                        type = type,
                        path = obj.optString("path", ""),
                        coverUrl = obj.optString("coverUrl", ""),
                        status = obj.optString("status", "Ongoing"),
                        genres = listOf(type.label),
                        estimatedChapters = obj.optInt("estimatedChapters", 0)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveReadingProgress(
        map: Map<String, ReadingProgress>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            progressCache = snapshot
            progressGen.incrementAndGet()
        }
        // Serialize + commit + mirror on the serial writer, never
        // the caller's (main) thread (ANR, 22 Dec 2026). The dirty
        // marker still commits with the JSON before the mirror,
        // inside the same queued job, so process death mid-queue
        // leaves the previous consistent JSON+Room pair trusted
        // instead of stale Room; only the newest progress update
        // can be lost, like apply(). Durable saves (library
        // removal) commit synchronously before returning instead.
        fun serialize(): String {
            val obj = JSONObject()
            for ((id, prog) in snapshot) {
                obj.put(
                    id,
                    JSONObject().apply {
                        put("currentChapter", prog.currentChapter)
                        put("totalChapters", prog.totalChapters)
                        put("lastReadText", prog.lastReadText)
                        put("updatedAtMs", prog.updatedAtMs)
                    }
                )
            }
            return obj.toString()
        }
        // Generation check + commit under commitLock, serialized
        // against the logout clear: an admitted save either
        // commits before the clear's removal or is superseded.
        fun commitIfCurrent(json: String): Boolean =
            synchronized(commitLock) {
                if (progressGen.get() != gen) {
                    false
                } else {
                    prefs?.edit()
                        ?.putString("reading_progress_json", json)
                        ?.putLong("room_progress_dirty_gen", gen.toLong())
                        ?.commit()
                    true
                }
            }
        if (durable) {
            if (commitIfCurrent(serialize())) {
                mirrorProgress(snapshot, gen)
            }
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                if (commitIfCurrent(serialize())) {
                    mirrorProgressLocked(snapshot, gen)
                }
            }
        }
    }

    /** Room-hydrated state once available; legacy JSON before that. */
    fun loadReadingProgress(): Map<String, ReadingProgress> =
        progressCache ?: loadReadingProgressJson()

    private fun loadReadingProgressJson(): Map<String, ReadingProgress> {
        val raw = prefs?.getString("reading_progress_json", null) ?: return emptyMap()
        val result = mutableMapOf<String, ReadingProgress>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = obj.optJSONObject(id) ?: continue
                result[id] = ReadingProgress(
                    currentChapter = item.optInt("currentChapter", 1),
                    totalChapters = item.optInt("totalChapters", 1),
                    lastReadText = item.optString("lastReadText", "Terakhir dibaca"),
                    updatedAtMs = item.optLong("updatedAtMs", 0L)
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun saveUserReviews(list: List<SavedUserReview>) {
        val p = prefs ?: return
        val arr = JSONArray()
        for (entry in list) {
            arr.put(
                JSONObject().apply {
                    put("novelId", entry.novelId)
                    put("novelTitle", entry.novelTitle)
                    put("id", entry.review.id)
                    put("userName", entry.review.userName)
                    put("avatarColor", entry.review.avatarColor)
                    put("stars", entry.review.stars.toDouble())
                    put("content", entry.review.content)
                    put("isSpoiler", entry.review.isSpoiler)
                    put("progressTag", entry.review.progressTag ?: "")
                    put("helpfulCount", entry.review.helpfulCount)
                }
            )
        }
        p.edit().putString("user_reviews_json", arr.toString()).apply()
    }

    fun loadUserReviews(): List<SavedUserReview> {
        val raw = prefs?.getString("user_reviews_json", null) ?: return emptyList()
        val result = mutableListOf<SavedUserReview>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val novelId = obj.optString("novelId", "")
                val novelTitle = obj.optString("novelTitle", "")
                if (novelId.isBlank()) continue
                val tag = obj.optString("progressTag", "").ifBlank { null }
                result.add(
                    SavedUserReview(
                        novelId = novelId,
                        novelTitle = novelTitle,
                        review = ReviewItem(
                            id = obj.optString("id", "rev_$i"),
                            userName = obj.optString("userName", "Tamu (Guest)"),
                            avatarColor = obj.optLong("avatarColor", 0xFF6366F1),
                            stars = obj.optDouble("stars", 5.0).toFloat(),
                            content = obj.optString("content", ""),
                            isSpoiler = obj.optBoolean("isSpoiler", false),
                            progressTag = tag,
                            helpfulCount = obj.optInt("helpfulCount", 0)
                        )
                    )
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun saveNotificationSettings(s: NotificationSettings) {
        val p = prefs ?: return
        p.edit()
            .putBoolean("notif_app", s.appNotification)
            .putBoolean("notif_email", s.emailNotification)
            .putBoolean("notif_ch", s.newChapter)
            .putBoolean("notif_reply", s.reviewReply)
            .putBoolean("notif_rec", s.novelRecommendation)
            .putBoolean("notif_rem", s.readingReminder)
            .putBoolean("notif_update", s.appUpdate)
            .putBoolean("notif_quiet", s.quietTimeEnabled)
            .putString("notif_quiet_range", s.quietTimeRange)
            .apply()
    }

    fun loadNotificationSettings(): NotificationSettings {
        val p = prefs ?: return NotificationSettings()
        if (!p.contains("notif_app")) return NotificationSettings()
        return NotificationSettings(
            appNotification = p.getBoolean("notif_app", true),
            emailNotification = p.getBoolean("notif_email", false),
            newChapter = p.getBoolean("notif_ch", true),
            reviewReply = p.getBoolean("notif_reply", true),
            novelRecommendation = p.getBoolean("notif_rec", false),
            readingReminder = p.getBoolean("notif_rem", true),
            appUpdate = p.getBoolean("notif_update", true),
            quietTimeEnabled = p.getBoolean("notif_quiet", true),
            quietTimeRange = p.getString("notif_quiet_range", "22.00 – 07.00") ?: "22.00 – 07.00"
        )
    }

    fun savePrivacySettings(s: PrivacySettings) {
        val p = prefs ?: return
        p.edit()
            .putString("priv_vis", s.profileVisibility)
            .putBoolean("priv_lib", s.showLibrary)
            .putBoolean("priv_prog", s.showReadingProgress)
            .putBoolean("priv_rev", s.showRatingAndReview)
            .apply()
    }

    fun loadPrivacySettings(): PrivacySettings {
        val p = prefs ?: return PrivacySettings()
        if (!p.contains("priv_vis")) return PrivacySettings()
        return PrivacySettings(
            profileVisibility = p.getString("priv_vis", "Publik") ?: "Publik",
            showLibrary = p.getBoolean("priv_lib", false),
            showReadingProgress = p.getBoolean("priv_prog", false),
            showRatingAndReview = p.getBoolean("priv_rev", true)
        )
    }

    fun saveComments(map: Map<String, List<CommentItem>>) {
        val p = prefs ?: return
        val root = JSONObject()
        for ((novelId, list) in map) {
            val arr = JSONArray()
            for (c in list) {
                arr.put(
                    JSONObject().apply {
                        put("id", c.id)
                        put("userName", c.userName)
                        put("avatarColor", c.avatarColor)
                        put("content", c.content)
                        put("timestampText", c.timestampText)
                    }
                )
            }
            root.put(novelId, arr)
        }
        p.edit().putString("novel_comments_json", root.toString()).apply()
    }

    fun loadComments(): Map<String, MutableList<CommentItem>> {
        val raw = prefs?.getString("novel_comments_json", null) ?: return emptyMap()
        val result = mutableMapOf<String, MutableList<CommentItem>>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val novelId = keys.next()
                val arr = root.optJSONArray(novelId) ?: continue
                val list = mutableListOf<CommentItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    list.add(
                        CommentItem(
                            id = obj.optString("id", "c_$i"),
                            userName = obj.optString("userName", "Tamu (Guest)"),
                            avatarColor = obj.optLong("avatarColor", 0xFF1F1E2E),
                            content = obj.optString("content", ""),
                            timestampText = obj.optString("timestampText", "Baru saja")
                        )
                    )
                }
                if (list.isNotEmpty()) result[novelId] = list
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun saveReaderPrefs(r: ReaderPrefs) {
        val p = prefs ?: return
        p.edit()
            .putString("reader_theme", r.themeName)
            .putInt("reader_font_size", r.fontSizeSp)
            .putFloat("reader_line_height", r.lineHeightMultiplier)
            .putBoolean("reader_serif", r.useSerifFont)
            .apply()
    }

    fun loadReaderPrefs(): ReaderPrefs {
        val p = prefs ?: return ReaderPrefs()
        return ReaderPrefs(
            themeName = p.getString("reader_theme", "DARK") ?: "DARK",
            fontSizeSp = p.getInt("reader_font_size", 16),
            lineHeightMultiplier = p.getFloat("reader_line_height", 1.7f),
            useSerifFont = p.getBoolean("reader_serif", false)
        )
    }

    fun saveAppSettings(s: AppSettings) {
        val p = prefs ?: return
        p.edit()
            .putString("app_theme", s.appTheme)
            .putString("app_custom_font_name", s.customFontName)
            .putString("app_custom_font_path", s.customFontPath)
            .putString("app_reader_font_style", s.readerFontStyle)
            .putBoolean("app_auto_next_ch", s.autoNextChapterScroll)
            .putBoolean("app_fullscreen_reader", s.fullscreenReader)
            .putBoolean("app_keep_screen_on", s.keepScreenOn)
            .putBoolean("app_auto_translate_id", s.autoTranslateId)
            .putBoolean("app_auto_preload_next", s.autoPreloadNext)
            .apply()
    }

    fun loadAppSettings(): AppSettings {
        val p = prefs ?: return AppSettings()
        return AppSettings(
            appTheme = p.getString("app_theme", "AMOLED") ?: "AMOLED",
            customFontName = p.getString("app_custom_font_name", "") ?: "",
            customFontPath = p.getString("app_custom_font_path", "") ?: "",
            readerFontStyle = p.getString("app_reader_font_style", "SANS") ?: "SANS",
            autoNextChapterScroll = p.getBoolean("app_auto_next_ch", true),
            fullscreenReader = p.getBoolean("app_fullscreen_reader", true),
            keepScreenOn = p.getBoolean("app_keep_screen_on", true),
            autoTranslateId = p.getBoolean("app_auto_translate_id", true),
            autoPreloadNext = p.getBoolean("app_auto_preload_next", true)
        )
    }

    fun saveReaderScrollPosition(novelId: String, pos: ReaderScrollPosition) {
        val p = prefs ?: return
        val obj = JSONObject().apply {
            put("chapterNumber", pos.chapterNumber)
            put("itemIndex", pos.itemIndex)
            put("scrollOffset", pos.scrollOffset)
        }
        p.edit().putString("reader_scroll_$novelId", obj.toString()).apply()
    }

    fun loadReaderScrollPosition(novelId: String): ReaderScrollPosition? {
        val raw = prefs?.getString("reader_scroll_$novelId", null) ?: return null
        return try {
            val obj = JSONObject(raw)
            ReaderScrollPosition(
                chapterNumber = obj.optInt("chapterNumber", 1),
                itemIndex = obj.optInt("itemIndex", 0),
                scrollOffset = obj.optInt("scrollOffset", 0)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveComicScrollPosition(comicId: String, pos: ReaderScrollPosition) {
        val p = prefs ?: return
        val obj = JSONObject().apply {
            put("chapterNumber", pos.chapterNumber)
            put("itemIndex", pos.itemIndex)
            put("scrollOffset", pos.scrollOffset)
        }
        p.edit().putString("comic_scroll_$comicId", obj.toString()).apply()
    }

    fun loadComicScrollPosition(comicId: String): ReaderScrollPosition? {
        val raw = prefs?.getString("comic_scroll_$comicId", null) ?: return null
        return try {
            val obj = JSONObject(raw)
            ReaderScrollPosition(
                chapterNumber = obj.optInt("chapterNumber", 1),
                itemIndex = obj.optInt("itemIndex", 0),
                scrollOffset = obj.optInt("scrollOffset", 0)
            )
        } catch (_: Exception) {
            null
        }
    }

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
        val identityResolved: Boolean = true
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
            get() = resumeChapterOrPosition
    }

    fun saveComicProgressEntry(entry: ComicProgressEntry) {
        val p = prefs ?: return
        val existing = loadAllComicProgress().filter { it.comicId != entry.comicId }
        val updated = cappedComicProgress(listOf(entry) + existing)
        recordCapDrop(
            "progress",
            existing.size + 1 - updated.size
        )
        val arr = JSONArray()
        for (e in updated) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun replaceAllComicProgress(entries: List<ComicProgressEntry>) {
        val p = prefs ?: return
        val capped = cappedComicProgress(entries)
        recordCapDrop(
            "progress",
            entries.distinctBy { it.comicId }.size - capped.size
        )
        val arr = JSONArray()
        for (e in capped) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun removeComicProgressEntry(comicId: String) {
        val p = prefs ?: return
        val remaining = loadAllComicProgress().filter { it.comicId != comicId }
        val arr = JSONArray()
        for (e in remaining) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun loadAllComicProgress(): List<ComicProgressEntry> {
        val raw = prefs?.getString("comic_library_progress_json", null) ?: return emptyList()
        val list = ArrayList<ComicProgressEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("comicId", "")
                val title = obj.optString("title", "")
                if (id.isBlank() || title.isBlank()) continue
                list.add(
                    ComicProgressEntry(
                        comicId = id,
                        title = title,
                        coverUrl = obj.optString("coverUrl", ""),
                        currentChapter = obj.optInt("currentChapter", 1),
                        currentPosition = obj.optInt("currentPosition", 0),
                        // Rows written before the flag existed stored
                        // the cloud position as currentChapter when
                        // both match; positional resume is correct
                        // for those and for sequential numbering.
                        identityResolved = if (obj.has("identityResolved")) {
                            obj.optBoolean("identityResolved", true)
                        } else {
                            !(obj.optInt("currentPosition", 0) > 0 &&
                                obj.optInt("currentChapter", 1) ==
                                obj.optInt("currentPosition", 0))
                        },
                        totalChapters = obj.optInt("totalChapters", 1).coerceAtLeast(1),
                        path = obj.optString("path", ""),
                        updatedAt = obj.optLong("updatedAt", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun saveWordReplacements(novelId: String, rules: List<WordReplaceRule>) {
        val p = prefs ?: return
        val arr = JSONArray()
        for (rule in rules) {
            arr.put(
                JSONObject().apply {
                    put("from", rule.from)
                    put("to", rule.to)
                    put("wholeWord", rule.wholeWord)
                }
            )
        }
        p.edit().putString("word_replace_$novelId", arr.toString()).apply()
    }

    fun loadWordReplacements(novelId: String): List<WordReplaceRule> {
        val raw = prefs?.getString("word_replace_$novelId", null) ?: return emptyList()
        val result = mutableListOf<WordReplaceRule>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val from = obj.optString("from", "")
                val to = obj.optString("to", "")
                if (from.isNotEmpty()) {
                    result.add(
                        WordReplaceRule(
                            from = from,
                            to = to,
                            wholeWord = obj.optBoolean("wholeWord", true)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    /**
     * Persists the Supabase session. Returns false when the session could not
     * be stored (e.g. local encryption failed): callers must treat that as a
     * failed login, not a success — otherwise the app would report a login
     * that is gone after restart (ghost session). Nothing is written when any
     * non-blank value fails to encrypt, so a partial session is never left
     * behind. Blank inputs encrypt to "" by design and are not failures.
     */
    fun saveSupabaseSession(accessToken: String, refreshToken: String, userId: String): Boolean {
        val p = prefs ?: return false
        val encAccess = CryptoVault.encryptLocal(accessToken)
        val encRefresh = CryptoVault.encryptLocal(refreshToken)
        val encUserId = CryptoVault.encryptLocal(userId)
        if ((accessToken.isNotBlank() && encAccess.isBlank()) ||
            (refreshToken.isNotBlank() && encRefresh.isBlank()) ||
            (userId.isNotBlank() && encUserId.isBlank())
        ) {
            return false
        }
        // commit(), not apply(): a rotated refresh token whose
        // async write is lost to process death or an app update
        // leaves the old token stored, and replaying it reads as
        // a revoked session on next launch.
        return p.edit()
            .putString("sb_access_token", encAccess)
            .putString("sb_refresh_token", encRefresh)
            .putString("sb_user_id", encUserId)
            .commit()
    }

    fun loadSupabaseAccessToken(): String = CryptoVault.decryptLocal(prefs?.getString("sb_access_token", "") ?: "")
    fun loadSupabaseRefreshToken(): String = CryptoVault.decryptLocal(prefs?.getString("sb_refresh_token", "") ?: "")
    fun loadSupabaseUserId(): String = CryptoVault.decryptLocal(prefs?.getString("sb_user_id", "") ?: "")

    fun saveActiveDeviceSessionId(sessionId: String) {
        // commit() for the same reason as saveSupabaseSession:
        // losing this id across an update must not read as a
        // foreign session.
        prefs?.edit()?.putString("sb_active_device_session_id", sessionId)?.commit()
    }

    fun loadActiveDeviceSessionId(): String =
        prefs?.getString("sb_active_device_session_id", "") ?: ""

    fun savePendingPkceVerifier(verifier: String) {
        prefs?.edit()?.putString("sb_pkce_verifier", CryptoVault.encryptLocal(verifier))?.apply()
    }

    fun loadPendingPkceVerifier(): String = CryptoVault.decryptLocal(prefs?.getString("sb_pkce_verifier", "") ?: "")

    fun clearPendingPkceVerifier() {
        prefs?.edit()?.remove("sb_pkce_verifier")?.apply()
    }

    fun savePendingOAuthState(state: String) {
        prefs?.edit()
            ?.putString("sb_oauth_state", CryptoVault.encryptLocal(state))
            ?.putLong("sb_oauth_state_ts", System.currentTimeMillis())
            ?.apply()
    }

    fun loadPendingOAuthState(): String = CryptoVault.decryptLocal(prefs?.getString("sb_oauth_state", "") ?: "")

    /** Epoch millis when the pending OAuth state was saved; 0 if none was recorded. */
    fun loadPendingOAuthStateTimestamp(): Long = prefs?.getLong("sb_oauth_state_ts", 0L) ?: 0L

    fun clearPendingOAuthState() {
        prefs?.edit()?.remove("sb_oauth_state")?.remove("sb_oauth_state_ts")?.apply()
    }

    private const val EMAIL_SEND_COOLDOWN_MS = 3_600_000L

    fun getEmailCooldownRemainingMs(purpose: String, email: String): Long {
        val p = prefs ?: return 0L
        val clean = email.trim().lowercase()
        if (clean.isBlank()) return 0L
        val lastSent = p.getLong("email_cd_${purpose}_$clean", 0L)
        if (lastSent <= 0L) return 0L
        val elapsed = System.currentTimeMillis() - lastSent
        return (EMAIL_SEND_COOLDOWN_MS - elapsed).coerceAtLeast(0L)
    }

    fun recordEmailSentTimestamp(purpose: String, email: String) {
        val p = prefs ?: return
        val clean = email.trim().lowercase()
        if (clean.isBlank()) return
        p.edit().putLong("email_cd_${purpose}_$clean", System.currentTimeMillis()).apply()
    }

    fun saveCloudKey(keyBytes: ByteArray) {
        val p = prefs ?: return
        val b64 = android.util.Base64.encodeToString(keyBytes, android.util.Base64.NO_WRAP)
        p.edit().putString("sb_cloud_key", CryptoVault.encryptLocal(b64)).apply()
    }

    /**
     * Stores the random PBKDF2 salt (see CryptoVault.generateCloudSalt) that
     * belongs to the wrapped cloud key, next to sb_cloud_key. The salt is not
     * secret, but it is stored encrypted like the key itself. Returns null
     * when no salt was stored (e.g. data wrapped before random salts).
     */
    fun saveCloudKeySalt(salt: ByteArray) {
        val p = prefs ?: return
        val b64 = android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)
        p.edit().putString("sb_cloud_key_salt", CryptoVault.encryptLocal(b64)).apply()
    }

    fun loadCloudKeySalt(): ByteArray? {
        val raw = CryptoVault.decryptLocal(prefs?.getString("sb_cloud_key_salt", "") ?: "")
        if (raw.isBlank()) return null
        return try {
            android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    fun loadCloudKey(): ByteArray? {
        val raw = CryptoVault.decryptLocal(prefs?.getString("sb_cloud_key", "") ?: "")
        if (raw.isBlank()) return null
        return try {
            android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    fun clearSupabaseSession() {
        val p = prefs ?: return
        p.edit()
            .remove("sb_access_token")
            .remove("sb_refresh_token")
            .remove("sb_user_id")
            .remove("sb_cloud_key")
            .remove("sb_cloud_key_salt")
            .remove("sb_active_device_session_id")
            .apply()
    }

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
                progressCache = emptyMap()
                novelShelfCache = emptyMap()
                comicShelfCache = emptyMap()
                Triple(
                    progressGen.incrementAndGet(),
                    novelShelfGen.incrementAndGet(),
                    comicShelfGen.incrementAndGet()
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

    fun allocateNextLocalUid(): Long {
        val p = prefs ?: return 80000001L
        val next = p.getLong("local_next_uid", 80000001L)
        p.edit().putLong("local_next_uid", next + 1L).apply()
        return next
    }

    fun registerLocalAccount(username: String, email: String) {
        val p = prefs ?: return
        val cleanHandle = "@" + username.trim().removePrefix("@").lowercase()
        if (cleanHandle.length <= 1) return
        val mapJson = try {
            JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        mapJson.put(cleanHandle, email.trim())
        p.edit().putString("local_username_email_map", mapJson.toString()).apply()
    }

    fun replaceLocalUsername(oldUsername: String, newUsername: String, email: String) {
        val p = prefs ?: return
        val oldHandle = "@" + oldUsername.trim().removePrefix("@").lowercase()
        val newHandle = "@" + newUsername.trim().removePrefix("@").lowercase()
        val mapJson = try {
            JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        if (oldHandle != newHandle && oldHandle.length > 1) {
            mapJson.remove(oldHandle)
        }
        if (newHandle.length > 1) {
            mapJson.put(newHandle, email.trim())
        }
        p.edit().putString("local_username_email_map", mapJson.toString()).apply()
    }

    fun isLocalUsernameTaken(username: String, currentUsername: String): Boolean {
        val p = prefs ?: return false
        val target = "@" + username.trim().removePrefix("@").lowercase()
        val current = "@" + currentUsername.trim().removePrefix("@").lowercase()
        if (target == current) return false
        return try {
            val mapJson = JSONObject(p.getString("local_username_email_map", "{}") ?: "{}")
            mapJson.has(target)
        } catch (_: Exception) {
            false
        }
    }

}

data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
