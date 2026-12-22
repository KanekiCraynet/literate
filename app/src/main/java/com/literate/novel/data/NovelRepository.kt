package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

object NovelRepository {

    var novels by mutableStateOf(
        bundledInitialNovels
    )
        private set

    private val savedBookshelves = mutableMapOf<String, BookshelfType>()
    private val savedProgress = mutableMapOf<String, ReadingProgress>()
    private val savedReviewsByNovel = mutableMapOf<String, MutableList<ReviewItem>>()
    val commentsByNovel = mutableStateMapOf<String, List<CommentItem>>()

    private var guestInitialized = false

    fun initGuestData() {
        if (guestInitialized) return
        guestInitialized = true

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

        savedProgress.clear()
        savedProgress.putAll(GuestStorage.loadReadingProgress())

        // Startup snapshot above may predate Room hydration (JSON
        // fallback); re-read once Room state lands so Room, not the
        // legacy blob, is what the UI keeps.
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

    var remoteNovels by mutableStateOf<List<Novel>>(emptyList())
        private set
    var remoteTotalCount by mutableStateOf(0)
        private set
    var hasMoreRemote by mutableStateOf(true)
        private set
    var isLoadingRemote by mutableStateOf(false)
        private set
    var remoteError by mutableStateOf(false)
        private set
    private var currentRemotePage = 0
    private var lastQueryKey = ""
    private var activeRequestId = 0

    suspend fun loadRemoteNovels(
        search: String,
        genre: String,
        status: String,
        reset: Boolean = false,
        forceReload: Boolean = false
    ) {
        val key = "$search|$genre|$status"
        if (reset) {
            if (!forceReload && key == lastQueryKey && remoteNovels.isNotEmpty()) {
                isLoadingRemote = false
                return
            }
            lastQueryKey = key
            currentRemotePage = 0
            remoteNovels = emptyList()
            hasMoreRemote = true
            remoteError = false
        } else {
            if (isLoadingRemote || !hasMoreRemote) return
        }

        val myRequestId = ++activeRequestId
        isLoadingRemote = true
        remoteError = false
        try {
            val nextPage = currentRemotePage + 1
            val query = search.trim()
            val isSearch = query.isNotBlank()
            // Six replacement providers plus Syosetsu, in parallel
            // with a per-provider timeout: one slow source must not
            // stall the whole catalog.
            val pages = coroutineScope {
                val providerTasks = NovelProviders.all.map { provider ->
                    async {
                        withTimeoutOrNull(12000L) {
                            runCatching {
                                provider.fetchCatalog(nextPage, query)
                            }.getOrNull()
                        }
                    }
                }
                val syoTask = async {
                    withTimeoutOrNull(12000L) {
                        runCatching {
                            if (isSearch) {
                                if (nextPage == 1) {
                                    SyosetsuApi.searchNovels(query, limit = 8)
                                } else emptyList()
                            } else {
                                SyosetsuApi.fetchPopularNovels(
                                    page = nextPage, perPage = 20
                                )
                            }
                        }.getOrDefault(emptyList())
                    }.orEmpty()
                }
                providerTasks.map { it.await() } to syoTask.await()
            }
            if (myRequestId != activeRequestId) return
            val providerPages = pages.first.filterNotNull()
            val mergedRemote = providerPages.flatMap { it.novels } + pages.second
            if (mergedRemote.isEmpty()) {
                hasMoreRemote = false
                if (reset && !isSearch) remoteError = true
                return
            }
            val existingByNorm = remoteNovels
                .associateBy { SearchAliasHelper.normalize(it.title) }
                .toMutableMap()
            val existingLocalTitles = novels
                .map { SearchAliasHelper.normalize(it.title) }.toSet()
            for (n in mergedRemote) {
                val normKey = SearchAliasHelper.normalize(n.title)
                val matchGenre = genre == "Semua" ||
                    n.genres.any { it.equals(genre, ignoreCase = true) }
                val matchStatus = status == "Semua" ||
                    n.status.equals(status, ignoreCase = true)
                if (!matchGenre || !matchStatus) continue
                val prev = existingByNorm[normKey]
                if (prev != null) {
                    if (n.chapters > prev.chapters) {
                        existingByNorm[normKey] = applySavedState(n)
                    }
                } else if (normKey !in existingLocalTitles) {
                    existingByNorm[normKey] = applySavedState(n)
                }
            }
            remoteNovels = existingByNorm.values.toList()
            currentRemotePage = nextPage
            hasMoreRemote = providerPages.any { it.hasNext } ||
                (!isSearch && pages.second.isNotEmpty())
            remoteTotalCount = remoteNovels.size
        } finally {
            if (myRequestId == activeRequestId) {
                isLoadingRemote = false
            }
        }
    }

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflightChapterJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val loadingChapterNovels = mutableStateMapOf<String, Boolean>()
    private val loadedChapterPages = mutableMapOf<String, Int>()
    private val hasMoreChaptersMap = mutableStateMapOf<String, Boolean>()

    fun isLoadingChaptersFor(novelId: String): Boolean = loadingChapterNovels[novelId] == true
    fun hasMoreChapters(novelId: String): Boolean = hasMoreChaptersMap[novelId] == true

    /**
     * Load the chapter list (and detail metadata) for [novelId].
     * Replacement providers return detail + chapters in one fetch;
     * Syosetsu pages its chapter list. Ids from removed providers
     * resolve to nothing: saved progress for them stays stored but
     * never renders or crashes.
     */
    suspend fun loadChaptersIfNeeded(
        novelId: String,
        loadNextPage: Boolean = false
    ): Boolean {
        val target = getNovelById(novelId) ?: return false
        val provider = NovelProviders.byId(novelId)
        if (provider != null) {
            if (target.chaptersList.isNotEmpty() && !loadNextPage) return true
            if (loadNextPage) return false // detail fetch is complete
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val detail = withTimeoutOrNull(45000L) {
                        runCatching {
                            provider.fetchDetail(provider.slugOf(novelId))
                        }.getOrNull()
                    }
                    withContext(Dispatchers.Main) {
                        if (detail != null && detail.chaptersList.isNotEmpty()) {
                            hasMoreChaptersMap[novelId] = false
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    applySavedState(
                                        detail.copy(
                                            coverUrl = detail.coverUrl
                                                .ifBlank { n.coverUrl },
                                            rating = if (detail.rating > 0) {
                                                detail.rating
                                            } else n.rating
                                        )
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            reconcileOngoingShelfOnChapterUpdate(
                                novelId, detail.chapters
                            )
                            true
                        } else false
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if (novelId.startsWith("syo_")) {
            val ncode = novelId.removePrefix("syo_")
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            val currentPage = loadedChapterPages[novelId] ?: 0
            if (!loadNextPage && currentPage > 0) return true
            if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false
            val nextPage = currentPage + 1
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val (chList, hasMore) = withTimeoutOrNull(12000L) {
                        SyosetsuApi.fetchChapters(ncode, page = nextPage)
                    } ?: (emptyList<ChapterItem>() to false)
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            loadedChapterPages[novelId] = nextPage
                            hasMoreChaptersMap[novelId] = hasMore
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    val byNum = LinkedHashMap<Int, ChapterItem>()
                                    for (c in n.chaptersList) byNum[c.number] = c
                                    for (c in chList) byNum[c.number] = c
                                    for (num in 1..n.chapters) {
                                        if (!byNum.containsKey(num)) {
                                            byNum[num] = ChapterItem(
                                                num,
                                                "Chapter $num",
                                                "—",
                                                "8 min read",
                                                externalUrl =
                                                    "https://ncode.syosetu.com/$ncode/$num/"
                                            )
                                        }
                                    }
                                    n.copy(
                                        chaptersList = byNum.values
                                            .sortedBy { it.number }
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            repoScope.launch {
                                val translated = SyosetsuApi
                                    .translateChapterTitlesInBackground(
                                        ncode, nextPage, chList
                                    )
                                if (!translated.isNullOrEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        val titleUpdater: (Novel) -> Novel = { n ->
                                            if (n.id == novelId) {
                                                val byNum =
                                                    LinkedHashMap<Int, ChapterItem>()
                                                for (c in n.chaptersList) {
                                                    byNum[c.number] = c
                                                }
                                                for (c in translated) {
                                                    byNum[c.number] = c
                                                }
                                                n.copy(
                                                    chaptersList = byNum.values
                                                        .sortedBy { it.number }
                                                )
                                            } else n
                                        }
                                        novels = novels.map(titleUpdater)
                                        remoteNovels = remoteNovels.map(titleUpdater)
                                    }
                                }
                            }
                            true
                        } else false
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        // Bundled entries with a preset chapter list (Scribd) and
        // ids from removed providers land here.
        return target.chaptersList.isNotEmpty()
    }

    suspend fun loadChapterContent(
        novelId: String,
        chapter: ChapterItem,
        onPartial: ((String) -> Unit)? = null
    ): String? {
        // Downloaded text wins even for removed providers: what the
        // user already saved stays readable offline.
        DownloadManager.getDownloadedNovelChapterText(novelId, chapter.number)
            ?.let { return it }
        chapter.content?.takeIf { it.isNotBlank() }?.let { return it }
        val extUrl = chapter.externalUrl?.takeIf { it.isNotBlank() }
            ?: return null
        if (extUrl.startsWith("scribd://")) {
            val body = withTimeoutOrNull(20000L) {
                ScribdApi.fetchChapterContent(extUrl)
            }
            if (!body.isNullOrBlank()) {
                if (extUrl.startsWith("scribd://888585392/") &&
                    appSettings.autoTranslateId
                ) {
                    return AutoTranslator.translateEnToId(
                        body,
                        cacheKey = "tr_scribd_v2_${novelId}_ch_${chapter.number}"
                    )
                }
                return body
            }
            return null
        }
        // Route by exact allowlisted host, never by substring:
        // "evil.com/?x=kakuyomu.jp" must not dispatch as Kakuyomu.
        // Unknown hosts (including every removed provider) are not
        // fetched at all.
        val provider = NovelProviders.byHost(extUrl)
        val isSyosetsu = isAllowedHost(extUrl, SyosetsuApi.ALLOWED_HOSTS)
        if (provider == null && !isSyosetsu) return null
        val raw = withTimeoutOrNull(30000L) {
            runCatching {
                if (isSyosetsu) {
                    SyosetsuApi.fetchChapterContent(extUrl)
                } else {
                    provider!!.fetchContent(extUrl)
                }
            }.getOrNull()
        }
        if (raw.isNullOrBlank()) return null
        val needsTranslation = isSyosetsu || provider?.needsTranslation == true
        if (!needsTranslation || !appSettings.autoTranslateId) return raw
        return AutoTranslator.translateEnToId(
            raw,
            cacheKey = "${novelId}_ch${chapter.number}",
            onPartial = onPartial
        )
    }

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
            bio = "No bio yet",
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
        } catch (_: Exception) {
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
            bio = bio.ifBlank { userProfile.bio },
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
        savedBookshelves.clear()
        savedBookshelves.putAll(shelves)
        GuestStorage.saveBookshelves(savedBookshelves)

        val existingIds = novels.map { it.id }.toSet()
        val extraNovels = items.mapNotNull { (id, title, coverUrl) ->
            val shelf = shelves[id]
            if (id in existingIds || shelf == null) null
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
            n.copy(bookshelf = shelves[n.id])
        }
        remoteNovels = remoteNovels.map { n ->
            n.copy(bookshelf = shelves[n.id])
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
            if (id in existingIds) return@mapNotNull null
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
            bio = "No bio yet",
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

    fun normalizeGenreLabel(raw: String): String {
        val trimmed = raw.trim()
        return when (trimmed.lowercase()) {
            "bahasa indonesia", "indonesia", "english", "japanese", "korean", "chinese", "all", "semua" -> ""
            "aksi" -> "Action"
            "petualangan" -> "Adventure"
            "komedi" -> "Comedy"
            "fantasi" -> "Fantasy"
            "romantis", "romansa" -> "Romance"
            "supranatural" -> "Supernatural"
            "horor" -> "Horror"
            "misteri" -> "Mystery"
            "sejarah" -> "Historical"
            "olahraga" -> "Sports"
            "psikologis" -> "Psychological"
            "tragedi" -> "Tragedy"
            "kehidupan sekolah", "sekolah" -> "School Life"
            "seni bela diri", "bela diri" -> "Martial Arts"
            "fiksi ilmiah" -> "Sci-Fi"
            "penggalan kehidupan" -> "Slice of Life"
            "reinkarnasi" -> "Reincarnation"
            "sistem" -> "System"
            "dewasa" -> "Mature"
            "gelap" -> "Dark"
            else -> trimmed
        }
    }

    fun computeAccurateFavoriteGenres(): List<String> {
        val scores = mutableMapOf<String, Int>()
        fun addGenre(rawGenre: String, weight: Int) {
            val g = normalizeGenreLabel(rawGenre)
            if (g.isNotBlank()) {
                scores[g] = (scores[g] ?: 0) + weight
            }
        }

        (novels + remoteNovels)
            .distinctBy { it.id }
            .filter { it.bookshelf != null || it.readingProgress != null }
            .forEach { n ->
                val shelfWeight = if (n.bookshelf != null) 2 else 0
                val progressWeight = n.readingProgress?.let { 2 + (it.currentChapter / 5).coerceAtMost(6) } ?: 0
                val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
                n.genres.forEach { addGenre(it, totalWeight) }
            }

        val comicProgressById = GuestStorage.loadAllComicProgress().associateBy { it.comicId }
        val bookmarkedComics = BookshelfType.entries
            .flatMap { ComicRepository.getBookmarkedComics(it) }
            .distinctBy { it.id }
        val comicIds = (bookmarkedComics.map { it.id } + comicProgressById.keys).distinct()
        comicIds.forEach { cid ->
            val comic = ComicRepository.getComicById(cid) ?: return@forEach
            val shelfWeight = if (ComicRepository.getComicBookshelf(cid) != null) 2 else 0
            val progressWeight = comicProgressById[cid]?.let { 2 + (it.effectivePosition / 5).coerceAtMost(6) } ?: 0
            val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
            comic.genres.forEach { addGenre(it, totalWeight) }
        }

        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
            .map { it.key }
    }

    private fun refreshFavoriteGenres() {
        repoScope.launch(Dispatchers.Default) {
            val computed = computeAccurateFavoriteGenres()
            withContext(Dispatchers.Main) {
                if (computed != userProfile.favoriteGenres) {
                    userProfile = userProfile.copy(favoriteGenres = computed)
                    persistProfile()
                }
            }
        }
    }

    fun updateReadingProgress(novelId: String, chapterNumber: Int, isChapterFinished: Boolean = false) {
        val target = getNovelById(novelId) ?: return
        val clamped = chapterNumber.coerceIn(1, target.chapters.coerceAtLeast(1))
        val newProgress = ReadingProgress(
            currentChapter = clamped,
            totalChapters = target.chapters,
            lastReadText = "Terakhir dibaca baru saja",
            updatedAtMs = System.currentTimeMillis()
        )
        val isCompleted = target.status.equals("Completed", ignoreCase = true) ||
            target.status.equals("Tamat", ignoreCase = true)
        val isLastChapter = clamped >= target.chapters && !hasMoreChapters(novelId)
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
        } else {
            val updated = updater(target)
            novels = novels + updated
            remoteNovels = remoteNovels.map(updater)
        }
        SupabaseSync.pushReadingProgress(
            "novel", novelId, clamped, target.chapters,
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
        novels.find { it.id == id } ?: remoteNovels.find { it.id == id }
            ?: offlineDownloadNovels().find { it.id == id }

    /**
     * Offline-only entries for downloaded chapters whose provider
     * left the catalog (22 Dec 2026 swap): saved text stays
     * reachable in the library without reviving retired network
     * providers. Chapter bodies resolve from disk first.
     */
    fun offlineDownloadNovels(): List<Novel> {
        val known = (novels + remoteNovels).map { it.id }.toSet()
        return DownloadManager.downloadedNovelChapters.entries
            .filter { (id, chapters) -> id !in known && chapters.isNotEmpty() }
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
                    chaptersList = chapters.sorted().map { number ->
                        ChapterItem(number = number, title = "Chapter $number")
                    },
                    readingProgress = savedProgress[id],
                    bookshelf = savedBookshelves[id]
                        ?: BookshelfType.WANT_TO_READ
                )
            }
    }

    fun removeNovelProgress(novelId: String) {
        savedProgress.remove(novelId)
        GuestStorage.saveReadingProgress(savedProgress)
        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) n.copy(readingProgress = null) else n
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
        SupabaseSync.deleteReadingProgress("novel", novelId)
    }

    fun updateBookshelf(novelId: String, shelf: BookshelfType?) {
        if (shelf != null) {
            savedBookshelves[novelId] = shelf
        } else {
            savedBookshelves.remove(novelId)
            savedProgress.remove(novelId)
            GuestStorage.saveReadingProgress(savedProgress)
            SupabaseSync.deleteReadingProgress("novel", novelId)
        }
        GuestStorage.saveBookshelves(savedBookshelves)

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
        } else {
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
        getNovelById(novelId)?.let { n ->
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
            bio = bio,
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
