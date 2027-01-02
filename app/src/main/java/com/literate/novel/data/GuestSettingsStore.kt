package com.literate.novel.data

import android.content.SharedPreferences
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Notification/privacy/reader/app settings and reader scroll
 * positions, extracted from GuestStorage (1785 LOC god object,
 * review 23 Dec 2026). Owns no state of its own: it reads the
 * SharedPreferences GuestStorage initialized, through the provider
 * so init order stays exactly as before. Prefs keys are unchanged.
 */
class GuestSettingsStore(
    private val prefsProvider: () -> SharedPreferences?
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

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
            // Serif is the new-reader default only when no font
            // choice was ever saved. A restored MONO/SANS app setting
            // is a saved choice: defaulting serif here made
            // ReaderScreen pick Serif before checking MONO
            // (PR #152 review).
            useSerifFont = if (p.contains("reader_serif")) {
                p.getBoolean("reader_serif", true)
            } else {
                p.getString("app_reader_font_style", null)
                    .let { it != "MONO" && it != "SANS" }
            }
        )
    }

    fun saveAppSettings(s: AppSettings) {
        val p = prefs ?: return
        // Custom font is device-local: a blank name/path means
        // "not carried by this writer" (cloud pull from another
        // device, backup restore), never an intentional clear
        // (no UI clears it), so keep this device's font instead
        // of overwriting it with blanks.
        val fontName = s.customFontName.ifBlank {
            p.getString("app_custom_font_name", "") ?: ""
        }
        val fontPath = s.customFontPath.ifBlank {
            p.getString("app_custom_font_path", "") ?: ""
        }
        p.edit()
            .putString("app_theme", s.appTheme)
            .putString("app_custom_font_name", fontName)
            .putString("app_custom_font_path", fontPath)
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
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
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
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            null
        }
    }
}
