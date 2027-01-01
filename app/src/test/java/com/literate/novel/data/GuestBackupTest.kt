package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GuestBackupTest {

    private fun sample() = GuestBackup.Snapshot(
        profile = UserProfile(
            name = "Pembaca",
            username = "@pembaca",
            email = "pembaca@example.com",
            bio = "Halo",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = listOf("Fantasi", "Aksi")
        ),
        avatarText = "P",
        avatarColor = 0xFF112233,
        bannerColor = 0xFF445566,
        novelShelves = mapOf(
            "rue_a" to BookshelfType.CURRENTLY_READING,
            "syo_b" to BookshelfType.READ
        ),
        comicShelves = mapOf("ms_c" to BookshelfType.WANT_TO_READ),
        novelProgress = mapOf(
            "rue_a" to ReadingProgress(12, 100, "Chapter 12", 1234L)
        ),
        comicProgress = listOf(
            GuestStorage.ComicProgressEntry(
                comicId = "ms_c",
                title = "Komik C",
                coverUrl = "https://example.com/c.jpg",
                currentChapter = 7,
                totalChapters = 50,
                path = "/manga/c",
                updatedAt = 5678L,
                currentPosition = 7,
                identityResolved = true
            )
        ),
        comicMetas = listOf(
            ComicItem(
                id = "ms_c",
                title = "Komik C",
                type = ComicType.MANHWA,
                path = "/manga/c",
                coverUrl = "https://example.com/c.jpg",
                status = "Ongoing",
                genres = listOf("Aksi"),
                estimatedChapters = 50,
                // ms_ is an adult source: the flag must
                // survive the round-trip.
                isAdult = true,
                author = "Penulis"
            )
        ),
        readerPrefs = ReaderPrefs("SEPIA", 18, 1.9f, false),
        appSettings = AppSettings(appTheme = "MIDNIGHT", autoTranslateId = false),
        notificationSettings = NotificationSettings(newChapter = false),
        privacySettings = PrivacySettings(showLibrary = true),
        savedOrder = listOf("novel:rue_a"),
        collectionOrder = listOf("comic:ms_c"),
        profileMusic = ProfileMusicTrack(
            videoId = "abc",
            title = "Lagu",
            artist = "Artis",
            thumbnailUrl = "",
            durationText = "3:30",
            durationSeconds = 210
        ),
        savedMusicTracks = emptyList()
    )

    @Test
    fun roundTripPreservesGuestData() {
        val encoded = GuestBackup.encode(sample(), exportedAtMs = 42L)
        assertTrue(encoded.contains(GuestBackup.FORMAT))
        // No credential-shaped fields ever leave the device.
        assertTrue(!encoded.contains("token", ignoreCase = true))
        assertTrue(!encoded.contains("password", ignoreCase = true))

        val decoded = GuestBackup.decode(encoded)
        val expected = sample()
        assertEquals(expected.profile, decoded.profile)
        assertEquals(expected.avatarText, decoded.avatarText)
        assertEquals(expected.novelShelves, decoded.novelShelves)
        assertEquals(expected.comicShelves, decoded.comicShelves)
        assertEquals(expected.novelProgress, decoded.novelProgress)
        assertEquals(expected.comicProgress, decoded.comicProgress)
        assertEquals(expected.comicMetas, decoded.comicMetas)
        assertEquals(expected.readerPrefs, decoded.readerPrefs)
        assertEquals(
            expected.notificationSettings, decoded.notificationSettings
        )
        assertEquals(expected.privacySettings, decoded.privacySettings)
        assertEquals(expected.savedOrder, decoded.savedOrder)
        assertEquals(expected.collectionOrder, decoded.collectionOrder)
        assertEquals(expected.profileMusic, decoded.profileMusic)
        // Device-local font fields are not part of the backup.
        assertEquals("", decoded.appSettings.customFontPath)
        assertEquals("MIDNIGHT", decoded.appSettings.appTheme)
        assertEquals(false, decoded.appSettings.autoTranslateId)
    }

    @Test
    fun decodeRejectsForeignAndCorruptFiles() {
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode("bukan json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode("""{"format":"lain","version":1}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(
                """{"format":"${GuestBackup.FORMAT}","version":99}"""
            )
        }
    }

    @Test
    fun decodeRejectsMalformedAndOverLimitFiles() {
        // A valid header with missing/wrong-typed sections used
        // to restore as empty and wipe those parts of the
        // library; invalid entries were silently dropped.
        val base = GuestBackup.encode(sample(), exportedAtMs = 42L)
        fun mutated(mutate: (org.json.JSONObject) -> Unit): String {
            val json = org.json.JSONObject(base)
            mutate(json)
            return json.toString()
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(
                """{"format":"${GuestBackup.FORMAT}","version":1}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(mutated {
                it.put("novelShelves", org.json.JSONArray())
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(mutated {
                it.getJSONObject("novelShelves")
                    .put("rue_b", "BUKAN_RAK")
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(mutated {
                it.getJSONArray("comicProgress")
                    .put(org.json.JSONObject().put("title", "tanpa id"))
            })
        }
        // Over-limit rejects whole instead of truncating.
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(mutated {
                val shelves = org.json.JSONObject()
                for (i in 0..5000) shelves.put("rue_$i", "READ")
                it.put("novelShelves", shelves)
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestBackup.decode(mutated {
                it.getJSONObject("profile")
                    .put("bio", "x".repeat(2001))
            })
        }
    }

    @Test
    fun decodePreservesAdultSignalWhenFlagCleared() {
        val json = org.json.JSONObject(
            GuestBackup.encode(sample(), exportedAtMs = 42L)
        )
        json.getJSONArray("comicMetas").getJSONObject(0)
            .put("isAdult", false)
        val decoded = GuestBackup.decode(json.toString())
        assertTrue(decoded.comicMetas.single().isAdult)
    }
}
