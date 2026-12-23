package com.literate.novel.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Wire-format pins for the payload builders extracted from
 * SupabaseSync: field names and omission rules must not drift
 * during the god-object split.
 */
@RunWith(RobolectricTestRunner::class)
class SyncPayloadsTest {
    private val payloads = SyncPayloads()

    private fun profile(email: String = "a@example.com") = UserProfile(
        name = "Dzakri",
        username = "@dzakri",
        email = email,
        bio = "bio",
        totalCollections = 0,
        totalReading = 0,
        totalFinished = 0,
        favoriteGenres = listOf("Action")
    )

    @Test
    fun `profile payload omits plain email and nulls music`() {
        val payload = payloads.profile(
            profile = profile(),
            uid = "uid-1",
            avatarColor = 0xFF1F1E2EL,
            bannerColor = 0xFF2B2D31L,
            music = null
        )
        assertEquals("uid-1", payload.getString("user_id"))
        assertFalse(payload.has("email"))
        assertTrue(payload.isNull("profile_music_json"))
        assertFalse(payload.has("username_updated_at"))
        assertEquals("Action", payload.getJSONArray("favorite_genres").getString(0))
    }

    @Test
    fun `profile payload keeps alias email and music`() {
        val payload = payloads.profile(
            profile = profile(email = "x+literate@example.com"),
            uid = "uid-1",
            avatarColor = 1L,
            bannerColor = 2L,
            music = ProfileMusicTrack(
                videoId = "v", title = "t", artist = "a",
                thumbnailUrl = "u", durationText = "1:00",
                durationSeconds = 60
            )
        )
        assertEquals("x+literate@example.com", payload.getString("email"))
        val music: JSONObject = payload.getJSONObject("profile_music_json")
        assertEquals("v", music.getString("videoId"))
    }

    @Test
    fun `settings payload nests all three groups`() {
        val payload = payloads.settings(
            uid = "uid-1",
            appSettings = AppSettings(),
            notificationSettings = NotificationSettings(),
            privacySettings = PrivacySettings()
        )
        assertEquals("uid-1", payload.getString("user_id"))
        assertTrue(payload.getJSONObject("app_settings_json").has("appTheme"))
        assertTrue(
            payload.getJSONObject("notification_settings_json")
                .has("quietTimeRange")
        )
        assertTrue(
            payload.getJSONObject("privacy_settings_json")
                .has("profileVisibility")
        )
    }
}
