package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.literate.novel.core.AppLog

object NovelRepository {

    private val chapterNumberMigration = ChapterNumberMigration()

    var novels by mutableStateOf(
        bundledInitialNovels
    )
        private set

    /**
     * Local rows a locked gate may see. Remote adult rows never
     * enter the catalog while locked; bundled adult rows (the
     * R15 Syosetsu titles) must follow the same rule instead of
     * rendering a detail page whose chapters the gate refuses.
     * Reads gateVersion so snapshotFlow callers reload on unlock.
     */
    fun visibleLocalNovels(): List<Novel> {
        AgeGate.gateVersion
        return if (AgeGate.isAdult()) novels else novels.filter {
            !it.isAdult && !AgeGate.isAdultItem(it.id)
        }
    }

    private val savedBookshelves = mutableMapOf<String, BookshelfType>()
    private val removedLegacyOffline = mutableSetOf<String>()
    /** Observable bump so library reloads after dismissal. */
    var legacyOfflineVersion by mutableStateOf(0)
        private set
    private val savedProgress = mutableMapOf<String, ReadingProgress>()
    private val savedReviewsByNovel = mutableMapOf<String, MutableList<ReviewItem>>()
    val commentsByNovel = mutableStateMapOf<String, List<CommentItem>>()

    private var guestInitialized = false

    fun initGuestData() {
        if (guestInitialized) return
        guestInitialized = true
        loadGuestSnapshot()
        // Startup snapshot may predate Room hydration (JSON
        // fallback); re-read once Room state lands so Room, not
        // the legacy blob, is what the UI keeps. Registered once
        // here, not in loadGuestSnapshot, so a backup restore
        // reloading the snapshot cannot stack duplicate listeners.
        GuestStorage.addRoomHydrationListener {
            val shelves = GuestStorage.loadBookshelves()
            val progress = GuestStorage.loadReadingProgress()
            if (shelves == savedBookshelves && progress == savedProgress) {
                return@addRoomHydrationListener
            }
            savedBookshelves.clear()
            savedBookshelves.putAll(shelves)
            savedProgress.clear()
            savedProgress.putAll(progress)
            val updater: (Novel) -> Novel = { n ->
                n.copy(bookshelf = shelves[n.id], readingProgress = progress[n.id])
            }
            novels = novels.map(updater)
            remoteNovels = remoteNovels.map(updater)
        }
    }

