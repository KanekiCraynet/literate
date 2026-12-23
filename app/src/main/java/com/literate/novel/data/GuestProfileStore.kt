package com.literate.novel.data

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Profile, profile media/banner, saved/collection order, and profile-music persistence.
 * Extracted from GuestStorage (1,566 LOC god object); owns no
 * state of its own and reads the SharedPreferences GuestStorage
 * initialized, through the provider so init order stays exactly
 * as before. Prefs keys and JSON shapes are unchanged.
 */
class GuestProfileStore(
    private val prefsProvider: () -> SharedPreferences?
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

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
            .putString(
                "profile_bio",
                CryptoVault.encryptLocal(cleanBio(profile.bio))
            )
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
            bio = "",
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
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        val rawName = p.getString("profile_name", defaultProfile.name) ?: defaultProfile.name
        val rawEmail = p.getString("profile_email", "") ?: ""
        val rawBio = p.getString("profile_bio", defaultProfile.bio) ?: defaultProfile.bio
        val profile = UserProfile(
            name = CryptoVault.decryptLocal(rawName).ifBlank { defaultProfile.name },
            username = p.getString("profile_username", defaultProfile.username) ?: defaultProfile.username,
            email = CryptoVault.decryptLocal(rawEmail),
            bio = cleanBio(CryptoVault.decryptLocal(rawBio)),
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
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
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
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
            emptyList()
        }
    }
}
