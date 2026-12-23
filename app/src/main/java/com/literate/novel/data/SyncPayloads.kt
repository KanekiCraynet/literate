package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON payload builders for cloud sync, extracted from
 * SupabaseSync (1629 LOC god object, review 23 Dec 2026). No I/O,
 * no session state: the same inputs always produce the same
 * payload, so the wire format is unit-testable without a network.
 * Field names and omission rules are unchanged from the inline
 * builders they replace.
 */
class SyncPayloads {

    fun settings(
        uid: String,
        appSettings: AppSettings,
        notificationSettings: NotificationSettings,
        privacySettings: PrivacySettings
    ): JSONObject {
        return JSONObject().apply {
            put("user_id", uid)
            put("app_settings_json", JSONObject().apply {
                put("appTheme", appSettings.appTheme)
                put("customFontName", appSettings.customFontName)
                put("customFontPath", appSettings.customFontPath)
                put("readerFontStyle", appSettings.readerFontStyle)
                put("fullscreenReader", appSettings.fullscreenReader)
                put("keepScreenOn", appSettings.keepScreenOn)
                put("autoTranslateId", appSettings.autoTranslateId)
                put("autoPreloadNext", appSettings.autoPreloadNext)
                put("autoNextChapterScroll", appSettings.autoNextChapterScroll)
            })
            put("notification_settings_json", JSONObject().apply {
                put("appNotification", notificationSettings.appNotification)
                put("emailNotification", notificationSettings.emailNotification)
                put("newChapter", notificationSettings.newChapter)
                put("novelRecommendation", notificationSettings.novelRecommendation)
                put("readingReminder", notificationSettings.readingReminder)
                put("appUpdate", notificationSettings.appUpdate)
                put("quietTimeEnabled", notificationSettings.quietTimeEnabled)
                put("quietTimeRange", notificationSettings.quietTimeRange)
            })
            put("privacy_settings_json", JSONObject().apply {
                put("profileVisibility", privacySettings.profileVisibility)
                put("showLibrary", privacySettings.showLibrary)
                put("showReadingProgress", privacySettings.showReadingProgress)
            })
        }
    }

    fun profile(
        profile: UserProfile,
        uid: String,
        avatarColor: Long,
        bannerColor: Long,
        music: ProfileMusicTrack?
    ): JSONObject {
        return JSONObject().apply {
            put("user_id", uid)
            put("name", profile.name)
            put("username", profile.username)
            if (profile.email.contains("+literate@", ignoreCase = true)) {
                put("email", profile.email)
            }
            put("bio", cleanBio(profile.bio))
            put("avatar_color", avatarColor)
            put("banner_color", bannerColor)
            put("favorite_genres", JSONArray(profile.favoriteGenres))
            if (music != null) {
                put("profile_music_json", JSONObject().apply {
                    put("videoId", music.videoId)
                    put("title", music.title)
                    put("artist", music.artist)
                    put("thumbnailUrl", music.thumbnailUrl)
                    put("durationText", music.durationText)
                    put("durationSeconds", music.durationSeconds)
                    put("startSeconds", music.startSeconds)
                    put("provider", music.provider)
                    put("trackId", music.trackId)
                    put("previewUrl", music.previewUrl)
                    put("lyricOffsetMs", music.lyricOffsetMs)
                })
            } else {
                put("profile_music_json", JSONObject.NULL)
            }
            if (profile.usernameUpdatedAtMs > 0L) {
                val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                put("username_updated_at", sdf.format(java.util.Date(profile.usernameUpdatedAtMs)))
            }
        }
    }
}