    /**
     * Re-read all guest state from [GuestStorage] after an
     * out-of-band write (backup restore). Shelf/progress are
     * applied explicitly (including removals) before
     * [applySavedState], whose keep-existing fallback would
     * otherwise resurrect a shelf the restore removed.
     */
    fun reloadGuestData() {
        if (!guestInitialized) {
            initGuestData()
            return
        }
        loadGuestSnapshot()
        val shelves = GuestStorage.loadBookshelves()
        val progress = GuestStorage.loadReadingProgress()
        val updater: (Novel) -> Novel = { n ->
            applySavedState(
                n.copy(bookshelf = shelves[n.id], readingProgress = progress[n.id])
            )
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
    }

    private fun loadGuestSnapshot() {

        val (prof, loggedIn, avText, avColor) = GuestStorage.loadProfile()
        userProfile = prof
        isLoggedIn = loggedIn
        avatarText = avText
        avatarColor = avColor
        val (avImg, bnImg) = GuestStorage.loadProfileMedia()
        avatarImagePath = avImg
        bannerImagePath = bnImg
        bannerColor = GuestStorage.loadProfileBannerColor()
        profileMusic = GuestStorage.loadProfileMusic()
        savedMusicTracks = GuestStorage.loadSavedMusicTracks()
        notificationSettings = GuestStorage.loadNotificationSettings()
        privacySettings = GuestStorage.loadPrivacySettings()
        appSettings = GuestStorage.loadAppSettings()

        savedBookshelves.clear()
        savedBookshelves.putAll(GuestStorage.loadBookshelves())
        removedLegacyOffline.addAll(GuestStorage.loadRemovedLegacyOffline())

        savedProgress.clear()
        savedProgress.putAll(GuestStorage.loadReadingProgress())

        savedReviewsByNovel.clear()
        val loadedReviews = GuestStorage.loadUserReviews()
        for (entry in loadedReviews) {
            savedReviewsByNovel.getOrPut(entry.novelId) { mutableListOf() }.add(entry.review)
        }
        myReviewsList = loadedReviews.map { it.novelTitle to it.review }
        myReview = loadedReviews.firstOrNull()?.review

        commentsByNovel.clear()
        val loadedComments = GuestStorage.loadComments()
        for ((nid, list) in loadedComments) {
            commentsByNovel[nid] = list
        }

        novels = novels.map { applySavedState(it) }
        // Restored/shelved ids that no catalog list carries
        // still need a row, or the library (which renders
        // rows, not shelf keys) never shows the restore until
        // a remote page happens to contain the title.
        createMissingShelfRows()
    }

    /**
     * Materialize placeholder rows for shelf/progress ids
     * missing from both lists. Detail loading fills real
     * metadata on open; the placeholder keeps the adult
     * signal and honest Unknown status meanwhile.
     */
    private fun createMissingShelfRows() {
        val known = novels.map { it.id }.toSet()
        val missing = (savedBookshelves.keys + savedProgress.keys)
            .filter {
                it !in known &&
                    !it.startsWith("legacy_offline__") &&
                    NovelProviders.isKnownNovelId(it)
            }
        if (missing.isEmpty()) return
        val rows = missing.map { id ->
            val remote = remoteNovels.find { it.id == id }
            val base = remote ?: placeholderNovel(id)
            applySavedState(
                base.copy(
                    bookshelf = savedBookshelves[id],
                    readingProgress = savedProgress[id]
                )
            )
        }
        novels = novels + rows
    }

    private fun placeholderNovel(id: String): Novel {
        val cleanTitle = id.substringAfter('_', id)
            .replace('-', ' ').replace('_', ' ').trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { w ->
                w.replaceFirstChar { c -> c.uppercase() }
            }
            .ifBlank { id }
        return Novel(
            id = id,
            title = cleanTitle,
            coverUrl = "",
            rating = 0.0,
            totalVotes = 0,
            status = STATUS_UNKNOWN,
            chapters = savedProgress[id]?.totalChapters ?: 0,
            genres = emptyList(),
            author = "",
            originalLanguage = "",
            releaseYear = 0,
            synopsis = "",
            bookshelf = savedBookshelves[id],
            readingProgress = savedProgress[id],
            isAdult = AgeGate.isAdultItem(id)
        )
    }

    /**
     * Resolve a notification/deep-link target to a row the
     * detail screen can open, creating the placeholder when
     * the title is in no loaded list. False for unknown ids
     * and for adult titles while the gate is locked.
     */
    fun ensureNovelRow(id: String): Boolean {
        if (!NovelProviders.isKnownNovelId(id)) return false
        val existing = getNovelById(id)
        val adult = existing?.isAdult == true ||
            AgeGate.isAdultItem(id)
        if (adult && !AgeGate.isAdult()) return false
        if (existing != null) return true
        novels = novels + applySavedState(placeholderNovel(id))
        return true
    }

    private fun applySavedState(novel: Novel): Novel {
        val shelf = savedBookshelves[novel.id]
        val prog = savedProgress[novel.id]
        val userRevs = savedReviewsByNovel[novel.id].orEmpty()
        if (shelf == null && prog == null && userRevs.isEmpty()) return novel
        val avgRating = if (userRevs.isNotEmpty()) {
            val avg = userRevs.map { it.stars.toDouble() }.average()
            (kotlin.math.round(avg * 10.0) / 10.0)
        } else novel.rating
        return novel.copy(
            bookshelf = shelf ?: novel.bookshelf,
            readingProgress = prog ?: novel.readingProgress,
            reviews = if (userRevs.isNotEmpty()) userRevs else novel.reviews,
            rating = avgRating,
            totalVotes = if (userRevs.isNotEmpty()) userRevs.size else novel.totalVotes
        )
    }

    // Remote catalog state lives in RemoteCatalogLoader; these
    // delegating properties keep the public NovelRepository API
    // and snapshot-state tracking unchanged.
    var remoteNovels: List<Novel>
        get() = remoteCatalog.remoteNovels
        private set(value) {
            remoteCatalog.remoteNovels = value
        }
    var remoteTotalCount: Int
        get() = remoteCatalog.remoteTotalCount
        private set(value) {
            remoteCatalog.remoteTotalCount = value
        }
    var hasMoreRemote: Boolean
        get() = remoteCatalog.hasMoreRemote
        private set(value) {
            remoteCatalog.hasMoreRemote = value
        }
    var isLoadingRemote: Boolean
        get() = remoteCatalog.isLoadingRemote
        private set(value) {
            remoteCatalog.isLoadingRemote = value
        }
    var remoteError: Boolean
        get() = remoteCatalog.remoteError
        private set(value) {
            remoteCatalog.remoteError = value
        }

    suspend fun loadRemoteNovels(
        search: String,
        genre: String,
        status: String,
        reset: Boolean = false,
        forceReload: Boolean = false
    ) = remoteCatalog.loadRemoteNovels(search, genre, status, reset, forceReload)

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val remoteCatalog = RemoteCatalogLoader(
        applySavedState = { applySavedState(it) },
        // Visible rows only: a gate-hidden local copy must
        // not suppress its remote twin in the loader.
        novelsProvider = { visibleLocalNovels() }
    )
    private val chapterLoader = ChapterLoader(
        repoScope = repoScope,
        getNovelById = { getNovelById(it) },
        applySavedState = { applySavedState(it) },
        reconcileOngoingShelfOnChapterUpdate = { novelId, total ->
            reconcileOngoingShelfOnChapterUpdate(novelId, total)
        },
        // Visible rows only: a gate-hidden local copy must
        // not suppress its remote twin in the loader.
        novelsProvider = { visibleLocalNovels() },
        novelsSetter = { novels = it },
        remoteNovelsProvider = { remoteNovels },
        remoteNovelsSetter = { remoteNovels = it },
        appSettingsProvider = { appSettings },
        onDetailLoaded = { novelId, detail ->
            migrateToSourceNumbers(novelId, detail)
        }
    )

    /**
     * One-time positional -> source chapter number migration
     * for stored progress and downloads. See
     * [ChapterNumberMigration] for mapping and limits.
     */
    private fun migrateToSourceNumbers(novelId: String, detail: Novel) {
        if (!chapterNumberMigration.needsMigration(novelId)) return
        if (!detail.chapterListComplete) return
        // An empty list must not burn the one-time marker.
        if (detail.chaptersList.isEmpty()) return
        val migrated = GuestStorage.loadSourceNumberMigrated()
        if (novelId in migrated) return
        val mapping = chapterNumberMigration.mappingFor(detail)
        if (mapping.isNotEmpty()) {
            DownloadManager.migrateNovelDownloads(novelId, mapping)
        }
        val updated = chapterNumberMigration.migrateProgress(
            savedProgress[novelId], detail
        )
        if (updated != null) {
            savedProgress[novelId] = updated
            GuestStorage.saveReadingProgress(savedProgress)
            SupabaseSync.pushReadingProgress(
                "novel", novelId,
                updated.currentChapter, updated.totalChapters,
                clientUpdatedAtMs = updated.updatedAtMs
            )
        }
        GuestStorage.saveSourceNumberMigrated(migrated + novelId)
    }
    private val favoriteGenres = FavoriteGenreTracker(
        repoScope = repoScope,
        // Visible rows only: a gate-hidden local copy must
        // not suppress its remote twin in the loader.
        novelsProvider = { visibleLocalNovels() },
        remoteNovelsProvider = { remoteNovels },
        userProfileProvider = { userProfile },
        userProfileSetter = { userProfile = it },
        persistProfile = { persistProfile() }
    )
    fun isLoadingChaptersFor(novelId: String): Boolean =
        chapterLoader.isLoadingChaptersFor(novelId)

    fun hasMoreChapters(novelId: String): Boolean =
        chapterLoader.hasMoreChapters(novelId)

    fun chapterLoadErrorFor(novelId: String): String? =
        chapterLoader.chapterLoadErrorFor(novelId)

    suspend fun loadChaptersIfNeeded(
        novelId: String,
        loadNextPage: Boolean = false
    ): Boolean = chapterLoader.loadChaptersIfNeeded(novelId, loadNextPage)

    suspend fun loadChapterContent(
        novelId: String,
        chapter: ChapterItem,
        onPartial: ((String) -> Unit)? = null
    ): LoadedChapter =
        chapterLoader.loadChapterContent(novelId, chapter, onPartial)

    var isLoggedIn by mutableStateOf(false)
    var avatarColor by mutableStateOf(0xFF1F1E2E)
    var avatarText by mutableStateOf("G")
    var avatarImagePath by mutableStateOf("")
    var bannerImagePath by mutableStateOf("")
    var bannerColor by mutableStateOf(0xFF2B2D31L)
    var profileMusic by mutableStateOf<ProfileMusicTrack?>(null)
    var savedMusicTracks by mutableStateOf<List<ProfileMusicTrack>>(emptyList())

    var userProfile by mutableStateOf(
        UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList()
        )
    )

