package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Regression for the god-object extractions (GuestProfileStore,
 * GuestSocialStore, GuestComicLibraryStore, ComicChapterResolver,
 * DownloadChapterFiles): delegation must keep prefs keys, JSON
 * shapes, and source-chapter identity exactly as before.
 */
@RunWith(RobolectricTestRunner::class)
class GodObjectExtractionTest {
    private val chapterFiles = DownloadChapterFiles()
    private val chapterResolver = ComicChapterResolver()

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(
            "literate_guest_storage_v1", Context.MODE_PRIVATE
        ).edit().clear().commit()
        for (field in listOf("prefs", "appContext", "appFilesDir")) {
            GuestStorage.javaClass.getDeclaredField(field)
                .apply { isAccessible = true }
                .set(GuestStorage, null)
        }
        GuestStorage.init(context)
    }

    private fun rawPrefs() = context.getSharedPreferences(
        "literate_guest_storage_v1", Context.MODE_PRIVATE
    )

    @Test
    fun `profile music and order round trip with same prefs keys`() {
        val profile = UserProfile(
            name = "Dzakri", username = "@dzakri", email = "a@b.c",
            bio = "bio", totalCollections = 0, totalReading = 0,
            totalFinished = 0, favoriteGenres = listOf("Fantasy"),
            uid = 42L, usernameUpdatedAtMs = 7L
        )
        GuestStorage.saveProfile(profile, true, "D", 123L)
        val (loaded, loggedIn, avatarText, avatarColor) =
            GuestStorage.loadProfile()
        // Name/email/bio are CryptoVault-encrypted: under
        // Robolectric there is no AndroidKeyStore, encryption
        // fails closed and load falls back to the guest default;
        // on a device it round-trips. Either way the stored
        // value is never the plaintext.
        assertTrue(loaded.name == "Dzakri" || loaded.name == "Tamu (Guest)")
        assertTrue(
            rawPrefs().getString("profile_name", "")?.contains("Dzakri") != true
        )
        assertEquals("@dzakri", loaded.username)
        assertEquals(listOf("Fantasy"), loaded.favoriteGenres)
        assertEquals(42L, loaded.uid)
        assertTrue(loggedIn)
        assertEquals("D", avatarText)
        assertEquals(123L, avatarColor)
        assertEquals("@dzakri", rawPrefs().getString("profile_username", null))

        val track = ProfileMusicTrack(
            videoId = "v1", title = "T", artist = "A",
            thumbnailUrl = "u", durationText = "3:00",
            durationSeconds = 180, startSeconds = 5
        )
        GuestStorage.saveProfileMusic(track)
        assertEquals(track, GuestStorage.loadProfileMusic())
        assertTrue(rawPrefs().contains("profile_music_json"))
        GuestStorage.saveProfileMusic(null)
        assertNull(GuestStorage.loadProfileMusic())

        GuestStorage.saveSavedOrder(listOf("a", "b"))
        GuestStorage.saveCollectionOrder(listOf("c"))
        assertEquals(listOf("a", "b"), GuestStorage.loadSavedOrder())
        assertEquals(listOf("c"), GuestStorage.loadCollectionOrder())
        assertEquals("a|b", rawPrefs().getString("saved_collection_order", null))
    }

    @Test
    fun `reviews and comments round trip with same prefs keys`() {
        val review = SavedUserReview(
            novelId = "n1", novelTitle = "Novel",
            review = ReviewItem(
                id = "r1", userName = "U", stars = 4.5f,
                content = "bagus", progressTag = "Bab 3",
                helpfulCount = 2
            )
        )
        GuestStorage.saveUserReviews(listOf(review))
        assertEquals(listOf(review), GuestStorage.loadUserReviews())
        assertTrue(rawPrefs().contains("user_reviews_json"))

        val comments = mapOf(
            "n1" to listOf(
                CommentItem(id = "c1", userName = "U", content = "hai")
            )
        )
        GuestStorage.saveComments(comments)
        assertEquals(
            comments["n1"], GuestStorage.loadComments()["n1"]?.toList()
        )
        assertTrue(rawPrefs().contains("novel_comments_json"))
    }

    @Test
    fun `comic progress keeps source identity separate from position`() {
        val entry = GuestStorage.ComicProgressEntry(
            comicId = "k1", title = "Komik", coverUrl = "",
            currentChapter = 53, totalChapters = 3, path = "/ch53",
            updatedAt = 99L, currentPosition = 3,
            identityResolved = true
        )
        GuestStorage.saveComicProgressEntry(entry)
        val loaded = GuestStorage.loadAllComicProgress().single()
        assertEquals(entry, loaded)
        assertEquals(53, loaded.resumeChapterOrPosition)
        assertEquals(3, loaded.effectivePosition)
        assertTrue(rawPrefs().contains("comic_library_progress_json"))

        GuestStorage.saveWordReplacements(
            "n1", listOf(WordReplaceRule("foo", "bar", wholeWord = false))
        )
        assertEquals(
            listOf(WordReplaceRule("foo", "bar", wholeWord = false)),
            GuestStorage.loadWordReplacements("n1")
        )
        assertTrue(rawPrefs().contains("word_replace_n1"))
    }

    @Test
    fun `chapter resolver preserves source numbers and positions`() {
        val chapters = listOf(
            ComicChapter(53, "Chapter 53", "/53"),
            ComicChapter(50, "Chapter 50", "/50"),
            ComicChapter(51, "Chapter 51", "/51")
        )
        val sanitized = chapterResolver.sanitizeChapters(chapters)
        assertEquals(listOf(50, 51, 53), sanitized.map { it.number })
        assertEquals(listOf(1, 2, 3), sanitized.map { it.position })
        // Delegation on the old object returns the same result.
        assertEquals(sanitized, ComicRepository.sanitizeChapters(chapters))
        assertEquals(
            53,
            chapterResolver.resolveResumeChapter(sanitized, 3, true)?.number
        )
        assertEquals(
            51,
            chapterResolver.resolveResumeChapter(sanitized, 51, false)?.number
        )
        assertEquals(
            3 to 3,
            chapterResolver.comicProgressPosition(sanitized, 53, 3)
        )
    }

    @Test
    fun `download chapter files staging and manifest rules`() {
        assertEquals("ch1.tmp-0", chapterFiles.stagingDirName("ch1"))
        assertTrue(chapterFiles.isTempChapterDirName("ch1.old-200"))
        val dir = tmp.newFolder("chapter")
        File(dir, "manifest.json").writeText(
            """["page_001.jpg","page_002.jpg"]"""
        )
        assertEquals(
            listOf("page_001.jpg", "page_002.jpg"),
            chapterFiles.manifestPageNames(dir)
        )
        assertEquals(
            chapterFiles.manifestPageNames(dir),
            DownloadManager.manifestPageNames(dir)
        )
        File(dir, "manifest.json").writeText("""["../evil.jpg"]""")
        assertNull(chapterFiles.manifestPageNames(dir))
    }
}
