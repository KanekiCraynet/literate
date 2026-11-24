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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

object NovelRepository {

    // Catalog of 12 featured novels — ZERO dummy ratings, reviews, bookshelves, or reading progress.
    private val initialNovels = listOf(
        Novel(
            id = "lotm",
            title = "Lord of The Mysteries",
            coverUrl = "asset://covers/lotm.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 1432,
            genres = listOf("Drama", "Horror", "Mature", "Mystery", "Psychological", "Seinen", "Supranatural"),
            author = "Cuttlefish That Loves Diving",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2018,
            synopsis = "Di dunia era uap yang dipenuhi mesin, ritual, dan kekuatan gaib, Zhou Mingrui terbangun sebagai Klein Moretti. Pencarian jawaban membawanya menelusuri rahasia para Beyonder, organisasi tersembunyi, dan dewa-dewi kuno. Untuk bertahan hidup, ia harus mengungkap misteri di balik dunia yang kini menjadi rumahnya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Crimson", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Situation", "—", "10 min read"),
                ChapterItem(3, "Chapter 3: Melissa", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = true,
            weeklyRank = 1,
            sakuraSeriId = 1843
        ),
        Novel(
            id = "reverend",
            title = "Reverend Insanity",
            coverUrl = "asset://covers/reverend.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 1621,
            genres = listOf("Xianxia", "Dark", "Mystery", "Action", "Fantasy"),
            author = "Gu Zhen Ren",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2012,
            synopsis = "Manusia memiliki ribuan cara untuk menjadi cerdik, sedangkan Gu adalah inti sejati dari Langit dan Bumi. Fang Yuan, seorang kultivator berusia 500 tahun, menggunakan Spring Autumn Cicada untuk kembali ke masa mudanya dan mengejar keabadian tanpa terikat moralitas konvensional.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Heart of a Demon Never Has Regret", "—", "7 min read"),
                ChapterItem(2, "Chapter 2: Spring Autumn Cicada", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: Playing with a Youth", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = true,
            weeklyRank = 2
        ),
        Novel(
            id = "mechanic",
            title = "The Legendary Mechanic",
            coverUrl = "asset://covers/mechanic.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 1463,
            genres = listOf("Sci-Fi", "Action", "Reincarnation", "Comedy"),
            author = "Chocolion",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2017,
            synopsis = "Han Xiao, seorang power leveler profesional, terbangun di dalam game galaksi kesukaannya sebagai seorang NPC sebelum game tersebut resmi diluncurkan. Dengan pengetahuan masa depannya, ia membangun faksi mekanik raksasa dan bersiap menyambut kedatangan para pemain.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Germinal Organization", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Basic Assembly", "—", "7 min read"),
                ChapterItem(3, "Chapter 3: Escape from the Lab", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "magus",
            title = "Warlock of the Magus World",
            coverUrl = "asset://covers/magus.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 1200,
            genres = listOf("Sci-Fi", "Dark", "Fantasy", "Action"),
            author = "The Plagiarist",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2015,
            synopsis = "Seorang ilmuwan dari era futuristik bereinkarnasi ke dunia sihir abad pertengahan dengan A.I. Chip canggih yang menyatu di dalam jiwanya. Dingin, kalkulatif, dan pragmatis, Leylin Farlier meneliti rahasia Magi dan garis keturunan makhluk mistis demi meraih keabadian.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Leylin Farlier", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: The A.I. Chip", "—", "7 min read"),
                ChapterItem(3, "Chapter 3: Abyssal Bone Forest", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "eternal",
            title = "A Will Eternal",
            coverUrl = "asset://covers/eternal.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 1314,
            genres = listOf("Xianxia", "Comedy", "Action", "Fantasy"),
            author = "Er Gen",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2016,
            synopsis = "Satu kehendak menciptakan samudera, satu kehendak memusnahkan iblis. Bai Xiaochun, pemuda yang sangat takut mati dan terobsesi hidup abadi, menempuh jalan kultivasi penuh kekacauan kocak namun tetap menjunjung tinggi persahabatan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: I am Bai Xiaochun", "—", "7 min read"),
                ChapterItem(2, "Chapter 2: The Ovens", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: Spirit Stream Sect", "—", "8 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "orv",
            title = "Omniscient Reader's Viewpoint",
            coverUrl = "asset://covers/orv.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 552,
            genres = listOf("Action", "Fantasy", "Mystery", "Psychological"),
            author = "Sing-Shong",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Dokja adalah satu-satunya pembaca setia web novel 'Three Ways to Survive the Apocalypse' selama sepuluh tahun. Ketika dunia nyata tiba-tiba berubah menjadi skenario mematikan persis seperti isi novel tersebut, hanya Dokja yang mengetahui akhir ceritanya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Prologue — Three Ways to Survive", "—", "9 min read"),
                ChapterItem(2, "Chapter 2: Starting the Paid Service", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The First Scenario", "—", "10 min read")
            ),
            reviews = emptyList(),
            isWeeklyPopular = true,
            weeklyRank = 3,
            sakuraSeriId = 1815
        ),
        Novel(
            id = "sololeveling",
            title = "Solo Leveling",
            coverUrl = "asset://covers/sololeveling.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 270,
            genres = listOf("Action", "Fantasy", "Dark"),
            author = "Chu-Gong",
            originalLanguage = "Korean",
            releaseYear = 2016,
            synopsis = "Sung Jin-Woo dikenal sebagai Hunter Rank-E terlemah di dunia. Setelah nyaris tewas di dalam Double Dungeon rahasia, ia mendapatkan 'System' misterius yang memungkinkannya naik level tanpa batas dan membangkitkan pasukan bayangan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Weakest Hunter", "—", "7 min read"),
                ChapterItem(2, "Chapter 2: The Double Dungeon", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Player Qualification", "—", "8 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "tcf",
            title = "Trash of the Count's Family",
            coverUrl = "asset://covers/tcf.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 776,
            genres = listOf("Fantasy", "Action", "Comedy", "Adventure"),
            author = "Yoo Ryeo Han",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Rok Soo terbangun di dalam tubuh Cale Henituse, bangsawan pembuat onar dari novel 'The Birth of a Hero'. Impian Cale sangat sederhana: hidup santai sebagai orang kaya tanpa terlibat perang. Namun rencananya justru menjadikannya pahlawan terbesar kerajaan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Waking Up as Cale Henituse", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: The Indestructible Shield", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Meeting Choi Han", "—", "8 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "rtw",
            title = "Release That Witch",
            coverUrl = "asset://covers/rtw.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 1492,
            genres = listOf("Fantasy", "Sci-Fi", "Action"),
            author = "Er Mu",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2016,
            synopsis = "Chen Yan, seorang insinyur mesin modern, bereinkarnasi menjadi Pangeran Keempat Roland Wimbledon di dunia abad pertengahan tempat para penyihir diburu. Ia menyelamatkan para penyihir dan menggabungkan sihir mereka dengan teknologi industri modern.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Witch's Execution", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Anna's Green Flame", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Steam Engine Blueprint", "—", "8 min read")
            ),
            reviews = emptyList(),
            sakuraSeriId = 1149
        ),
        Novel(
            id = "tne",
            title = "The Novel's Extra",
            coverUrl = "asset://covers/tne.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 398,
            genres = listOf("Action", "Fantasy", "Mystery", "Comedy"),
            author = "Jee Gab Song",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Hajin terbangun di dalam novel yang ia tulis sendiri—bukan sebagai tokoh utama, melainkan karakter figuran tanpa nama. Ia harus bertahan hidup di Akademi Cube sembari menyadari bahwa alur ceritanya telah diubah oleh sosok misterius.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Inside My Own Novel", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Cube Academy", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The Co-Author", "—", "9 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "scog",
            title = "The Second Coming of Gluttony",
            coverUrl = "asset://covers/scog.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 549,
            genres = listOf("Action", "Fantasy", "Dark", "Psychological"),
            author = "Ro Yu-jin",
            originalLanguage = "Korean",
            releaseYear = 2017,
            synopsis = "Setelah menghancurkan hidupnya sendiri dan menyesali segalanya di ambang kematian, Seol Jihu diberi kesempatan kedua untuk mengirim perasaannya ke masa lalu. Berbekal mata sembilan warna, ia memasuki dunia Paradise untuk menebus dosanya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Last Wish", "—", "9 min read"),
                ChapterItem(2, "Chapter 2: Nine Eyes", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: Tutorial Zone", "—", "10 min read")
            ),
            reviews = emptyList(),
            sakuraSeriId = 1837
        ),
        Novel(
            id = "ri_xianni",
            title = "Renegade Immortal",
            coverUrl = "asset://covers/ri_xianni.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Tamat",
            chapters = 2088,
            genres = listOf("Xianxia", "Action", "Dark", "Fantasy"),
            author = "Er Gen",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2009,
            synopsis = "Wang Lin adalah pemuda biasa dengan bakat kultivasi pas-pasan yang menemukan manik misterius pengubah takdir. Menentang langit dan nasib, ia menapaki jalan keabadian yang sunyi, brutal, dan penuh pengorbanan demi melindungi orang-orang yang dicintainya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Leaving Home", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Heng Yue Sect", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The Heaven Defying Bead", "—", "9 min read")
            ),
            reviews = emptyList()
        )
    )

    var novels by mutableStateOf(initialNovels)
        private set

    // Saved guest state maps (mirrored with GuestStorage)
    private val savedBookshelves = mutableMapOf<String, BookshelfType>()
    private val savedProgress = mutableMapOf<String, ReadingProgress>()
    private val savedReviewsByNovel = mutableMapOf<String, MutableList<ReviewItem>>()

    private var guestInitialized = false
    private var bundledLoaded = false

    fun initGuestData() {
        if (guestInitialized) return
        guestInitialized = true

        val (prof, loggedIn, avText, avColor) = GuestStorage.loadProfile()
        userProfile = prof
        isLoggedIn = loggedIn
        avatarText = avText
        avatarColor = avColor
        notificationSettings = GuestStorage.loadNotificationSettings()
        privacySettings = GuestStorage.loadPrivacySettings()

        savedBookshelves.clear()
        savedBookshelves.putAll(GuestStorage.loadBookshelves())

        savedProgress.clear()
        savedProgress.putAll(GuestStorage.loadReadingProgress())

        savedReviewsByNovel.clear()
        val loadedReviews = GuestStorage.loadUserReviews()
        for (entry in loadedReviews) {
            savedReviewsByNovel.getOrPut(entry.novelId) { mutableListOf() }.add(entry.review)
        }
        myReviewsList = loadedReviews.map { it.novelTitle to it.review }
        myReview = loadedReviews.firstOrNull()?.review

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

    suspend fun loadBundledSakuraCatalogAsync() {
        if (bundledLoaded) return
        bundledLoaded = true
        val added = withContext(Dispatchers.IO) {
            val rawJson = LiterateCache.readAssetText("sakura_catalog.json") ?: return@withContext emptyList<Novel>()
            parseBundledSakuraJson(rawJson)
        }
        if (added.isNotEmpty()) {
            val existingTitles = novels.map { it.title.lowercase() }.toMutableSet()
            val deduped = added.filter { existingTitles.add(it.title.lowercase()) }.map { applySavedState(it) }
            if (deduped.isNotEmpty()) {
                novels = novels + deduped
            }
        }
    }

    private fun parseBundledSakuraJson(rawJson: String): List<Novel> {
        return try {
            val arr = JSONArray(rawJson)
            val added = ArrayList<Novel>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val wpId = obj.optInt("id", 0)
                if (wpId == 0) continue
                val title = obj.optString("name", "")
                    .replace("&#8217;", "’")
                    .replace("&#8216;", "‘")
                    .replace("&#038;", "&")
                    .replace("&amp;", "&")
                    .trim()
                if (title.isBlank()) continue

                val chapterCount = obj.optInt("count", 1).coerceAtLeast(1)
                val rawDesc = obj.optString("description", "").replace(Regex("<[^>]*>"), "").trim()
                val synopsis = rawDesc.ifBlank {
                    "Novel terjemahan Bahasa Indonesia dari katalog SakuraNovel dengan total $chapterCount chapter."
                }
                val lower = title.lowercase()
                val genres = mutableListOf<String>()
                if (lower.contains("hero") || lower.contains("sword") || lower.contains("knight") || lower.contains("hunter") || lower.contains("academy")) genres.add("Action")
                if (lower.contains("villain") || lower.contains("kill") || lower.contains("demon") || lower.contains("dark") || lower.contains("death")) genres.add("Dark")
                if (lower.contains("mystery") || lower.contains("secret") || lower.contains("shadow") || lower.contains("regression")) genres.add("Mystery")
                if (lower.contains("cultivat") || lower.contains("immortal") || lower.contains("martial") || lower.contains("murim")) genres.add("Xianxia")
                if (lower.contains("mech") || lower.contains("system") || lower.contains("game")) genres.add("Sci-Fi")
                if (lower.contains("flirt") || lower.contains("love") || lower.contains("heroine") || lower.contains("senior") || lower.contains("comedy")) genres.add("Comedy")
                if (genres.isEmpty() || !genres.contains("Fantasy")) genres.add(0, "Fantasy")

                val status = if (chapterCount >= 400) "Tamat" else "Ongoing"

                added.add(
                    Novel(
                        id = "sn_$wpId",
                        title = title,
                        coverUrl = "asset://covers/sn_$wpId.jpg",
                        rating = 0.0,
                        totalVotes = 0,
                        status = status,
                        chapters = chapterCount,
                        genres = genres.take(3),
                        author = "SakuraNovel",
                        originalLanguage = "Bahasa Indonesia (TL)",
                        releaseYear = 2024,
                        synopsis = synopsis,
                        chaptersList = emptyList(),
                        reviews = emptyList(),
                        sakuraSeriId = wpId
                    )
                )
            }
            added
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Live-fetched novels from SakuraNovel WordPress REST API (478+ Bahasa Indonesia novels)
    var remoteNovels by mutableStateOf<List<Novel>>(emptyList())
        private set
    var remoteTotalCount by mutableStateOf(478)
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
            val result = withTimeoutOrNull(10000L) {
                SakuraNovelApi.fetchNovels(
                    page = nextPage,
                    perPage = 20,
                    search = search.ifBlank { null }
                )
            }
            if (myRequestId != activeRequestId) return

            if (result == null) {
                hasMoreRemote = false
                remoteError = true
                return
            }

            if (result.novels.isNotEmpty()) {
                val existingTitles = (novels + remoteNovels).map { it.title.lowercase() }.toSet()
                val deduped = result.novels
                    .filter { n ->
                        val notDup = n.title.lowercase() !in existingTitles
                        val matchGenre = genre == "Semua" || n.genres.any { it.equals(genre, ignoreCase = true) }
                        val matchStatus = status == "Semua" || n.status.equals(status, ignoreCase = true)
                        notDup && matchGenre && matchStatus
                    }
                    .map { applySavedState(it) }
                remoteNovels = remoteNovels + deduped
                currentRemotePage = nextPage
                hasMoreRemote = result.hasNextPage
                if (result.totalCount > 0) {
                    remoteTotalCount = result.totalCount
                }
            } else {
                hasMoreRemote = false
                if (reset && search.isBlank()) {
                    remoteError = true
                }
            }
        } finally {
            if (myRequestId == activeRequestId) {
                isLoadingRemote = false
            }
        }
    }

    // Per-novel chapter loading state backed by non-cancelling repoScope so navigating
    // from DetailNovelScreen -> ReaderScreen awaits the in-flight request instead of cancelling/skipping it!
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflightChapterJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val loadingChapterNovels = mutableStateMapOf<String, Boolean>()
    private val loadedChapterPages = mutableMapOf<String, Int>()
    private val hasMoreChaptersMap = mutableStateMapOf<String, Boolean>()

    fun isLoadingChaptersFor(novelId: String): Boolean = loadingChapterNovels[novelId] == true
    fun hasMoreChapters(novelId: String): Boolean = hasMoreChaptersMap[novelId] == true

    suspend fun loadSakuraChaptersIfNeeded(novelId: String, loadNextPage: Boolean = false): Boolean {
        val target = getNovelById(novelId) ?: return false
        val wpId = target.sakuraSeriId ?: novelId.removePrefix("sn_").toIntOrNull() ?: return true

        // If a fetch for this novel is already in progress, await it instead of returning false!
        inflightChapterJobs[novelId]?.let { activeJob ->
            if (activeJob.isActive) {
                return activeJob.await()
            }
        }

        val currentPage = loadedChapterPages[novelId] ?: 0
        if (!loadNextPage && currentPage > 0) return true
        if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false

        val nextPage = currentPage + 1
        loadingChapterNovels[novelId] = true

        val deferred = repoScope.async {
            try {
                val result = withTimeoutOrNull(15000L) {
                    SakuraNovelApi.fetchChaptersForSeri(wpId, page = nextPage, perPage = 25)
                }
                withContext(Dispatchers.Main) {
                    if (result != null && result.chapters.isNotEmpty()) {
                        loadedChapterPages[novelId] = nextPage
                        hasMoreChaptersMap[novelId] = result.hasNextPage
                        val updater: (Novel) -> Novel = { n ->
                            if (n.id == novelId) {
                                val merged = if (nextPage == 1) {
                                    result.chapters
                                } else {
                                    val existingPostIds = n.chaptersList.mapNotNull { it.postId }.toSet()
                                    n.chaptersList + result.chapters.filter { it.postId == null || it.postId !in existingPostIds }
                                }
                                n.copy(
                                    chaptersList = merged,
                                    chapters = if (result.totalCount > 0) result.totalCount else n.chapters
                                )
                            } else n
                        }
                        novels = novels.map(updater)
                        remoteNovels = remoteNovels.map(updater)
                        true
                    } else {
                        if (loadNextPage) hasMoreChaptersMap[novelId] = false
                        false
                    }
                }
            } finally {
                withContext(Dispatchers.Main) {
                    loadingChapterNovels[novelId] = false
                }
                inflightChapterJobs.remove(novelId)
            }
        }
        inflightChapterJobs[novelId] = deferred
        return deferred.await()
    }

    suspend fun loadChapterContent(novelId: String, chapter: ChapterItem): String? {
        chapter.content?.takeIf { it.isNotBlank() }?.let { return it }
        if (chapter.postId != null) {
            val fetched = withTimeoutOrNull(15000L) {
                SakuraNovelApi.fetchChapterContent(chapter.postId)
            }
            if (!fetched.isNullOrBlank()) return fetched
        }
        return LocalNovelChapters.getChapterContent(novelId, chapter.number)
    }

    // --- Guest / User State (Starts at ZERO, persisted locally in GuestStorage) ---

    var isLoggedIn by mutableStateOf(false)
    var avatarColor by mutableStateOf(0xFF1F1E2E)
    var avatarText by mutableStateOf("G")

    var userProfile by mutableStateOf(
        UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "Data bacaanmu tersimpan otomatis di perangkat ini.",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList()
        )
    )

    var notificationSettings by mutableStateOf(NotificationSettings())
    var privacySettings by mutableStateOf(PrivacySettings())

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
    }

    fun signIn(email: String) {
        isLoggedIn = true
        if (email.isNotBlank()) {
            val derivedName = email.trim().substringBefore("@").ifBlank { userProfile.name }
            userProfile = userProfile.copy(
                name = if (userProfile.name == "Tamu (Guest)") derivedName else userProfile.name,
                username = if (userProfile.username == "@guest") "@$derivedName" else userProfile.username,
                email = email.trim()
            )
            if (avatarText == "G") {
                avatarText = userProfile.name.take(1).uppercase()
            }
        }
        persistProfile()
    }

    fun signUp(username: String, email: String) {
        isLoggedIn = true
        val cleanName = username.trim().removePrefix("@").ifBlank { userProfile.name }
        val cleanUser = username.trim().let { if (it.startsWith("@")) it else "@$it" }
        userProfile = userProfile.copy(
            name = cleanName,
            username = if (cleanUser.length > 1) cleanUser else userProfile.username,
            email = email.trim().ifBlank { userProfile.email }
        )
        avatarText = cleanName.take(1).uppercase().ifBlank { "G" }
        persistProfile()
    }

    fun signOut() {
        isLoggedIn = false
        userProfile = userProfile.copy(
            name = "Tamu (Guest)",
            username = "@guest",
            email = ""
        )
        avatarText = "G"
        persistProfile()
    }

    fun updateAvatar(label: String, colorHex: Long) {
        avatarText = label
        avatarColor = colorHex
        persistProfile()
    }

    fun updateReadingProgress(novelId: String, chapterNumber: Int) {
        val target = getNovelById(novelId) ?: return
        val clamped = chapterNumber.coerceIn(1, target.chapters.coerceAtLeast(1))
        val newProgress = ReadingProgress(
            currentChapter = clamped,
            totalChapters = target.chapters,
            lastReadText = "Terakhir dibaca baru saja"
        )
        val newShelf = if (clamped >= target.chapters) BookshelfType.READ else BookshelfType.CURRENTLY_READING

        savedProgress[novelId] = newProgress
        savedBookshelves[novelId] = newShelf
        GuestStorage.saveReadingProgress(savedProgress)
        GuestStorage.saveBookshelves(savedBookshelves)

        // Update favorite genres organically from novels the user reads
        if (target.genres.isNotEmpty()) {
            val mergedGenres = (userProfile.favoriteGenres + target.genres).distinct().take(5)
            if (mergedGenres != userProfile.favoriteGenres) {
                userProfile = userProfile.copy(favoriteGenres = mergedGenres)
                persistProfile()
            }
        }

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

    fun updateBookshelf(novelId: String, shelf: BookshelfType?) {
        if (shelf != null) {
            savedBookshelves[novelId] = shelf
        } else {
            savedBookshelves.remove(novelId)
        }
        GuestStorage.saveBookshelves(savedBookshelves)

        val inLocal = novels.any { it.id == novelId }
        if (inLocal) {
            novels = novels.map {
                if (it.id == novelId) it.copy(bookshelf = shelf) else it
            }
        } else {
            val remote = remoteNovels.find { it.id == novelId }
            if (remote != null) {
                val updated = remote.copy(bookshelf = shelf)
                novels = novels + updated
                remoteNovels = remoteNovels.map { if (it.id == novelId) updated else it }
            }
        }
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

    fun updateUserProfile(name: String, username: String, email: String, bio: String) {
        userProfile = userProfile.copy(
            name = name,
            username = username,
            email = email,
            bio = bio
        )
        persistProfile()
    }

    fun updateNotificationSettings(settings: NotificationSettings) {
        notificationSettings = settings
        GuestStorage.saveNotificationSettings(settings)
    }

    fun updatePrivacySettings(settings: PrivacySettings) {
        privacySettings = settings
        GuestStorage.savePrivacySettings(settings)
    }
}
