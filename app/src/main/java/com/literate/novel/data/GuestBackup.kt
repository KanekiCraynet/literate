package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * User-owned backup/restore of local (guest) data as one JSON
 * file the user picks through SAF (CreateDocument on export,
 * OpenDocument on import; see BackupSection in ProfilSections).
 *
 * Covered: profile fields, novel/comic shelves, novel/comic
 * reading progress, bookmarked comic metas, collection order,
 * reader/app/notification/privacy settings, and profile music.
 *
 * Deliberately NOT covered:
 * - Session tokens / login state. A backup file must never be a
 *   credential, and restoring one must not fake a signed-in
 *   account: import keeps this device's login state, uid, and
 *   username-change stamp, and only restores profile fields.
 * - Downloads and chapter content (large, re-downloadable).
 * - Device-local file paths (avatar/banner images, custom font):
 *   they do not exist on another device.
 * - Reviews/comments and per-novel word replacements: no
 *   enumeration API exists for the latter, and both are tied to
 *   the account/cloud sync when signed in.
 *
 * The file contains personal data (name, email, library) in
 * plain JSON; the UI says so before export.
 */
object GuestBackup {

    const val FORMAT = "literate-guest-backup"
    const val VERSION = 1
    const val MIME_TYPE = "application/json"

    /** Import caps: a backup is a library, not an unbounded blob.
     * Over-limit input is rejected whole, never truncated into a
     * partial restore that silently drops the tail of a library. */
    private const val MAX_ENTRIES = 5000
    private const val MAX_STRING = 2000
    private const val MAX_RAW_CHARS = 16_000_000

    data class Summary(
        val novelShelves: Int,
        val comicShelves: Int,
        val novelProgress: Int,
        val comicProgress: Int
    ) {
        fun describe(): String =
            "$novelShelves novel & $comicShelves komik di rak, " +
                "$novelProgress progres novel & $comicProgress progres komik"
    }