    var notificationSettings by mutableStateOf(NotificationSettings())
    var privacySettings by mutableStateOf(PrivacySettings())
    var appSettings by mutableStateOf(AppSettings())

    fun updateAppSettings(newSettings: AppSettings) {
        appSettings = newSettings
        GuestStorage.saveAppSettings(newSettings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }

    fun applyCloudSettings(
        app: AppSettings,
        notif: NotificationSettings,
        priv: PrivacySettings
    ) {
        appSettings = app
        notificationSettings = notif
        privacySettings = priv
        GuestStorage.saveAppSettings(app)
        GuestStorage.saveNotificationSettings(notif)
        GuestStorage.savePrivacySettings(priv)
    }

    fun loadCustomFontFamily(): androidx.compose.ui.text.font.FontFamily? {
        val path = appSettings.customFontPath
        if (path.isBlank()) return null
        val lower = path.lowercase()
        if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) return null
        return try {
            val file = java.io.File(path)
            if (file.exists() && LiterateCache.isSafeLocalMediaFile(file)) {
                androidx.compose.ui.text.font.FontFamily(android.graphics.Typeface.createFromFile(file))
            } else null
        } catch (e: Exception) {
            AppLog.swallowed("NovelRepository", e)
            null
        }
    }

    var myReview by mutableStateOf<ReviewItem?>(null)
    var myReviewsList by mutableStateOf<List<Pair<String, ReviewItem>>>(emptyList())

