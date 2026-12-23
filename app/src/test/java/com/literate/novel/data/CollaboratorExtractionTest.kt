package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the ComicRepository/MainActivity split
 * (23 Dec 2026): the extracted collaborators must keep the exact
 * ranking, title-cleaning, interleave, and enrichment-selection
 * behavior the god objects had inline.
 */
class CollaboratorExtractionTest {

    private fun item(
        id: String,
        title: String,
        estimatedChapters: Int = 0,
        chapters: List<ComicChapter> = emptyList()
    ) = ComicItem(
        id = id,
        title = title,
        type = ComicType.MANGA,
        path = id,
        coverUrl = "",
        status = "Ongoing",
        genres = emptyList(),
        chapters = chapters,
        estimatedChapters = estimatedChapters
    )

    private fun chapter(number: Int) =
        ComicChapter(number = number, title = "Chapter $number", path = "ch$number")

    @Test
    fun `search ranking dedupes by id and drops low scores`() {
        val engine = ComicSearchEngine { }
        val ranked = engine.rankResults(
            rawAll = listOf(
                item("sg_1", "Solo Leveling", estimatedChapters = 100),
                item("sg_1", "Solo Leveling", estimatedChapters = 100),
                item("ki_2", "Totally Different Title", estimatedChapters = 500)
            ),
            variants = listOf("Solo Leveling"),
            trimmed = "Solo Leveling"
        )
        assertEquals(listOf("sg_1"), ranked?.map { it.id })
    }

    @Test
    fun `search ranking returns null when nothing scores`() {
        val engine = ComicSearchEngine { }
        assertNull(
            engine.rankResults(
                rawAll = listOf(item("ki_2", "Totally Different Title")),
                variants = listOf("Solo Leveling"),
                trimmed = "Solo Leveling"
            )
        )
    }

    @Test
    fun `search ranking keeps best source per canonical title`() {
        val engine = ComicSearchEngine { }
        val ranked = engine.rankResults(
            rawAll = listOf(
                item("sg_1", "Solo Leveling", estimatedChapters = 50),
                item("ki_2", "Solo Leveling", estimatedChapters = 179)
            ),
            variants = listOf("Solo Leveling"),
            trimmed = "Solo Leveling"
        )
        assertEquals(listOf("ki_2"), ranked?.map { it.id })
    }

    @Test
    fun `cloud merger title cleaning matches repository behavior`() {
        val merger = ComicCloudProgressMerger(
            repoScope = CoroutineScope(Dispatchers.Unconfined),
            chapterResolver = ComicChapterResolver(),
            getComicById = { null },
            ensureComicRegistered = { },
            updateLookup = { _, _ -> }
        )
        assertEquals("Solo Leveling", merger.cleanComicTitle("Baca Komik Solo Leveling Bahasa Indonesia"))
        assertEquals("Solo Leveling", merger.cleanComicTitle("Solo Leveling Sub Indo"))
        assertEquals("Solo Leveling", merger.readableTitleFromId("sg_solo-leveling"))
        assertEquals("", merger.readableTitleFromId("sg_123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(merger.isUuidLike("md_123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(merger.isUuidLike("sg_solo-leveling"))
    }

    @Test
    fun `catalog fetcher interleaves sources round robin`() {
        val fetcher = ComicCatalogFetcher(
            CoroutineScope(Dispatchers.Unconfined), ComicCatalogRules()
        )
        val merged = fetcher.interleaveSources(
            listOf(
                listOf(item("a1", "A1"), item("a2", "A2")),
                listOf(item("b1", "B1")),
                emptyList()
            )
        )
        assertEquals(listOf("a1", "b1", "a2"), merged.map { it.id })
        assertEquals(emptyList<ComicItem>(), fetcher.interleaveSources(emptyList()))
    }

    @Test
    fun `enrichment picks only larger agreeing candidate`() {
        val enrichment = ComicChapterEnrichment(ComicChapterResolver())
        val loaded = item(
            "wt_1", "Series",
            chapters = listOf(chapter(50), chapter(51), chapter(53))
        )
        val agreeing = item(
            "sg_1", "Series",
            chapters = listOf(chapter(50), chapter(51), chapter(53), chapter(54))
        )
        val disagreeing = item(
            "ki_1", "Series",
            chapters = listOf(chapter(1), chapter(2), chapter(3), chapter(4), chapter(5))
        )
        val smaller = item("wz_1", "Series", chapters = listOf(chapter(50)))
        assertEquals(
            "sg_1",
            enrichment.pickBestCandidate(loaded, listOf(disagreeing, smaller, agreeing))?.id
        )
        assertNull(enrichment.pickBestCandidate(loaded, listOf(disagreeing, smaller)))
    }

    @Test
    fun `catalog rules keep adult generation guard`() {
        val rules = ComicCatalogRules()
        assertTrue(rules.shouldApplyAdultCatalog(3, 3, "k", "k", adultUnlocked = true))
        assertFalse(rules.shouldApplyAdultCatalog(2, 3, "k", "k", adultUnlocked = true))
        assertFalse(rules.shouldApplyAdultCatalog(3, 3, "k", "k", adultUnlocked = false))
        assertEquals(6L * 60 * 60 * 1000, rules.DETAIL_TTL_MS)
    }
}