    internal data class Snapshot(
        val profile: UserProfile,
        val avatarText: String,
        val avatarColor: Long,
        val bannerColor: Long,
        val novelShelves: Map<String, BookshelfType>,
        val comicShelves: Map<String, BookshelfType>,
        val novelProgress: Map<String, ReadingProgress>,
        val comicProgress: List<GuestStorage.ComicProgressEntry>,
        val comicMetas: List<ComicItem>,
        val readerPrefs: ReaderPrefs,
        val appSettings: AppSettings,
        val notificationSettings: NotificationSettings,
        val privacySettings: PrivacySettings,
        val savedOrder: List<String>,
        val collectionOrder: List<String>,
        val profileMusic: ProfileMusicTrack?,
        val savedMusicTracks: List<ProfileMusicTrack>
    )

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = java.text.SimpleDateFormat(
            "yyyyMMdd-HHmm", java.util.Locale.US
        ).format(java.util.Date(nowMs))
        return "literate-backup-$stamp.json"
    }

    /** Serialize the current local data. */
    fun exportJson(nowMs: Long = System.currentTimeMillis()): String {
        val (profile, _, avatarText, avatarColor) = GuestStorage.loadProfile()
        val snapshot = Snapshot(
            profile = profile,
            avatarText = avatarText,
            avatarColor = avatarColor,
            bannerColor = GuestStorage.loadProfileBannerColor(),
            novelShelves = GuestStorage.loadBookshelves(),
            comicShelves = GuestStorage.loadComicBookshelves(),
            novelProgress = GuestStorage.loadReadingProgress(),
            comicProgress = GuestStorage.loadAllComicProgress(),
            comicMetas = GuestStorage.loadBookmarkedComicMetas(),
            readerPrefs = GuestStorage.loadReaderPrefs(),
            appSettings = GuestStorage.loadAppSettings(),
            notificationSettings = GuestStorage.loadNotificationSettings(),
            privacySettings = GuestStorage.loadPrivacySettings(),
            savedOrder = GuestStorage.loadSavedOrder(),
            collectionOrder = GuestStorage.loadCollectionOrder(),
            profileMusic = GuestStorage.loadProfileMusic(),
            savedMusicTracks = GuestStorage.loadSavedMusicTracks()
        )
        return encode(snapshot, nowMs)
    }

    /**
     * Parse, validate, then apply a backup. Nothing is written
     * unless the whole file parses as a supported backup, so a
     * wrong/corrupt file cannot half-restore over current data.
     */
    fun importJson(raw: String): Result<Summary> = runCatching {
        val snapshot = decode(raw)
        apply(snapshot)
        Summary(
            novelShelves = snapshot.novelShelves.size,
            comicShelves = snapshot.comicShelves.size,
            novelProgress = snapshot.novelProgress.size,
            comicProgress = snapshot.comicProgress.size
        )
    }

    private fun apply(snapshot: Snapshot) {
        val (currentProfile, isLoggedIn, _, _) = GuestStorage.loadProfile()
        // Keep this device's identity/session facts; restore only
        // the editable profile fields from the file.
        GuestStorage.saveProfile(
            profile = snapshot.profile.copy(
                uid = currentProfile.uid,
                usernameUpdatedAtMs = currentProfile.usernameUpdatedAtMs
            ),
            isLoggedIn = isLoggedIn,
            avatarText = snapshot.avatarText,
            avatarColor = snapshot.avatarColor
        )
        GuestStorage.saveProfileBannerColor(snapshot.bannerColor)
        GuestStorage.saveBookshelves(snapshot.novelShelves, durable = true)
        GuestStorage.saveComicBookshelves(snapshot.comicShelves, durable = true)
        GuestStorage.saveReadingProgress(snapshot.novelProgress, durable = true)
        GuestStorage.replaceAllComicProgress(snapshot.comicProgress)
        GuestStorage.saveBookmarkedComicMetas(snapshot.comicMetas)
        GuestStorage.saveReaderPrefs(snapshot.readerPrefs)
        // Custom font path is device-local; keep this device's.
        val currentApp = GuestStorage.loadAppSettings()
        GuestStorage.saveAppSettings(
            snapshot.appSettings.copy(
                customFontName = currentApp.customFontName,
                customFontPath = currentApp.customFontPath
            )
        )
        GuestStorage.saveNotificationSettings(snapshot.notificationSettings)
        GuestStorage.savePrivacySettings(snapshot.privacySettings)
        GuestStorage.saveSavedOrder(snapshot.savedOrder)
        GuestStorage.saveCollectionOrder(snapshot.collectionOrder)
        GuestStorage.saveProfileMusic(snapshot.profileMusic)
        GuestStorage.saveSavedMusicTracks(snapshot.savedMusicTracks)
        // Restored adult titles keep their gate signal on this
        // device even before any catalog row re-states it.
        AgeGate.rememberAdultItems(
            snapshot.comicMetas.filter { it.isAdult }.map { it.id } +
                (snapshot.novelShelves.keys +
                    snapshot.comicShelves.keys)
                    .filter { AgeGate.isAdultItem(it) }
        )
        // In-memory repositories read GuestStorage once at startup;
        // refresh them so the restore is visible without a restart.
        NovelRepository.reloadGuestData()
        ComicRepository.reloadGuestShelves()
    }

    internal fun encode(snapshot: Snapshot, exportedAtMs: Long): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        root.put("exportedAtMs", exportedAtMs)
        root.put("profile", JSONObject().apply {
            put("name", snapshot.profile.name)
            put("username", snapshot.profile.username)
            put("email", snapshot.profile.email)
            put("bio", snapshot.profile.bio)
            put("favoriteGenres", JSONArray(snapshot.profile.favoriteGenres))
            put("avatarText", snapshot.avatarText)
            put("avatarColor", snapshot.avatarColor)
            put("bannerColor", snapshot.bannerColor)
        })
        root.put("novelShelves", shelfJson(snapshot.novelShelves))
        root.put("comicShelves", shelfJson(snapshot.comicShelves))
        root.put("novelProgress", JSONObject().apply {
            snapshot.novelProgress.forEach { (id, p) ->
                put(id, JSONObject().apply {
                    put("currentChapter", p.currentChapter)
                    put("totalChapters", p.totalChapters)
                    put("lastReadText", p.lastReadText)
                    put("updatedAtMs", p.updatedAtMs)
                })
            }
        })
        root.put("comicProgress", JSONArray().apply {
            snapshot.comicProgress.forEach { e ->
                put(JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                })
            }
        })
        root.put("comicMetas", JSONArray().apply {
            snapshot.comicMetas.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("title", c.title)
                    put("type", c.type.name)
                    put("path", c.path)
                    put("coverUrl", c.coverUrl)
                    put("status", c.status)
                    put("genres", JSONArray(c.genres))
                    put("estimatedChapters", c.estimatedChapters)
                    put("isAdult", c.isAdult)
                    put("author", c.author)
                })
            }
        })
        root.put("readerPrefs", JSONObject().apply {
            put("themeName", snapshot.readerPrefs.themeName)
            put("fontSizeSp", snapshot.readerPrefs.fontSizeSp)
            put("lineHeightMultiplier", snapshot.readerPrefs.lineHeightMultiplier.toDouble())
            put("useSerifFont", snapshot.readerPrefs.useSerifFont)
        })
        root.put("appSettings", JSONObject().apply {
            put("appTheme", snapshot.appSettings.appTheme)
            put("readerFontStyle", snapshot.appSettings.readerFontStyle)
            put("autoNextChapterScroll", snapshot.appSettings.autoNextChapterScroll)
            put("fullscreenReader", snapshot.appSettings.fullscreenReader)
            put("keepScreenOn", snapshot.appSettings.keepScreenOn)
            put("autoTranslateId", snapshot.appSettings.autoTranslateId)
            put("autoPreloadNext", snapshot.appSettings.autoPreloadNext)
        })
        root.put("notificationSettings", JSONObject().apply {
            val n = snapshot.notificationSettings
            put("appNotification", n.appNotification)
            put("emailNotification", n.emailNotification)
            put("newChapter", n.newChapter)
            put("reviewReply", n.reviewReply)
            put("novelRecommendation", n.novelRecommendation)
            put("readingReminder", n.readingReminder)
            put("appUpdate", n.appUpdate)
            put("quietTimeEnabled", n.quietTimeEnabled)
            put("quietTimeRange", n.quietTimeRange)
        })
        root.put("privacySettings", JSONObject().apply {
            val p = snapshot.privacySettings
            put("profileVisibility", p.profileVisibility)
            put("showLibrary", p.showLibrary)
            put("showReadingProgress", p.showReadingProgress)
            put("showRatingAndReview", p.showRatingAndReview)
        })
        root.put("savedOrder", JSONArray(snapshot.savedOrder))
        root.put("collectionOrder", JSONArray(snapshot.collectionOrder))
        snapshot.profileMusic?.let { root.put("profileMusic", trackJson(it)) }
        root.put("savedMusicTracks", JSONArray().apply {
            snapshot.savedMusicTracks.forEach { put(trackJson(it)) }
        })
        return root.toString(2)
    }

    internal fun decode(raw: String): Snapshot {
        if (raw.length > MAX_RAW_CHARS) malformed()
        val root = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw IllegalArgumentException(
                "File bukan backup Literate yang valid."
            )
        }
        if (root.opt("format") != FORMAT) {
            throw IllegalArgumentException(
                "File bukan backup Literate yang valid."
            )
        }
        val version = (root.opt("version") as? Number)?.toInt()
            ?: malformed()
        if (version !in 1..VERSION) {
            throw IllegalArgumentException(
                "Versi backup ($version) belum didukung aplikasi ini."
            )
        }
        // Every section encode() writes must be present with
        // the right shape. Defaulting a missing/wrong-typed
        // section to empty turned a malformed file into a
        // restore that wiped that part of the library.
        val profileObj = root.reqObj("profile")
        val profile = UserProfile(
            name = profileObj.str("name").ifBlank { "Tamu (Guest)" },
            username = profileObj.str("username").ifBlank { "@guest" },
            email = profileObj.str("email"),
            bio = profileObj.str("bio"),
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = profileObj.reqArr("favoriteGenres")
                .stringList()
        )
        val readerObj = root.reqObj("readerPrefs")
        val appObj = root.reqObj("appSettings")
        val notifObj = root.reqObj("notificationSettings")
        val privacyObj = root.reqObj("privacySettings")
        val defaultNotif = NotificationSettings()
        val defaultPrivacy = PrivacySettings()
        return Snapshot(
            profile = profile,
            avatarText = profileObj.str("avatarText").ifBlank { "G" },
            avatarColor = profileObj.reqLong("avatarColor", 0xFF1F1E2E),
            bannerColor = profileObj.reqLong("bannerColor", 0xFF2B2D31L),
            novelShelves = shelfMap(root.reqObj("novelShelves")),
            comicShelves = shelfMap(root.reqObj("comicShelves")),
            novelProgress = progressMap(root.reqObj("novelProgress")),
            comicProgress = comicProgressList(root.reqArr("comicProgress")),
            comicMetas = comicMetaList(root.reqArr("comicMetas")),
            readerPrefs = ReaderPrefs(
                themeName = readerObj.str("themeName").ifBlank { "DARK" },
                fontSizeSp = readerObj.reqInt("fontSizeSp", 16).coerceIn(10, 32),
                lineHeightMultiplier = readerObj
                    .reqDouble("lineHeightMultiplier", 1.7).toFloat()
                    .coerceIn(1.0f, 2.5f),
                useSerifFont = readerObj.reqBool("useSerifFont", true)
            ),
            appSettings = AppSettings(
                appTheme = appObj.str("appTheme").ifBlank { "AMOLED" },
                readerFontStyle = appObj.str("readerFontStyle").ifBlank { "SANS" },
                autoNextChapterScroll = appObj.reqBool("autoNextChapterScroll", true),
                fullscreenReader = appObj.reqBool("fullscreenReader", true),
                keepScreenOn = appObj.reqBool("keepScreenOn", true),
                autoTranslateId = appObj.reqBool("autoTranslateId", true),
                autoPreloadNext = appObj.reqBool("autoPreloadNext", true)
            ),
            notificationSettings = NotificationSettings(
                appNotification = notifObj.reqBool(
                    "appNotification", defaultNotif.appNotification
                ),
                emailNotification = notifObj.reqBool(
                    "emailNotification", defaultNotif.emailNotification
                ),
                newChapter = notifObj.reqBool("newChapter", defaultNotif.newChapter),
                reviewReply = notifObj.reqBool("reviewReply", defaultNotif.reviewReply),
                novelRecommendation = notifObj.reqBool(
                    "novelRecommendation", defaultNotif.novelRecommendation
                ),
                readingReminder = notifObj.reqBool(
                    "readingReminder", defaultNotif.readingReminder
                ),
                appUpdate = notifObj.reqBool("appUpdate", defaultNotif.appUpdate),
                quietTimeEnabled = notifObj.reqBool(
                    "quietTimeEnabled", defaultNotif.quietTimeEnabled
                ),
                quietTimeRange = notifObj.str("quietTimeRange")
                    .ifBlank { defaultNotif.quietTimeRange }
            ),
            privacySettings = PrivacySettings(
                profileVisibility = privacyObj.str("profileVisibility")
                    .ifBlank { defaultPrivacy.profileVisibility },
                showLibrary = privacyObj.reqBool(
                    "showLibrary", defaultPrivacy.showLibrary
                ),
                showReadingProgress = privacyObj.reqBool(
                    "showReadingProgress", defaultPrivacy.showReadingProgress
                ),
                showRatingAndReview = privacyObj.reqBool(
                    "showRatingAndReview", defaultPrivacy.showRatingAndReview
                )
            ),
            savedOrder = root.reqArr("savedOrder").stringList(),
            collectionOrder = root.reqArr("collectionOrder").stringList(),
            profileMusic = if (root.has("profileMusic") &&
                !root.isNull("profileMusic")
            ) {
                trackOf(root.reqObj("profileMusic"))
            } else null,
            savedMusicTracks = root.reqArr("savedMusicTracks")
                .also { if (it.length() > MAX_ENTRIES) malformed() }
                .let { arr ->
                    (0 until arr.length()).map { i ->
                        trackOf(arr.optJSONObject(i) ?: malformed())
                    }
                }
        )
    }

    private fun shelfJson(map: Map<String, BookshelfType>): JSONObject =
        JSONObject().apply { map.forEach { (id, shelf) -> put(id, shelf.name) } }

    private fun shelfMap(obj: JSONObject): Map<String, BookshelfType> {
        if (obj.length() > MAX_ENTRIES) malformed()
        val out = mutableMapOf<String, BookshelfType>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            if (id.isBlank() || id.length > MAX_STRING) malformed()
            val shelf = BookshelfType.entries
                .firstOrNull { it.name == obj.opt(id) }
                ?: malformed()
            out[id] = shelf
        }
        return out
    }

    private fun progressMap(obj: JSONObject): Map<String, ReadingProgress> {
        if (obj.length() > MAX_ENTRIES) malformed()
        val out = mutableMapOf<String, ReadingProgress>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            if (id.isBlank() || id.length > MAX_STRING) malformed()
            val p = obj.optJSONObject(id) ?: malformed()
            out[id] = ReadingProgress(
                currentChapter = p.reqInt("currentChapter", 0)
                    .coerceAtLeast(0),
                totalChapters = p.reqInt("totalChapters", 0)
                    .coerceAtLeast(0),
                lastReadText = p.str("lastReadText"),
                updatedAtMs = p.reqLong("updatedAtMs", 0L)
                    .coerceAtLeast(0L)
            )
        }
        return out
    }

    private fun comicProgressList(
        arr: JSONArray
    ): List<GuestStorage.ComicProgressEntry> {
        if (arr.length() > MAX_ENTRIES) malformed()
        return (0 until arr.length()).map { i ->
            val e = arr.optJSONObject(i) ?: malformed()
            val comicId = e.str("comicId")
            if (comicId.isBlank()) malformed()
            GuestStorage.ComicProgressEntry(
                comicId = comicId,
                title = e.str("title"),
                coverUrl = e.str("coverUrl"),
                currentChapter = e.reqInt("currentChapter", 0)
                    .coerceAtLeast(0),
                totalChapters = e.reqInt("totalChapters", 0)
                    .coerceAtLeast(0),
                path = e.str("path"),
                updatedAt = e.reqLong("updatedAt", 0L)
                    .coerceAtLeast(0L),
                currentPosition = e.reqInt("currentPosition", 0)
                    .coerceAtLeast(0),
                identityResolved = e.reqBool("identityResolved", true)
            )
        }
    }

    private fun comicMetaList(arr: JSONArray): List<ComicItem> {
        if (arr.length() > MAX_ENTRIES) malformed()
        return (0 until arr.length()).map { i ->
            val c = arr.optJSONObject(i) ?: malformed()
            val id = c.str("id")
            if (id.isBlank()) malformed()
            val genres = c.reqArr("genres").stringList()
            ComicItem(
                id = id,
                title = c.str("title"),
                type = ComicType.entries
                    .firstOrNull { it.name == c.opt("type") }
                    ?: malformed(),
                path = c.str("path"),
                coverUrl = c.str("coverUrl"),
                status = c.str("status").ifBlank { "Unknown" },
                genres = genres,
                estimatedChapters = c.reqInt("estimatedChapters", 0)
                    .coerceAtLeast(0),
                // A file that omits or clears the flag must not
                // ungate an adult source/genre on restore.
                isAdult = c.reqBool("isAdult", false) ||
                    AgeGate.isAdultItem(id) ||
                    hasAdultGenre(genres),
                author = c.str("author")
            )
        }
    }

    private fun trackJson(t: ProfileMusicTrack): JSONObject = JSONObject().apply {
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
    }

    private fun trackOf(obj: JSONObject): ProfileMusicTrack {
        val videoId = obj.str("videoId")
        if (videoId.isBlank()) malformed()
        return ProfileMusicTrack(
            videoId = videoId,
            title = obj.str("title"),
            artist = obj.str("artist"),
            thumbnailUrl = obj.str("thumbnailUrl"),
            durationText = obj.str("durationText").ifBlank { "3:00" },
            durationSeconds = obj.reqInt("durationSeconds", 180)
                .coerceAtLeast(0),
            startSeconds = obj.reqInt("startSeconds", 0)
                .coerceAtLeast(0),
            provider = obj.str("provider"),
            trackId = obj.str("trackId"),
            previewUrl = obj.str("previewUrl"),
            lyricOffsetMs = obj.reqLong("lyricOffsetMs", 0L)
                .coerceAtLeast(0L)
        )
    }

    private fun malformed(): Nothing =
        throw IllegalArgumentException(
            "File bukan backup Literate yang valid."
        )

    private fun JSONObject.reqObj(key: String): JSONObject =
        optJSONObject(key) ?: malformed()

    private fun JSONObject.reqArr(key: String): JSONArray =
        optJSONArray(key) ?: malformed()

    /** Absent reads as blank; present-but-wrong-typed or
     * over-limit rejects the whole file instead of truncating. */
    private fun JSONObject.str(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val value = opt(key) as? String ?: malformed()
        if (value.length > MAX_STRING) malformed()
        return value
    }

    private fun JSONObject.reqBool(key: String, default: Boolean): Boolean {
        if (!has(key) || isNull(key)) return default
        return opt(key) as? Boolean ?: malformed()
    }

    private fun JSONObject.reqInt(key: String, default: Int): Int {
        if (!has(key) || isNull(key)) return default
        return (opt(key) as? Number)?.toInt() ?: malformed()
    }

    private fun JSONObject.reqLong(key: String, default: Long): Long {
        if (!has(key) || isNull(key)) return default
        return (opt(key) as? Number)?.toLong() ?: malformed()
    }

    private fun JSONObject.reqDouble(
        key: String,
        default: Double
    ): Double {
        if (!has(key) || isNull(key)) return default
        return (opt(key) as? Number)?.toDouble() ?: malformed()
    }

    private fun JSONArray.stringList(): List<String> {
        if (length() > MAX_ENTRIES) malformed()
        return (0 until length()).map { i ->
            val value = opt(i) as? String ?: malformed()
            if (value.length > MAX_STRING) malformed()
            value
        }.filter { it.isNotBlank() }
    }
}