    val collectionCount: Int
        get() = novels.count { it.bookshelf != null }
    val readingCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.CURRENTLY_READING }
    val savedCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.WANT_TO_READ }
    val finishedCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.READ }
    val ratedCount: Int
        get() = myReviewsList.size

    private fun persistProfile() {
        GuestStorage.saveProfile(userProfile, isLoggedIn, avatarText, avatarColor)
        SupabaseSync.pushProfile(userProfile)
    }

    fun applyCloudProfile(
        name: String,
        username: String,
        email: String,
        bio: String,
        favoriteGenres: List<String>,
        uid: Long = userProfile.uid,
        cloudAvatarColor: Long = 0L,
        cloudBannerColor: Long = 0L
    ) {
        val cleanDisplayEmail = email.replace("+literate@", "@", ignoreCase = true)
        userProfile = userProfile.copy(
            name = name.ifBlank { userProfile.name },
            username = username.ifBlank { userProfile.username },
            email = cleanDisplayEmail.ifBlank { userProfile.email },
            // Cloud "null"/blank must not overwrite a real
            // local bio, and a stored literal "null" sanitizes
            // to empty instead of surviving as the fallback.
            bio = cleanBio(bio).ifBlank {
                cleanBio(userProfile.bio)
            },
            favoriteGenres = if (favoriteGenres.isNotEmpty()) {
                favoriteGenres.map { normalizeGenreLabel(it) }.filter { it.isNotBlank() }.distinct()
            } else userProfile.favoriteGenres,
            uid = if (uid >= 80000001L) uid else userProfile.uid
        )
        if (cloudAvatarColor > 0L) avatarColor = cloudAvatarColor
        if (cloudBannerColor > 0L) {
            bannerColor = cloudBannerColor
            GuestStorage.saveProfileBannerColor(cloudBannerColor)
        }
        if (userProfile.name.isNotBlank() && userProfile.name != "Tamu (Guest)") {
            avatarText = userProfile.name.take(1).uppercase()
        }
        GuestStorage.saveProfile(userProfile, isLoggedIn, avatarText, avatarColor)
    }

    fun applyCloudCollections(
        items: List<Triple<String, String, String>>,
        shelves: Map<String, BookshelfType>
    ) {
        // Device-local recovery shelves survive cloud refresh:
        // they are never uploaded, so cloud has no copy.
        val localLegacyShelves = savedBookshelves.filterKeys {
            it.startsWith("legacy_offline__")
        }
        savedBookshelves.clear()
        savedBookshelves.putAll(shelves.filterKeys {
            !it.startsWith("legacy_offline__")
        })
        savedBookshelves.putAll(localLegacyShelves)
        GuestStorage.saveBookshelves(savedBookshelves)

        val existingIds = novels.map { it.id }.toSet()
        val extraNovels = items.mapNotNull { (id, title, coverUrl) ->
            val shelf = shelves[id]
            // Device-local recovery entries never materialize
            // from cloud on another device.
            if (id.startsWith("legacy_offline__") ||
                id in existingIds || shelf == null ||
                !NovelProviders.isKnownNovelId(id)
            ) null
            else Novel(
                id = id,
                title = title.ifBlank { id },
                coverUrl = coverUrl,
                rating = 0.0,
                totalVotes = 0,
                status = "Ongoing",
                chapters = 1,
                genres = emptyList(),
                author = "",
                originalLanguage = "",
                releaseYear = 0,
                synopsis = "",
                bookshelf = shelf
            )
        }
        novels = (novels + extraNovels).map { n ->
            n.copy(bookshelf = savedBookshelves[n.id])
        }
        remoteNovels = remoteNovels.map { n ->
            n.copy(bookshelf = savedBookshelves[n.id])
        }
        refreshFavoriteGenres()
    }

    fun applyCloudReadingProgress(progressMap: Map<String, ReadingProgress>) {
        // Per-item merge, never wholesale replace (21 Dec 2026
        // review): newer local progress and local-only rows survive
        // a pull; a cloud row wins only on stamp with no local
        // write/delete still in flight for that item.
        val pendingPushIds = SupabaseSync.pendingProgressPushIds("novel")
        val pendingDeleteIds = SupabaseSync.pendingProgressDeleteIds("novel")
        val mergedProgress = mergeNovelProgress(
            savedProgress, progressMap, pendingPushIds, pendingDeleteIds
        )
        // Local entry beat a cloud row on stamp but its push is not
        // in flight (failed, or predates login): re-push so cloud
        // converges instead of re-litigating every pull.
        for ((id, cloudProg) in progressMap) {
            val local = savedProgress[id] ?: continue
            if (id in pendingPushIds || id in pendingDeleteIds ||
                local.updatedAtMs <= cloudProg.updatedAtMs
            ) continue
            SupabaseSync.pushReadingProgress(
                "novel", id, local.currentChapter, local.totalChapters,
                clientUpdatedAtMs = local.updatedAtMs,
                isConvergenceRepush = true
            )
        }
        savedProgress.clear()
        savedProgress.putAll(mergedProgress)
        GuestStorage.saveReadingProgress(savedProgress)

        val existingIds = novels.map { it.id }.toSet()
        val missingFromLocal = mergedProgress.entries.mapNotNull { (id, prog) ->
            if (id.startsWith("legacy_offline__") ||
                id in existingIds ||
                !NovelProviders.isKnownNovelId(id)
            ) return@mapNotNull null
            val fromRemote = remoteNovels.find { it.id == id }
            if (fromRemote != null) {
                fromRemote.copy(readingProgress = prog, bookshelf = savedBookshelves[id] ?: fromRemote.bookshelf)
            } else {
                val cleanTitle = id
                    .removePrefix("sn_").removePrefix("zk_").removePrefix("nf_").removePrefix("sy_")
                    .replace('-', ' ').replace('_', ' ').trim()
                    .split(Regex("\\s+"))
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
                    .ifBlank { id }
                Novel(
                    id = id,
                    title = cleanTitle,
                    coverUrl = "",
                    rating = 0.0,
                    totalVotes = 0,
                    status = "Ongoing",
                    chapters = prog.totalChapters.coerceAtLeast(1),
                    genres = emptyList(),
                    author = "",
                    originalLanguage = "",
                    releaseYear = 0,
                    synopsis = "",
                    bookshelf = savedBookshelves[id],
                    readingProgress = prog
                )
            }
        }

        novels = (novels + missingFromLocal).map { n ->
            n.copy(readingProgress = mergedProgress[n.id])
        }
        remoteNovels = remoteNovels.map { n ->
            n.copy(readingProgress = mergedProgress[n.id])
        }
        refreshFavoriteGenres()
    }

    fun signIn(identifier: String) {
        isLoggedIn = true
        val trimmed = identifier.trim()
        if (trimmed.isNotBlank()) {
            val isEmail = trimmed.contains("@") && !trimmed.startsWith("@")
            val derivedName = (if (isEmail) trimmed.substringBefore("@") else trimmed.removePrefix("@"))
                .ifBlank { userProfile.name }
            userProfile = userProfile.copy(
                name = if (userProfile.name == "Tamu (Guest)") derivedName else userProfile.name,
                username = if (userProfile.username == "@guest") "@$derivedName" else userProfile.username,
                email = if (isEmail) trimmed else userProfile.email,
                uid = if (userProfile.uid < 80000001L) GuestStorage.allocateNextLocalUid() else userProfile.uid
            )
            if (avatarText == "G") {
                avatarText = userProfile.name.take(1).uppercase()
            }
        }
        persistProfile()
    }

    fun signUp(username: String, email: String, fullName: String = username) {
        isLoggedIn = true
        val cleanName = fullName.trim().removePrefix("@").ifBlank { userProfile.name }
        val cleanUser = username.trim().let { if (it.startsWith("@")) it else "@$it" }.lowercase()
        val allocatedUid = GuestStorage.allocateNextLocalUid()
        userProfile = userProfile.copy(
            name = cleanName,
            username = if (cleanUser.length > 1) cleanUser else userProfile.username,
            email = email.trim().ifBlank { userProfile.email },
            uid = allocatedUid
        )
        avatarText = cleanName.take(1).uppercase().ifBlank { "G" }
        GuestStorage.registerLocalAccount(userProfile.username, userProfile.email)
        persistProfile()
    }

    fun signOut() {
        SupabaseSync.signOut()
        isLoggedIn = false
        GuestStorage.clearAccountLocalData()
        ComicRepository.clearLocalCollections()
        savedBookshelves.clear()
        savedProgress.clear()
        novels = novels.map { it.copy(bookshelf = null, readingProgress = null) }
        remoteNovels = remoteNovels.map { it.copy(bookshelf = null, readingProgress = null) }
        userProfile = UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList(),
            uid = 80000001L,
            usernameUpdatedAtMs = 0L
        )
        avatarText = "G"
        avatarColor = 0xFF1F1E2E
        bannerColor = 0xFF111827
        avatarImagePath = ""
        bannerImagePath = ""
        profileMusic = null
        savedMusicTracks = emptyList()
        appSettings = AppSettings()
        notificationSettings = NotificationSettings()
        privacySettings = PrivacySettings()
        GuestStorage.saveProfile(userProfile, false, avatarText, avatarColor)
    }

    fun updateAvatar(label: String, colorHex: Long) {
        avatarText = label
        avatarColor = colorHex
        persistProfile()
        SupabaseSync.pushProfile(userProfile)
    }

    fun normalizeGenreLabel(raw: String): String =
        FavoriteGenreTracker.normalizeGenreLabel(raw)

    fun computeAccurateFavoriteGenres(): List<String> =
        favoriteGenres.computeAccurateFavoriteGenres()

    private fun refreshFavoriteGenres() = favoriteGenres.refreshFavoriteGenres()

    fun updateReadingProgress(novelId: String, chapterNumber: Int, isChapterFinished: Boolean = false) {
        val target = getNovelById(novelId) ?: return
        // Chapter numbers can be sparse (locked source chapters
        // filtered out): clamp to the last visible number, not
        // the visible count.
        val lastNumber = target.chaptersList.lastOrNull()?.number
            ?: target.chapters
        val total = maxOf(
            target.chapters, lastNumber
        ).coerceAtLeast(1)
        // Chapter 0 (and a second leading special at -1) is a
        // real prolog/ilustrasi slot; duplicate-offset keys
        // (100001) stay stored verbatim so resume finds the
        // exact chapter, without inflating the total.
        val clamped = if (chapterNumber >= 100000) {
            chapterNumber
        } else {
            chapterNumber.coerceIn(-10, total)
        }
        val newProgress = ReadingProgress(
            currentChapter = clamped,
            // Sparse numbers: total is the last number, not the
            // visible count, or progress reads 3 / 2 (150%).
            totalChapters = total,
            lastReadText = "Terakhir dibaca baru saja",
            updatedAtMs = System.currentTimeMillis()
        )
        val isCompleted = target.status.equals("Completed", ignoreCase = true) ||
            target.status.equals("Tamat", ignoreCase = true)
        val isLastChapter = clamped >= lastNumber && !hasMoreChapters(novelId)
        val newShelf: BookshelfType? = when {
            isLastChapter && isChapterFinished && (target.bookshelf != null || isCompleted) -> BookshelfType.READ
            target.bookshelf == BookshelfType.READ && isLastChapter -> BookshelfType.READ
            target.bookshelf != null -> BookshelfType.CURRENTLY_READING
            else -> null
        }

        savedProgress[novelId] = newProgress
        if (newShelf != null) {
            savedBookshelves[novelId] = newShelf
            GuestStorage.saveBookshelves(savedBookshelves)
        }
        GuestStorage.saveReadingProgress(savedProgress)

        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) n.copy(readingProgress = newProgress, bookshelf = newShelf) else n
        }
        if (novels.any { it.id == novelId }) {
            novels = novels.map(updater)
        } else if (!novelId.startsWith("legacy_offline__")) {
            // Synthesized offline cards stay derived, never
            // promoted into the ordinary novel list.
            val updated = updater(target)
            novels = novels + updated
            remoteNovels = remoteNovels.map(updater)
        }
        SupabaseSync.pushReadingProgress(
            "novel", novelId, clamped, total,
            clientUpdatedAtMs = newProgress.updatedAtMs
        )
        if (newShelf != null && target.bookshelf != newShelf) {
            SupabaseSync.pushCollectionItem("novel", novelId, target.title, target.coverUrl, newShelf)
        }
        refreshFavoriteGenres()
    }

    fun reconcileOngoingShelfOnChapterUpdate(novelId: String, newTotalChapters: Int) {
        if (newTotalChapters <= 0) return
        val target = getNovelById(novelId) ?: return
        val isOngoing = !target.status.equals("Tamat", ignoreCase = true) &&
            !target.status.equals("Completed", ignoreCase = true) &&
            !target.status.equals("Finished", ignoreCase = true)
        if (!isOngoing || target.bookshelf != BookshelfType.READ) return

        val prevProg = savedProgress[novelId]
        val prevTotal = prevProg?.totalChapters ?: target.chapters
        val curCh = prevProg?.currentChapter ?: 0
        if (newTotalChapters > prevTotal || curCh < newTotalChapters) {
            val updatedProg = (prevProg ?: ReadingProgress(curCh.coerceAtLeast(1), newTotalChapters, "Chapter baru tersedia"))
                .copy(
                    totalChapters = newTotalChapters,
                    updatedAtMs = System.currentTimeMillis()
                )
            savedProgress[novelId] = updatedProg
            savedBookshelves[novelId] = BookshelfType.CURRENTLY_READING
            GuestStorage.saveReadingProgress(savedProgress)
            GuestStorage.saveBookshelves(savedBookshelves)

            val updater: (Novel) -> Novel = { n ->
                if (n.id == novelId) n.copy(bookshelf = BookshelfType.CURRENTLY_READING, readingProgress = updatedProg) else n
            }
            novels = novels.map(updater)
            remoteNovels = remoteNovels.map(updater)
            SupabaseSync.pushCollectionItem("novel", novelId, target.title, target.coverUrl, BookshelfType.CURRENTLY_READING)
            SupabaseSync.pushReadingProgress(
                "novel", novelId, updatedProg.currentChapter, newTotalChapters,
                clientUpdatedAtMs = updatedProg.updatedAtMs
            )
            refreshFavoriteGenres()
        }
    }

    fun toggleReviewHelpful(novelId: String, reviewId: String) {
        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) {
                n.copy(
                    reviews = n.reviews.map { r ->
                        if (r.id == reviewId) r.copy(helpfulCount = r.helpfulCount + 1) else r
                    }
                )
            } else n
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
    }

    fun getNovelById(id: String): Novel? =
        // Synthetic aliases are derived from current downloads;
        // a stored/promoted copy goes stale as chapters change.
        if (id.startsWith("legacy_offline__")) {
            offlineDownloadNovels().find { it.id == id }
        } else {
            novels.find { it.id == id }
                ?: remoteNovels.find { it.id == id }
                ?: offlineDownloadNovels().find { it.id == id }
        }

    /** A downloaded copy needs the legacy_offline entry only when
     * it has no identity, its body fails the bound hash, or the
     * catalog row at its number points at a different source. */
    internal fun isDisplacedDownload(
        meta: DownloadManager.RecoveryMeta?,
        row: ChapterItem?,
        catalogComplete: Boolean = false
    ): Boolean =
        meta?.identity == null || meta.hashValid != true ||
            (row != null && row.externalUrl != meta.identity) ||
            // Loaded, complete catalog with a gap at this number:
            // the chapter was locked/removed, copy needs recovery.
            // Detail not loaded yet (catalogComplete false) is not
            // displacement.
            (row == null && catalogComplete)

    /**
     * Offline-only entries for downloaded chapters whose provider
     * left the catalog (22 Dec 2026 swap): saved text stays
     * reachable in the library without reviving retired network
     * providers. Chapter bodies resolve from disk first.
     */
    fun offlineDownloadNovels(): List<Novel> {
        val knownNovels = (novels + remoteNovels).associateBy { it.id }
        val known = knownNovels.keys
        val legacy = DownloadManager.downloadedNovelChapters.entries
            .filter { (id, _) ->
                id in known && DownloadManager.isEnglishNovelId(id) &&
                    (AgeGate.isAdult() ||
                        (!knownNovels.getValue(id).isAdult &&
                            !AgeGate.isAdultItem(id)))
            }
            .mapNotNull { (id, chapters) ->
                val base = knownNovels.getValue(id)
                val snapshot = DownloadManager
                    .recoverySnapshot(id, chapters)
                // Copies the catalog row at that number cannot
                // serve: unidentified legacy, or identity-bound
                // but displaced to another visible number. No row
                // at that number (detail not loaded yet) is not
                // displacement.
                val displaced = chapters.filter { number ->
                    isDisplacedDownload(
                        snapshot[number],
                        base.chaptersList
                            .firstOrNull { it.number == number },
                        catalogComplete = base.chaptersList
                            .isNotEmpty() && !hasMoreChapters(id)
                    )
                }.toSet()
                val syntheticId = "legacy_offline__$id"
                // Removal is per dismissed copy, not per novel:
                // a later displaced download must reappear.
                val visibleDisplaced = displaced.filter { number ->
                    val fingerprint = snapshot[number]?.fingerprint
                    "$syntheticId#$number#${fingerprint ?: "legacy"}" !in
                        removedLegacyOffline
                }.toSet()
                if (visibleDisplaced.isEmpty()) null else {
                    base.copy(
                        id = syntheticId,
                        title = base.title + " (offline lama)",
                        status = "Offline",
                        chapters = visibleDisplaced.size,
                        // Offline contract: no URL, so a disk
                        // miss can never become a provider fetch.
                        chaptersList = visibleDisplaced.sorted().map { number ->
                            ChapterItem(
                                number = number,
                                title = "Chapter $number",
                                offlineFingerprint =
                                    snapshot[number]?.fingerprint
                            )
                        },
                        readingProgress = savedProgress[syntheticId],
                        // Selectable on first upgrade; explicit
                        // removal is tracked separately so the
                        // card does not reappear after reload.
                        bookshelf = savedBookshelves[syntheticId]
                            ?: BookshelfType.WANT_TO_READ
                    )
                }
            }
        return legacy + DownloadManager.downloadedNovelChapters.entries
            .filter { (id, chapters) ->
                id !in known && chapters.isNotEmpty() &&
                    (AgeGate.isAdult() || !AgeGate.isAdultItem(id))
            }
            .map { (id, chapters) ->
                Novel(
                    id = id,
                    title = id.substringAfter('_')
                        .replace('-', ' ').replace('_', ' ')
                        .trim().ifBlank { id }
                        .replaceFirstChar { it.uppercase() },
                    coverUrl = "",
                    rating = 0.0,
                    totalVotes = 0,
                    status = "Offline",
                    chapters = chapters.size,
                    genres = listOf("Novel"),
                    author = "Unknown",
                    originalLanguage = "Offline",
                    releaseYear = 0,
                    synopsis = "Chapter terdownload dari provider lama, " +
                        "tersedia offline.",
                    // No URL: offline contract reads the saved
                    // body even if its binding went stale.
                    chaptersList = chapters.sorted().map { number ->
                        ChapterItem(
                            number = number,
                            title = "Chapter $number"
                        )
                    },
                    readingProgress = savedProgress[id],
                    isAdult = AgeGate.isAdultItem(id),
                    bookshelf = savedBookshelves[id]
                        ?: BookshelfType.WANT_TO_READ
                )
            }
    }

    fun removeNovelProgress(novelId: String) {
        savedProgress.remove(novelId)
        GuestStorage.saveReadingProgress(savedProgress, durable = true)
        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) n.copy(readingProgress = null) else n
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
        SupabaseSync.deleteReadingProgress("novel", novelId)
    }

    fun updateBookshelf(
        novelId: String,
        shelf: BookshelfType?,
        dismissedChapters: List<ChapterItem>? = null
    ) {
        // Capture before tombstoning so cloud collection deletion
        // still resolves the entry.
        val captured = getNovelById(novelId)
        if (novelId.startsWith("legacy_offline__")) {
            if (shelf == null) {
                // Dismiss exactly the copies on the selected card
                // snapshot, never copies displaced afterwards.
                (dismissedChapters ?: captured?.chaptersList)
                    ?.forEach { chapter ->
                        removedLegacyOffline +=
                            "$novelId#${chapter.number}#" +
                            (chapter.offlineFingerprint ?: "legacy")
                    }
            } else {
                removedLegacyOffline.removeAll {
                    it.startsWith("$novelId#")
                }
            }
            GuestStorage.saveRemovedLegacyOffline(removedLegacyOffline)
            legacyOfflineVersion++
        }
        if (shelf != null) {
            savedBookshelves[novelId] = shelf
        } else {
            savedBookshelves.remove(novelId)
            savedProgress.remove(novelId)
            GuestStorage.saveReadingProgress(
                savedProgress, durable = true
            )
            SupabaseSync.deleteReadingProgress("novel", novelId)
        }
        GuestStorage.saveBookshelves(
            savedBookshelves, durable = shelf == null
        )

        val inLocal = novels.any { it.id == novelId }
        if (inLocal) {
            novels = novels.map {
                if (it.id == novelId) {
                    it.copy(
                        bookshelf = shelf,
                        readingProgress = if (shelf == null) null else it.readingProgress
                    )
                } else it
            }
        } else if (!novelId.startsWith("legacy_offline__")) {
            val remote = remoteNovels.find { it.id == novelId }
            if (remote != null) {
                val updated = remote.copy(
                    bookshelf = shelf,
                    readingProgress = if (shelf == null) null else remote.readingProgress
                )
                novels = novels + updated
                remoteNovels = remoteNovels.map { if (it.id == novelId) updated else it }
            }
        }
        (captured ?: getNovelById(novelId))?.let { n ->
            SupabaseSync.pushCollectionItem("novel", novelId, n.title, n.coverUrl, shelf)
        }
        refreshFavoriteGenres()
    }

    fun addReview(novelId: String, stars: Float, content: String, isSpoiler: Boolean, progressTag: String?) {
        val newRev = ReviewItem(
            id = "rev_${System.currentTimeMillis()}",
            userName = userProfile.name,
            avatarColor = avatarColor,
            stars = stars,
            content = content,
            isSpoiler = isSpoiler,
            progressTag = progressTag
        )
        val novelTitle = getNovelById(novelId)?.title ?: "Novel"

        val listForNovel = savedReviewsByNovel.getOrPut(novelId) { mutableListOf() }
        listForNovel.add(0, newRev)

        val allSaved = mutableListOf<SavedUserReview>()
        for ((nid, revs) in savedReviewsByNovel) {
            val t = getNovelById(nid)?.title ?: if (nid == novelId) novelTitle else "Novel"
            for (r in revs) {
                allSaved.add(SavedUserReview(nid, t, r))
            }
        }
        GuestStorage.saveUserReviews(allSaved)

        val updater: (Novel) -> Novel = {
            if (it.id == novelId) {
                val updatedReviews = listOf(newRev) + it.reviews
                val newVotes = updatedReviews.size
                val newAvg = updatedReviews.map { r -> r.stars.toDouble() }.average()
                it.copy(
                    reviews = updatedReviews,
                    totalVotes = newVotes,
                    rating = (kotlin.math.round(newAvg * 10.0) / 10.0)
                )
            } else it
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
        myReviewsList = listOf(novelTitle to newRev) + myReviewsList.filterNot { it.first == novelTitle }
        myReview = newRev
    }

    fun addComment(novelId: String, content: String) {
        val clean = content.trim()
        if (clean.isBlank()) return
        val newComment = CommentItem(
            id = "cmt_${System.currentTimeMillis()}",
            userName = userProfile.name,
            avatarColor = avatarColor,
            content = clean,
            timestampText = "Baru saja"
        )
        val updated = listOf(newComment) + commentsByNovel[novelId].orEmpty()
        commentsByNovel[novelId] = updated
        GuestStorage.saveComments(commentsByNovel.toMap())
    }

    private const val USERNAME_COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L

    fun getRemainingUsernameCooldownDays(): Int {
        val last = userProfile.usernameUpdatedAtMs
        if (last <= 0L) return 0
        val elapsed = System.currentTimeMillis() - last
        if (elapsed >= USERNAME_COOLDOWN_MS) return 0
        val remainingMs = USERNAME_COOLDOWN_MS - elapsed
        return ((remainingMs + 86_399_999L) / 86_400_000L).toInt().coerceIn(1, 7)
    }

    fun updateUserProfile(name: String, username: String, email: String, bio: String) {
        val oldUsername = userProfile.username
        val usernameChanged = !oldUsername.equals(username, ignoreCase = true)
        if (usernameChanged) {
            GuestStorage.replaceLocalUsername(oldUsername, username, email)
        }
        userProfile = userProfile.copy(
            name = name,
            username = username,
            email = email,
            bio = cleanBio(bio),
            usernameUpdatedAtMs = if (usernameChanged) System.currentTimeMillis() else userProfile.usernameUpdatedAtMs
        )
        persistProfile()
    }

    fun updateProfileAvatarImage(path: String) {
        avatarImagePath = path
        GuestStorage.saveProfileMedia(avatarImagePath, bannerImagePath)
        SupabaseSync.pushProfileMedia(isAvatar = true, localPath = path)
    }

    fun updateProfileBannerImage(path: String) {
        bannerImagePath = path
        GuestStorage.saveProfileMedia(avatarImagePath, bannerImagePath)
        SupabaseSync.pushProfileMedia(isAvatar = false, localPath = path)
    }

    fun updateProfileBannerColor(colorHex: Long) {
        bannerColor = colorHex
        bannerImagePath = ""
        GuestStorage.saveProfileBannerColor(colorHex)
        GuestStorage.saveProfileMedia(avatarImagePath, "")
        SupabaseSync.pushProfileMedia(isAvatar = false, localPath = "")
        SupabaseSync.pushProfile(userProfile)
    }

    fun setProfileMusicTrack(track: ProfileMusicTrack?) {
        profileMusic = track
        GuestStorage.saveProfileMusic(track)
        SupabaseSync.pushProfile(userProfile)
    }

    fun applyCloudProfileMedia(avatarPath: String, bannerPath: String) {
        avatarImagePath = avatarPath
        bannerImagePath = bannerPath
        GuestStorage.saveProfileMedia(avatarPath, bannerPath)
    }

    fun applyCloudProfileMusic(track: ProfileMusicTrack?) {
        profileMusic = track
        GuestStorage.saveProfileMusic(track)
    }

    fun toggleSavedMusicTrack(track: ProfileMusicTrack): Boolean {
        val exists = savedMusicTracks.any { it.videoId == track.videoId }
        val updated = if (exists) {
            savedMusicTracks.filterNot { it.videoId == track.videoId }
        } else {
            listOf(track) + savedMusicTracks
        }
        savedMusicTracks = updated
        GuestStorage.saveSavedMusicTracks(updated)
        return !exists
    }

    fun updateNotificationSettings(settings: NotificationSettings) {
        notificationSettings = settings
        GuestStorage.saveNotificationSettings(settings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }

    fun updatePrivacySettings(settings: PrivacySettings) {
        privacySettings = settings
        GuestStorage.savePrivacySettings(settings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }
}
