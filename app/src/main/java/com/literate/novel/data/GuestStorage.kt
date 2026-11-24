package com.literate.novel.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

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

/**
 * Local on-device persistence for Guest & User data using Android SharedPreferences.
 * Stores profile, bookshelves, reading progress, user reviews, settings, and reader preferences.
 */
object GuestStorage {
    private const val PREFS_NAME = "literate_guest_storage_v1"
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    // --- Profile & Account ---

    fun saveProfile(
        profile: UserProfile,
        isLoggedIn: Boolean,
        avatarText: String,
        avatarColor: Long
    ) {
        val p = prefs ?: return
        p.edit()
            .putString("profile_name", profile.name)
            .putString("profile_username", profile.username)
            .putString("profile_email", profile.email)
            .putString("profile_bio", profile.bio)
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
            bio = "Data bacaanmu tersimpan otomatis di perangkat ini.",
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
        val profile = UserProfile(
            name = p.getString("profile_name", defaultProfile.name) ?: defaultProfile.name,
            username = p.getString("profile_username", defaultProfile.username) ?: defaultProfile.username,
            email = p.getString("profile_email", "") ?: "",
            bio = p.getString("profile_bio", defaultProfile.bio) ?: defaultProfile.bio,
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = genres
        )
        return Quadruple(
            profile,
            p.getBoolean("is_logged_in", false),
            p.getString("avatar_text", "G") ?: "G",
            p.getLong("avatar_color", 0xFF1F1E2E)
        )
    }

    // --- Bookshelves (novelId -> BookshelfType.name) ---

    fun saveBookshelves(map: Map<String, BookshelfType>) {
        val p = prefs ?: return
        val obj = JSONObject()
        for ((id, shelf) in map) {
            obj.put(id, shelf.name)
        }
        p.edit().putString("bookshelves_json", obj.toString()).apply()
    }

    fun loadBookshelves(): Map<String, BookshelfType> {
        val raw = prefs?.getString("bookshelves_json", null) ?: return emptyMap()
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

    // --- Reading Progress (novelId -> ReadingProgress) ---

    fun saveReadingProgress(map: Map<String, ReadingProgress>) {
        val p = prefs ?: return
        val obj = JSONObject()
        for ((id, prog) in map) {
            obj.put(
                id,
                JSONObject().apply {
                    put("currentChapter", prog.currentChapter)
                    put("totalChapters", prog.totalChapters)
                    put("lastReadText", prog.lastReadText)
                }
            )
        }
        p.edit().putString("reading_progress_json", obj.toString()).apply()
    }

    fun loadReadingProgress(): Map<String, ReadingProgress> {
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
                    lastReadText = item.optString("lastReadText", "Terakhir dibaca")
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    // --- User Reviews ---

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

    // --- Notification & Privacy Settings ---

    fun saveNotificationSettings(s: NotificationSettings) {
        val p = prefs ?: return
        p.edit()
            .putBoolean("notif_app", s.appNotification)
            .putBoolean("notif_email", s.emailNotification)
            .putBoolean("notif_ch", s.newChapter)
            .putBoolean("notif_reply", s.reviewReply)
            .putBoolean("notif_rec", s.novelRecommendation)
            .putBoolean("notif_rem", s.readingReminder)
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

    // --- Reader Preferences ---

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
}

data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
