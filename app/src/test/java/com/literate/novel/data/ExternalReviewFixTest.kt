package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Regression tests for the CodeAnt findings on PR #129. */
@RunWith(RobolectricTestRunner::class)
class ExternalReviewFixTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `locked chapter keeps its number slot after unlock`() {
        fun post(title: String) = WpCategoryNovelProvider.EnPost(
            id = 0, slug = title, title = title, link = "",
            featuredMedia = 0
        )
        val locked = listOf(
            post("Chapter 1"), post("Chapter 2 🔐"), post("Chapter 3")
        )
        assertEquals(
            listOf(1, 3),
            NovelVibesApi.visiblePostsWithNumbers(locked).map { it.first }
        )
        // Unlocking chapter 2 must not renumber chapter 3, or
        // progress keyed by number resumes the wrong chapter.
        val unlocked = listOf(
            post("Chapter 1"), post("Chapter 2"), post("Chapter 3")
        )
        assertEquals(
            listOf(1, 2, 3),
            NovelVibesApi.visiblePostsWithNumbers(unlocked).map { it.first }
        )
    }

    @Test
    fun `lnt locked chapter keeps its number slot`() {
        val detail = LightNovelsTranslationsApi.parseDetail(
            "x",
            """<meta property="og:title" content="X">
               <li id="lnt-chapter-1" class="chapter-item unlock"><a href="https://lightnovelstranslations.com/novel/x/001/" title="1 One">1</a></li>
               <li id="lnt-chapter-2" class="chapter-item lock"><a href="https://lightnovelstranslations.com/novel/x/002/" title="2 VIP">2</a></li>
               <li id="lnt-chapter-3" class="chapter-item unlock"><a href="https://lightnovelstranslations.com/novel/x/003/" title="3 Three">3</a></li>"""
        )
        assertEquals(
            listOf(1, 3), detail!!.chaptersList.map { it.number }
        )
    }

    @Test
    fun `http 400 never served from expired cache`() {
        // WordPress past-the-end pagination must stay a 400.
        assertFalse(canServeExpiredCache(400))
        // Network failure, WAF and server errors keep stale fallback.
        assertTrue(canServeExpiredCache(0))
        assertTrue(canServeExpiredCache(403))
        assertTrue(canServeExpiredCache(500))
    }

    @Test
    fun `missing catalog row is not displaced`() {
        val meta = DownloadManager.RecoveryMeta(
            identity = "https://novelvibes.com/a-1/",
            hashValid = true,
            fingerprint = "f"
        )
        // Detail not loaded / no row at that number: no spurious
        // legacy_offline entry for an identified, valid copy.
        assertFalse(NovelRepository.isDisplacedDownload(meta, null))
        assertFalse(
            NovelRepository.isDisplacedDownload(
                meta,
                ChapterItem(
                    number = 1, title = "Chapter 1",
                    externalUrl = "https://novelvibes.com/a-1/"
                )
            )
        )
        // Row exists but points elsewhere: displaced.
        assertTrue(
            NovelRepository.isDisplacedDownload(
                meta,
                ChapterItem(
                    number = 1, title = "Chapter 1",
                    externalUrl = "https://novelvibes.com/a-2/"
                )
            )
        )
        // Unidentified or hash-invalid copies stay displaced.
        assertTrue(
            NovelRepository.isDisplacedDownload(
                meta.copy(identity = null), null
            )
        )
        assertTrue(
            NovelRepository.isDisplacedDownload(
                meta.copy(hashValid = false), null
            )
        )
        assertTrue(NovelRepository.isDisplacedDownload(null, null))
        // Complete loaded catalog with a gap at this number
        // (locked/removed since download): displaced.
        assertTrue(
            NovelRepository.isDisplacedDownload(
                meta, null, catalogComplete = true
            )
        )
    }

    @Test
    fun `blank post keeps its number slot`() {
        val posts = NovelVibesApi.parsePosts(
            """[{"slug":"a-1","title":{"rendered":"Chapter 1"}},
                {"slug":"","title":{"rendered":""}},
                {"slug":"a-3","title":{"rendered":"Chapter 3"}}]"""
        )
        assertEquals(
            listOf(1, 3),
            NovelVibesApi.visiblePostsWithNumbers(posts).map { it.first }
        )
    }

    @Test
    fun `hash verdict not reused when bound hash changes`() {
        val root = tmp.newFolder("downloads")
        val field = DownloadManager.javaClass
            .getDeclaredField("downloadsRoot")
            .apply { isAccessible = true }
        val previous = field.get(DownloadManager)
        field.set(DownloadManager, root)
        try {
            val dir = File(root, "novels/nv_hashstamp").apply { mkdirs() }
            val body = File(dir, "ch_1.txt")
            val sidecar = File(dir, "ch_1.url")
            body.writeText("aaaa")
            sidecar.writeText(
                "https://novelvibes.com/a-1/\n" +
                    LiterateCache.sha256Hex("aaaa")
            )
            assertTrue(
                DownloadManager.downloadedChapterHashValid("nv_hashstamp", 1)
            )
            // Same-length body replacement with a changed bound
            // hash: memo key changes, verdict must flip.
            body.writeText("bbbb")
            sidecar.writeText(
                "https://novelvibes.com/a-1/\n" +
                    LiterateCache.sha256Hex("cccc")
            )
            assertFalse(
                DownloadManager.downloadedChapterHashValid("nv_hashstamp", 1)
            )
        } finally {
            field.set(DownloadManager, previous)
        }
    }

    @Test
    fun `engine marker only labels the body it is hash bound to`() {
        val root = tmp.newFolder("downloads-engine")
        val field = DownloadManager.javaClass
            .getDeclaredField("downloadsRoot")
            .apply { isAccessible = true }
        val previous = field.get(DownloadManager)
        field.set(DownloadManager, root)
        try {
            val dir = File(root, "novels/nv_engine").apply { mkdirs() }
            val body = File(dir, "ch_1.txt")
            val marker = File(dir, "ch_1.engine")
            body.writeText("terjemahan")
            marker.writeText(
                "vox\n" + LiterateCache.sha256Hex("terjemahan")
            )
            assertEquals(
                "vox",
                DownloadManager.getDownloadedChapterEngine("nv_engine", 1)
            )
            // Body replaced under the old marker: stale label
            // must read as unknown, not VoxNexus.
            body.writeText("original baru")
            assertEquals(
                null,
                DownloadManager.getDownloadedChapterEngine("nv_engine", 1)
            )
            // Plain unbound marker is not proof either.
            marker.writeText("vox")
            assertEquals(
                null,
                DownloadManager.getDownloadedChapterEngine("nv_engine", 1)
            )
        } finally {
            field.set(DownloadManager, previous)
        }
    }

    @Test
    fun `volume encoded percentage uses ordinal position`() {
        fun novel(chapters: List<ChapterItem>) = Novel(
            id = "vol", title = "Vol", coverUrl = "", rating = 0.0,
            totalVotes = 0, status = "Ongoing", chapters = 4,
            genres = emptyList(), author = "", originalLanguage = "",
            releaseYear = 2026, synopsis = "",
            chaptersList = chapters,
            readingProgress = ReadingProgress(
                currentChapter = 20001, totalChapters = 20002,
                lastReadText = ""
            ),
            volumeEncodedChapters = true
        )
        val list = listOf(10001, 10002, 20001, 20002)
            .map { ChapterItem(number = it, title = "Ch $it") }
        // Vol 2 Bab 1 is the 3rd of 4, not 20001/20002 = 99%.
        assertEquals(75, novel(list).readingProgressPercentage())
        // Without the loaded list the ordinal is unknown: omit.
        assertEquals(null, novel(emptyList()).readingProgressPercentage())
    }

    @Test
    fun `blank custom font save preserves device font`() {
        val context = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()
        val prefs = context.getSharedPreferences(
            "guest_settings_font_test", android.content.Context.MODE_PRIVATE
        )
        prefs.edit().clear().commit()
        val store = GuestSettingsStore { prefs }
        store.saveAppSettings(
            AppSettings(
                customFontName = "MyFont.ttf",
                customFontPath = "/data/fonts/MyFont.ttf",
                readerFontStyle = "CUSTOM"
            )
        )
        // Cloud pull from another device carries blanks.
        store.saveAppSettings(AppSettings(appTheme = "LIGHT"))
        val loaded = store.loadAppSettings()
        assertEquals("MyFont.ttf", loaded.customFontName)
        assertEquals("/data/fonts/MyFont.ttf", loaded.customFontPath)
        assertEquals("LIGHT", loaded.appTheme)
    }
}
