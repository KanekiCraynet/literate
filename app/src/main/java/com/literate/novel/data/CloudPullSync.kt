package com.literate.novel.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Cloud pull path extracted from SupabaseSync; state stays owned there. */
internal class CloudPullSync(
    private val baseUrl: String,
    private val currentUserId: () -> String,
    private val currentAccessToken: () -> String,
    private val requestJson: (
        method: String,
        url: String,
        bearer: String?,
        prefer: String?,
        body: String?
    ) -> Pair<Int, String>,
    private val recordSyncSuccess: (String) -> Unit,
    private val recordSyncHttpError: (String, Int, String) -> Unit,
    private val recordSyncException: (String, Exception) -> Unit,
    private val syncBirthDate: (String) -> Unit,
    private val downloadMediaToLocal: (String, String) -> String,
    private val collectionsSnapshot: () -> String,
    private val setCollectionsSnapshot: (String) -> Unit,
    private val progressSnapshot: () -> String,
    private val setProgressSnapshot: (String) -> Unit,
    private val progressDeleteEpoch: () -> Long,
    private val syncPauseUntil: () -> Long,
    private val lastLocalOrderEditMs: () -> Long,
    private val bumpCollectionOrderVersion: () -> Unit
) {
    private val pullPagination = PullPagination()
    private val pullFieldCaps = PullFieldCaps()

    suspend fun pullFromCloud(): Boolean {
        val uid = currentUserId()
        val token = currentAccessToken()
        if (uid.isBlank() || token.isBlank()) return false
        try {
            val (pCode, pBody) = requestJson(
                "GET",
                "$baseUrl/rest/v1/profiles?user_id=eq.$uid&select=*&limit=1",
                token, null, null
            )
            if (pCode in 200..299) {
                val arr = JSONArray(pBody)
                if (arr.length() > 0) {
                    val obj = arr.getJSONObject(0)
                    val favArr = obj.optJSONArray("favorite_genres")
                    val genres = buildList {
                        if (favArr != null) {
                            for (i in 0 until favArr.length()) {
                                val g = favArr.optString(i, "")
                                if (g.isNotBlank()) add(g)
                            }
                        }
                    }
                    val serverBirthDate = obj.optString("birth_date", "").trim()
                    if (serverBirthDate.isNotBlank() && serverBirthDate != "null") {
                        AgeGate.applyServerBirthDate(serverBirthDate, uid)
                    } else {
                        AgeGate.bindGuestToAccount(uid)?.let { syncBirthDate(it) }
                    }
                    val cloudUsername = obj.optString("username", "").trim()
                    val usernameUpdatedAtRaw = obj.optString("username_updated_at", "").trim()
                    val hasCustomUsername = usernameUpdatedAtRaw.isNotBlank() &&
                        usernameUpdatedAtRaw != "null" &&
                        cloudUsername.isNotBlank() &&
                        cloudUsername != "@guest"
                    android.util.Log.d(
                        "SupabaseSync",
                        "pullFromCloud uid=$uid user=$cloudUsername updatedAt=$usernameUpdatedAtRaw hasCustom=$hasCustomUsername"
                    )
                    val avatarUrl = obj.optString("avatar_url", "").trim().let { if (it == "null") "" else it }
                    val bannerUrl = obj.optString("banner_url", "").trim().let { if (it == "null") "" else it }
                    val localAvatarPath = downloadMediaToLocal(avatarUrl, "cloud_avatar_${uid}")
                    val localBannerPath = downloadMediaToLocal(bannerUrl, "cloud_banner_${uid}")
                    val musicObj = obj.optJSONObject("profile_music_json")
                    val cloudMusic = musicObj?.let { m ->
                        val vid = m.optString("videoId", "")
                        if (vid.isBlank()) null
                        else {
                            val startSec = m.optInt("startSeconds", 0)
                            ProfileMusicTrack(
                                videoId = vid,
                                title = m.optString("title", ""),
                                artist = m.optString("artist", ""),
                                thumbnailUrl = m.optString("thumbnailUrl", ""),
                                durationText = m.optString("durationText", "3:00"),
                                durationSeconds = m.optInt("durationSeconds", 180),
                                startSeconds = startSec,
                                provider = m.optString("provider", ""),
                                trackId = m.optString("trackId", ""),
                                previewUrl = m.optString("previewUrl", ""),
                                lyricOffsetMs = m.optLong("lyricOffsetMs", startSec * 1000L)
                            )
                        }
                    }
                    withContext(Dispatchers.Main) {
                        NovelRepository.applyCloudProfile(
                            // optString renders JSON null as
                            // the literal "null"; sanitize at
                            // the boundary (bio showed "null"
                            // on the profile screen).
                            name = obj.optString("name", "")
                                .trim()
                                .takeUnless {
                                    it.equals("null", true)
                                } ?: "",
                            username = cloudUsername
                                .takeUnless {
                                    it.equals("null", true)
                                } ?: "",
                            email = obj.optString("email", "")
                                .trim()
                                .takeUnless {
                                    it.equals("null", true)
                                } ?: "",
                            bio = cleanBio(
                                obj.optString("bio", "")
                            ),
                            favoriteGenres = genres,
                            uid = obj.optLong("uid", 80000001L),
                            cloudAvatarColor = obj.optLong("avatar_color", 0L),
                            cloudBannerColor = obj.optLong("banner_color", 0L)
                        )
                        NovelRepository.applyCloudProfileMedia(localAvatarPath, localBannerPath)
                        NovelRepository.applyCloudProfileMusic(cloudMusic)
                    }
                    pullCloudSettings(uid, token)
                    pullCloudCollectionsAndProgress(uid, token)
                    recordSyncSuccess("Tarik profil cloud")
                    return hasCustomUsername
                }
            } else {
                recordSyncHttpError("Tarik profil cloud", pCode, pBody)
            }
        } catch (e: Exception) {
            recordSyncException("Tarik profil cloud", e)
        }
        return false
    }

    suspend fun pullCloudSettings(uid: String, token: String) {
        try {
            val (sCode, sBody) = requestJson(
                "GET",
                "$baseUrl/rest/v1/user_settings?user_id=eq.$uid" +
                    "&select=app_settings_json,notification_settings_json,privacy_settings_json&limit=1",
                token, null, null
            )
            if (sCode !in 200..299) {
                recordSyncHttpError("Tarik pengaturan cloud", sCode, sBody)
                return
            }
            val arr = JSONArray(sBody)
            if (arr.length() == 0) return
            val obj = arr.getJSONObject(0)
            val appObj = obj.optJSONObject("app_settings_json")
            val notifObj = obj.optJSONObject("notification_settings_json")
            val privObj = obj.optJSONObject("privacy_settings_json")

            val rawCloudFontPath = appObj?.optString("customFontPath", "") ?: ""
            val validCloudFontPath = if (rawCloudFontPath.isNotBlank()) {
                val f = java.io.File(rawCloudFontPath)
                if (f.exists() && LiterateCache.isSafeLocalMediaFile(f)) rawCloudFontPath else ""
            } else ""
            val app = AppSettings(
                appTheme = appObj?.optString("appTheme", "AMOLED")?.ifBlank { "AMOLED" } ?: "AMOLED",
                customFontName = if (validCloudFontPath.isNotBlank()) (appObj?.optString("customFontName", "") ?: "") else "",
                customFontPath = validCloudFontPath,
                readerFontStyle = (appObj?.optString("readerFontStyle", "SANS")?.ifBlank { "SANS" } ?: "SANS").let {
                    if (it == "CUSTOM" && validCloudFontPath.isBlank()) "SANS" else it
                },
                autoNextChapterScroll = appObj?.optBoolean("autoNextChapterScroll", true) ?: true,
                fullscreenReader = appObj?.optBoolean("fullscreenReader", true) ?: true,
                keepScreenOn = appObj?.optBoolean("keepScreenOn", true) ?: true,
                autoTranslateId = appObj?.optBoolean("autoTranslateId", true) ?: true,
                autoPreloadNext = appObj?.optBoolean("autoPreloadNext", true) ?: true
            )
            val notif = NotificationSettings(
                appNotification = notifObj?.optBoolean("appNotification", true) ?: true,
                emailNotification = notifObj?.optBoolean("emailNotification", false) ?: false,
                newChapter = notifObj?.optBoolean("newChapter", true) ?: true,
                novelRecommendation = notifObj?.optBoolean("novelRecommendation", true) ?: true,
                readingReminder = notifObj?.optBoolean("readingReminder", false) ?: false,
                appUpdate = notifObj?.optBoolean("appUpdate", true) ?: true,
                quietTimeEnabled = notifObj?.optBoolean("quietTimeEnabled", false) ?: false,
                quietTimeRange = notifObj?.optString("quietTimeRange", "22:00 - 07:00")?.ifBlank { "22:00 - 07:00" } ?: "22:00 - 07:00"
            )
            val priv = PrivacySettings(
                profileVisibility = privObj?.optString("profileVisibility", "Publik")?.ifBlank { "Publik" } ?: "Publik",
                showLibrary = privObj?.optBoolean("showLibrary", true) ?: true,
                showReadingProgress = privObj?.optBoolean("showReadingProgress", true) ?: true
            )
            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudSettings(app, notif, priv)
            }
            recordSyncSuccess("Tarik pengaturan cloud")
        } catch (e: Exception) {
            recordSyncException("Tarik pengaturan cloud", e)
        }
    }

    suspend fun syncCollectionsFromCloudInternal(
        uid: String,
        token: String,
        forceApply: Boolean = false
    ): Pair<List<ComicItem>, Boolean> {
        val comicItems = mutableListOf<ComicItem>()
        try {
            // Keyset-paged pull (see PullPagination): only the
            // columns read below; display order is restored after.
            var pageError: Pair<Int, String>? = null
            val fetched = pullPagination.collect(
                idOf = { row -> row?.optLong("id", -1L) ?: -1L }
            ) { afterId, limit ->
                val (code, body) = requestJson(
                    "GET",
                    "$baseUrl/rest/v1/collections?user_id=eq.$uid" +
                        "&select=id,item_type,item_id,title,cover_url,sort_order,bookshelf,updated_at" +
                        "&order=id.asc&limit=$limit" +
                        (afterId?.let { "&id=gt.$it" } ?: ""),
                    token, null, null
                )
                if (code !in 200..299) {
                    pageError = code to body
                    null
                } else {
                    val arr = JSONArray(body)
                    // Keep nulls: page size must reflect the server
                    // row count, not the parseable subset.
                    (0 until arr.length()).map { arr.optJSONObject(it) }
                }
            }
            if (fetched == null) {
                val error = pageError
                if (error != null) {
                    recordSyncHttpError("Tarik koleksi cloud", error.first, error.second)
                } else {
                    recordSyncException(
                        "Tarik koleksi cloud",
                        IllegalStateException(
                            "Koleksi cloud melebihi batas ${pullPagination.MAX_ROWS} baris"
                        )
                    )
                }
                return comicItems to false
            }

            // Restore display order (was the server order before
            // keyset paging): sort_order, then newest first.
            val rows = fetched.sortedWith(
                compareBy<JSONObject?> { it?.optInt("sort_order", 0) ?: 0 }
                    .thenByDescending {
                        parseCloudTimestampMs(it?.optString("updated_at", "") ?: "")
                    }
                    .thenBy { it?.optLong("id", 0L) ?: 0L }
            )

            val novelItems = mutableListOf<Triple<String, String, String>>()
            val novelShelves = mutableMapOf<String, BookshelfType>()
            val comicShelves = mutableMapOf<String, BookshelfType>()
            val orderedKeys = mutableListOf<String>()
            val snapshotBuilder = StringBuilder()

            for ((i, row) in rows.withIndex()) {
                val obj = row ?: continue
                val itemType = obj.optString("item_type", "")
                val itemId = pullFieldCaps.itemIdOrNull(
                    obj.optString("item_id", "")
                ) ?: continue
                val title = pullFieldCaps.title(
                    obj.optString("title", "")
                )
                val coverUrl = pullFieldCaps.coverUrl(
                    obj.optString("cover_url", "")
                )
                val sortOrder = obj.optInt("sort_order", i)
                val shelfStr = obj.optString("bookshelf", "").trim()
                val shelf = BookshelfType.entries.find { it.name == shelfStr }
                if (shelf == null) continue

                snapshotBuilder.append(itemType).append('|')
                    .append(itemId).append('|')
                    .append(shelf.name).append('|')
                    .append(sortOrder).append(';')

                if (itemType == "novel") {
                    novelItems.add(Triple(itemId, title, coverUrl))
                    novelShelves[itemId] = shelf
                    orderedKeys.add("n_$itemId")
                } else if (itemType == "comic") {
                    comicItems.add(
                        ComicItem(
                            id = itemId,
                            title = title.ifBlank { itemId },
                            type = ComicType.MANGA,
                            path = "",
                            coverUrl = coverUrl,
                            status = "Ongoing",
                            genres = emptyList(),
                            estimatedChapters = 0
                        )
                    )
                    comicShelves[itemId] = shelf
                    orderedKeys.add("c_$itemId")
                }
            }

            val snapshot = snapshotBuilder.toString()
            if (!forceApply && snapshot == collectionsSnapshot()) {
                recordSyncSuccess("Tarik koleksi cloud")
                return comicItems to true
            }
            setCollectionsSnapshot(snapshot)

            val now = System.currentTimeMillis()
            val skipOrderOverwrite = !forceApply && (now - lastLocalOrderEditMs() < 15_000L || now < syncPauseUntil())
            if (!skipOrderOverwrite) {
                val localOrder = GuestStorage.loadCollectionOrder()
                val mergedOrder = if (localOrder.isNotEmpty() && orderedKeys.size < localOrder.size) {
                    (orderedKeys + localOrder.filter { it !in orderedKeys }).distinct()
                } else {
                    orderedKeys
                }
                GuestStorage.saveCollectionOrder(mergedOrder)
                GuestStorage.saveSavedOrder(mergedOrder)
            }

            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudCollections(novelItems, novelShelves)
                ComicRepository.applyCloudCollections(comicItems, comicShelves)
                bumpCollectionOrderVersion()
            }
            recordSyncSuccess("Tarik koleksi cloud")
            return comicItems to true
        } catch (e: Exception) {
            recordSyncException("Tarik koleksi cloud", e)
        }
        return comicItems to false
    }

    suspend fun pullCloudCollectionsAndProgress(
        uid: String,
        token: String,
        forceApplyCollections: Boolean = true
    ): Boolean {
        var collectionsOk = false
        try {
            val (comicItems, ok) =
                syncCollectionsFromCloudInternal(uid, token, forceApply = forceApplyCollections)
            collectionsOk = ok

            val pullEpoch = progressDeleteEpoch()
            // Keyset-paged pull (see PullPagination).
            var pageError: Pair<Int, String>? = null
            val rows = pullPagination.collect(
                idOf = { row -> row?.optLong("id", -1L) ?: -1L }
            ) { afterId, limit ->
                val (code, body) = requestJson(
                    "GET",
                    "$baseUrl/rest/v1/reading_progress?user_id=eq.$uid" +
                        "&select=id,item_type,item_id,current_chapter,total_chapters,last_read_at,updated_at" +
                        "&order=id.asc&limit=$limit" +
                        (afterId?.let { "&id=gt.$it" } ?: ""),
                    token, null, null
                )
                if (code !in 200..299) {
                    pageError = code to body
                    null
                } else {
                    val arr = JSONArray(body)
                    // Keep nulls: page size must reflect the server
                    // row count, not the parseable subset.
                    (0 until arr.length()).map { arr.optJSONObject(it) }
                }
            }
            if (rows == null) {
                val error = pageError
                if (error != null) {
                    recordSyncHttpError("Tarik progres cloud", error.first, error.second)
                } else {
                    recordSyncException(
                        "Tarik progres cloud",
                        IllegalStateException(
                            "Progres cloud melebihi batas ${pullPagination.MAX_ROWS} baris"
                        )
                    )
                }
                return false
            }

            val novelProgress = mutableMapOf<String, ReadingProgress>()
            val comicProgress = mutableListOf<GuestStorage.ComicProgressEntry>()
            val progSnap = StringBuilder()

            for (row in rows) {
                val obj = row ?: continue
                val itemType = obj.optString("item_type", "")
                val itemId = pullFieldCaps.itemIdOrNull(
                    obj.optString("item_id", "")
                ) ?: continue
                val curCh = obj.optInt("current_chapter", 1).coerceAtLeast(1)
                val totCh = obj.optInt("total_chapters", 1).coerceAtLeast(curCh)
                // Client version stamp (last_read_at, written by
                // pushReadingProgress); legacy rows only carry the
                // server updated_at. Stamping entries with now()
                // here made every pull look newer than any local
                // write, which is how progress was lost wholesale.
                val cloudUpdatedAtMs = cloudProgressStampMs(
                    parseCloudTimestampMs(obj.optString("last_read_at", "")),
                    parseCloudTimestampMs(obj.optString("updated_at", ""))
                )

                progSnap.append(itemType).append('|').append(itemId)
                    .append('|').append(curCh).append('|').append(totCh)
                    .append('|').append(cloudUpdatedAtMs).append(';')

                if (itemType == "novel") {
                    novelProgress[itemId] = ReadingProgress(
                        currentChapter = curCh,
                        totalChapters = totCh,
                        lastReadText = "Chapter $curCh/$totCh",
                        updatedAtMs = cloudUpdatedAtMs
                    )
                } else if (itemType == "comic") {
                    val matchedComic = comicItems.find { it.id == itemId }
                    comicProgress.add(
                        GuestStorage.ComicProgressEntry(
                            comicId = itemId,
                            title = matchedComic?.title ?: itemId,
                            coverUrl = matchedComic?.coverUrl ?: "",
                            // Cloud current_chapter is positional for
                            // comics; identity is restored locally,
                            // never stored as the position.
                            currentChapter = 0,
                            currentPosition = curCh,
                            identityResolved = false,
                            totalChapters = totCh,
                            path = matchedComic?.path ?: "",
                            updatedAt = cloudUpdatedAtMs
                        )
                    )
                }
            }

            if (!shouldApplyProgressPull(pullEpoch, progressDeleteEpoch())) {
                // A delete landed while this GET was in flight; the
                // response still carries the deleted row. Discard
                // it without caching the snapshot: the next poll
                // re-pulls the post-delete state.
                recordSyncSuccess("Tarik progres cloud")
                return collectionsOk
            }
            val snapStr = progSnap.toString()
            if (!forceApplyCollections && snapStr == progressSnapshot()) {
                recordSyncSuccess("Tarik progres cloud")
                return collectionsOk
            }
            setProgressSnapshot(snapStr)

            withContext(Dispatchers.Main) {
                NovelRepository.applyCloudReadingProgress(novelProgress)
                ComicRepository.applyCloudReadingProgress(comicProgress)
                bumpCollectionOrderVersion()
            }
            recordSyncSuccess("Tarik progres cloud")
            return collectionsOk
        } catch (e: Exception) {
            recordSyncException("Tarik progres cloud", e)
        }
        return false
    }

}
