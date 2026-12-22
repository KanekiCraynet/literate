package com.literate.novel.data

import com.literate.novel.ui.components.readerSampleSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Regression tests for the Bagian B review fixes. Robolectric:
 * org.json validators need a real org.json, stubbed on plain JVM. */
@RunWith(RobolectricTestRunner::class)
class ReviewBTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // --- AutoTranslator token bucket ---
    @Test
    fun `token bucket bursts then refills`() {
        val bucket = AutoTranslator.TokenBucket(capacity = 2.0, refillPerSecond = 1.0)
        val t0 = System.currentTimeMillis()
        assertTrue(bucket.tryAcquire(t0))
        assertTrue(bucket.tryAcquire(t0))
        assertFalse(bucket.tryAcquire(t0))
        assertFalse(bucket.tryAcquire(t0 + 500))
        assertTrue(bucket.tryAcquire(t0 + 1000))
    }

    // --- Provider cache validators (poison must not validate) ---
    @Test
    fun `provider payload validators reject error pages`() {
        assertTrue(ProviderPayload.isJsonArray("""[{"id":1}]"""))
        assertFalse(ProviderPayload.isJsonArray("<html>blocked</html>"))
        assertTrue(ProviderPayload.isJsonObjectField("""{"feed":{"entry":[]}}""", "feed"))
        assertFalse(ProviderPayload.isJsonObjectField("""{"error":"x"}""", "feed"))
        assertFalse(ProviderPayload.isHtml("<html>cf challenge</html>", "chapter-item"))
        assertTrue(
            ProviderPayload.isHtml(
                """<html><body>${"x".repeat(220)}<a class="chapter-item">x</a></body></html>""",
                "chapter-item"
            )
        )
    }

    @Test
    fun `syosetsu validators reject wrong payloads`() {
        assertTrue(SyosetsuApi.isNovelListJson("""[{"allcount":1},{"ncode":"n1234ab"}]"""))
        assertFalse(SyosetsuApi.isNovelListJson("""[{"allcount":0},{"title":"x"}]"""))
        assertFalse(SyosetsuApi.isNovelListJson("<html>error</html>"))
        assertTrue(SyosetsuApi.isChapterListHtml("n1234ab")("""<a href="/n1234ab/1/">"""))
        assertFalse(SyosetsuApi.isChapterListHtml("n1234ab")("""<a href="/n9999zz/1/">"""))
        assertFalse(SyosetsuApi.isChapterContentHtml("<html>login</html>"))
    }

    // --- Chapter identity / numbering ---
    @Test
    fun `chapter number prefers chapter keyword over volume`() {
        assertEquals(5.0, ComicRepository.chapterNum("Vol 2 Chapter 5")!!, 0.0)
        assertEquals(10.5, ComicRepository.chapterNum("Chapter 10.5")!!, 0.0)
    }

    @Test
    fun `sanitize keeps real numbers when unique`() {
        val list = listOf(50, 51, 53).map {
            ComicChapter(number = 0, title = "Chapter $it", path = "/$it")
        }
        assertEquals(
            listOf(50, 51, 53),
            ComicRepository.sanitizeChapters(list).map { it.number }
        )
    }

    @Test
    fun `chapter identity separate from progress position`() {
        val chapters = ComicRepository.sanitizeChapters(
            listOf(50, 51, 53).map {
                ComicChapter(number = 0, title = "Chapter $it", path = "/$it")
            }
        )
        assertEquals(listOf(50, 51, 53), chapters.map { it.number })
        assertEquals(listOf(1, 2, 3), chapters.map { it.position })
        // Opening chapter 50 is position 1 of 3, never 3 of 3 finished.
        assertEquals(
            1 to 3,
            ComicRepository.comicProgressPosition(chapters, 50, chapters.size)
        )
        assertEquals(
            3 to 3,
            ComicRepository.comicProgressPosition(chapters, 53, chapters.size)
        )
        assertEquals(51, ComicRepository.resolveComicChapter(chapters, 51)?.number)
        // Cloud/legacy positional resume resolves by position.
        assertEquals(51, ComicRepository.resolveComicChapter(chapters, 2)?.number)
        val entry = GuestStorage.ComicProgressEntry(
            comicId = "c", title = "t", coverUrl = "",
            currentChapter = 50, currentPosition = 1, totalChapters = 3,
            path = "", updatedAt = 0L
        )
        assertEquals(1, entry.effectivePosition)
    }

    @Test
    fun `token bucket waits for capacity instead of dropping`() {
        val bucket = AutoTranslator.TokenBucket(capacity = 2.0, refillPerSecond = 20.0)
        val t0 = System.currentTimeMillis()
        assertTrue(bucket.tryAcquire(t0))
        assertTrue(bucket.tryAcquire(t0))
        assertTrue(bucket.millisUntilAvailable(t0) in 1..50)
        // acquire must wait for the refill, not fail immediately.
        val waited = kotlinx.coroutines.runBlocking { bucket.acquire(maxWaitMs = 2_000) }
        assertTrue(waited)
        // Bounded: a bucket that cannot refill in time gives up.
        val slow = AutoTranslator.TokenBucket(capacity = 1.0, refillPerSecond = 0.01)
        assertTrue(slow.tryAcquire())
        val gaveUp = kotlinx.coroutines.runBlocking { slow.acquire(maxWaitMs = 50) }
        assertFalse(gaveUp)
    }

    @Test
    fun `interrupted download swap recovers old chapter`() {
        val comics = tmp.newFolder("comics")
        val comic = File(comics, "comic1").apply { mkdirs() }
        // Killed after dir -> .old, before staging -> dir.
        val old = File(comic, "ch1.old-200").apply { mkdirs() }
        File(old, "manifest.json").writeText("[\"page_000.jpg\"]")
        File(old, "page_000.jpg").writeBytes(ByteArray(32) { 1 })
        val staging = File(comic, "ch1.tmp-300").apply { mkdirs() }
        File(staging, "page_000.jpg").writeBytes(ByteArray(32) { 2 })
        DownloadManager.recoverInterruptedComicSwaps(comics)
        assertTrue(File(comic, "ch1/manifest.json").isFile)
        assertFalse(old.exists())
        assertFalse(staging.exists())
        assertTrue(DownloadManager.isTempChapterDirName("ch1.old-200"))
        assertFalse(DownloadManager.isTempChapterDirName("ch1"))

        // Swap completed, kill before trash delete: temp dropped,
        // live chapter untouched.
        val trash = File(comic, "ch1.old-400").apply { mkdirs() }
        File(trash, "manifest.json").writeText("[\"page_000.jpg\"]")
        DownloadManager.recoverInterruptedComicSwaps(comics)
        assertFalse(trash.exists())
        assertTrue(File(comic, "ch1/manifest.json").isFile)

        // Fully written staging with no old copy is promoted;
        // incomplete staging is dropped; active downloads untouched.
        val comic2 = File(comics, "comic2").apply { mkdirs() }
        val full = File(comic2, "ch9.tmp-100").apply { mkdirs() }
        File(full, "manifest.json").writeText("[\"page_000.jpg\"]")
        File(full, "page_000.jpg").writeBytes(ByteArray(32) { 3 })
        val partial = File(comic2, "ch10.tmp-100").apply { mkdirs() }
        File(partial, "page_000.jpg").writeBytes(ByteArray(32) { 4 })
        val active = File(comic2, "ch11.old-100").apply { mkdirs() }
        DownloadManager.recoverInterruptedComicSwaps(comics) { _, ch -> ch == "ch11" }
        assertTrue(File(comic2, "ch9/manifest.json").isFile)
        assertFalse(partial.exists())
        assertTrue(active.exists())
    }

    @Test
    fun `resume staging survives recovery and stages validated pages`() {
        val comics = tmp.newFolder("comics-resume")
        val comic = File(comics, "comic1").apply { mkdirs() }
        val chapter = File(comic, "ch1").apply { mkdirs() }
        File(chapter, "manifest.json").writeText("[\"page_000.jpg\"]")
        // Deterministic staging bound to a page list: kept.
        val staging = File(
            comic, DownloadManager.stagingDirName("ch1")
        ).apply { mkdirs() }
        File(staging, "source.json").writeText("[\"https://x/1\"]")
        File(staging, "page_000.jpg").writeBytes(ByteArray(32) { 1 })
        // Unbound temp staging: dropped as before.
        val junk = File(comic, "ch1.tmp-999").apply { mkdirs() }
        DownloadManager.recoverInterruptedComicSwaps(comics)
        assertTrue(staging.exists())
        assertTrue(DownloadManager.isResumeStaging(staging))
        assertFalse(junk.exists())
        assertTrue(chapter.exists())

        // stagePageFrom: validated staged page is reused as-is;
        // previous copy only counts when bound to the page list.
        val png = java.io.ByteArrayOutputStream().also { out ->
            android.graphics.Bitmap.createBitmap(
                4, 4, android.graphics.Bitmap.Config.ARGB_8888
            ).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val dir = tmp.newFolder("stage")
        val staged = File(dir, "page_000.jpg").apply { writeBytes(png) }
        val previous = File(dir, "prev.jpg").apply {
            writeBytes(ByteArray(32) { 9 })
        }
        assertTrue(
            DownloadManager.stagePageFrom(staged, previous, bound = false)
        )
        val empty = File(dir, "page_001.jpg")
        val prevValid = File(dir, "prev1.jpg").apply { writeBytes(png) }
        assertFalse(
            DownloadManager.stagePageFrom(empty, prevValid, bound = false)
        )
        assertTrue(
            DownloadManager.stagePageFrom(empty, prevValid, bound = true)
        )
        assertTrue(DownloadManager.isValidImageFile(empty))
    }

    @Test
    fun `lender numbering must agree with known chapters`() {
        val base = (1..10).map { ComicChapter(it, "Chapter $it", "/$it") }
        val same = (1..20).map { ComicChapter(it, "Chapter $it", "/$it") }
        val shifted = (101..120).map { ComicChapter(it, "Chapter $it", "/$it") }
        assertTrue(ComicRepository.chapterNumbersAgree(base, same))
        assertFalse(ComicRepository.chapterNumbersAgree(base, shifted))
        assertTrue(ComicRepository.chapterNumbersAgree(emptyList(), same))
        assertFalse(ComicRepository.chapterNumbersAgree(base, emptyList()))
    }

    @Test
    fun `different type never lends chapters`() {
        val candidate = ComicItem(
            id = "wz_1", title = "Solo Leveling", type = ComicType.MANHWA,
            path = "", coverUrl = "", status = "Ongoing", genres = emptyList()
        )
        assertNull(
            ComicRepository.pickChapterSourceMatch(
                "Solo Leveling", listOf("Solo Leveling"),
                listOf(candidate), loadedType = ComicType.MANGA
            )
        )
        assertEquals(
            "wz_1",
            ComicRepository.pickChapterSourceMatch(
                "Solo Leveling", listOf("Solo Leveling"),
                listOf(candidate), loadedType = ComicType.MANHWA
            )?.id
        )
    }

    // --- Download manifest guard ---
    @Test
    fun `manifest rejects traversal and foreign names`() {
        val dir = tmp.newFolder("ch")
        File(dir, "manifest.json").writeText("""["page_000.jpg","page_001.jpg"]""")
        assertEquals(
            listOf("page_000.jpg", "page_001.jpg"),
            DownloadManager.manifestPageNames(dir)
        )
        File(dir, "manifest.json").writeText("""["../secret.txt"]""")
        assertNull(DownloadManager.manifestPageNames(dir))
        File(dir, "manifest.json").writeText("""[]""")
        assertNull(DownloadManager.manifestPageNames(dir))
        File(dir, "manifest.json").writeText("not json")
        assertNull(DownloadManager.manifestPageNames(dir))
    }

    @Test
    fun `html block page is not a valid image`() {
        val html = "<html><body>Just a moment...</body></html>"
            .toByteArray(Charsets.UTF_8)
        assertFalse(DownloadManager.isValidImageBytes(html))
        assertFalse(DownloadManager.isValidImageBytes(ByteArray(0)))
    }

    // --- Cache primitives ---
    @Test
    fun `sha256 key material is stable and distinct`() {
        assertEquals(
            LiterateCache.sha256Hex("chapter-a"),
            LiterateCache.sha256Hex("chapter-a")
        )
        assertFalse(
            LiterateCache.sha256Hex("chapter-a") ==
                LiterateCache.sha256Hex("chapter-b")
        )
        assertEquals(64, LiterateCache.sha256Hex("x").length)
    }

    @Test
    fun `atomic write replaces content and leaves no tmp`() {
        val dir = tmp.newFolder("atomic")
        val file = File(dir, "ch_1.txt")
        file.writeText("good copy")
        assertTrue(LiterateCache.writeTextAtomically(file, "new copy"))
        assertEquals("new copy", file.readText())
        assertEquals(listOf("ch_1.txt"), dir.listFiles()!!.map { it.name })
    }

    // --- Reader pixel budget ---
    @Test
    fun `tall webtoon page fits pixel budget`() {
        val maxPixels = 8L * 1024 * 1024
        val sample = readerSampleSize(1600, 30000, maxWidth = 1600, maxPixels)
        assertTrue(sample >= 2)
        assertTrue((1600 / sample).toLong() * (30000 / sample) <= maxPixels)
        // Normal page untouched.
        assertEquals(1, readerSampleSize(1200, 1800, maxWidth = 1600, maxPixels))
        // Width cap still applies.
        assertEquals(2, readerSampleSize(3200, 1800, maxWidth = 1600, maxPixels))
        assertEquals(1, readerSampleSize(0, 0, maxWidth = 1600, maxPixels))
    }
}
