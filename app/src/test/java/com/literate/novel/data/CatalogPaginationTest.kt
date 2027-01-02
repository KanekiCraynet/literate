package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: the catalog TTL was stamped before the fetch, so a
 * failed/cancelled reset stranded cached rows as fresh for 30
 * minutes; and any non-empty page set hasMore=true, so a source
 * returning duplicate pages paginated without end.
 */
class CatalogPaginationTest {
    private fun item(id: String) = ComicItem(
        id = id,
        title = id,
        type = ComicType.MANGA,
        path = id,
        coverUrl = "",
        status = "Ongoing",
        genres = emptyList()
    )

    @Test
    fun `duplicate-only page stops pagination`() {
        val existing = listOf(item("a"), item("b"))
        val merge = ComicRepository.mergeCatalogPage(
            existing, listOf(item("b"), item("a"), item("b")), reset = false
        )
        assertEquals(existing, merge.items)
        assertFalse(merge.hasMore)
    }

    @Test
    fun `empty page stops pagination and new items continue it`() {
        val existing = listOf(item("a"))
        assertFalse(
            ComicRepository.mergeCatalogPage(existing, emptyList(), reset = false)
                .hasMore
        )
        val merge = ComicRepository.mergeCatalogPage(
            existing, listOf(item("a"), item("c"), item("c")), reset = false
        )
        assertEquals(listOf("a", "c"), merge.items.map { it.id })
        assertTrue(merge.hasMore)
    }

    @Test
    fun `reset dedupes within the page and replaces existing`() {
        val merge = ComicRepository.mergeCatalogPage(
            listOf(item("stale")),
            listOf(item("a"), item("a"), item("b")),
            reset = true
        )
        assertEquals(listOf("a", "b"), merge.items.map { it.id })
        assertTrue(merge.hasMore)
        assertFalse(
            ComicRepository.mergeCatalogPage(
                listOf(item("stale")), emptyList(), reset = true
            ).hasMore
        )
    }

    @Test
    fun `provider sub page advances on every append`() {
        // Reset leaves currentPage=4; appends add 3 each. Provider
        // pages must strictly advance or the duplicate-page stop
        // ends pagination while providers still have results.
        assertEquals(
            listOf(2, 3, 4, 5),
            listOf(4, 7, 10, 13).map { ComicRepository.catalogSubPage(it) }
        )
    }

    @Test
    fun `ttl reuse needs same key items and a success stamp`() {
        val now = 10_000_000L
        val fresh = now - 60_000L
        assertTrue(
            ComicRepository.shouldReuseCatalog("k", "k", true, fresh, now)
        )
        // Unstamped (failed/cancelled/never fetched): never reuse,
        // however recent the attempt was.
        assertFalse(
            ComicRepository.shouldReuseCatalog("k", "k", true, 0L, now)
        )
        // Expired success, different key, or nothing to show.
        assertFalse(
            ComicRepository.shouldReuseCatalog(
                "k", "k", true, now - 31 * 60 * 1000L, now
            )
        )
        assertFalse(
            ComicRepository.shouldReuseCatalog("k", "other", true, fresh, now)
        )
        assertFalse(
            ComicRepository.shouldReuseCatalog("k", "k", false, fresh, now)
        )
    }

    @Test
    fun `catalog key distinguishes filters for ttl reuse`() {
        val all = ComicRepository.catalogKey(null, "", "Semua", "Semua")
        val manga = ComicRepository.catalogKey(
            ComicType.MANGA, "", "Semua", "Semua"
        )
        assertTrue(all != manga)
        val now = 10_000_000L
        assertFalse(
            ComicRepository.shouldReuseCatalog(
                manga, all, true, now - 60_000L, now
            )
        )
        assertTrue(
            ComicRepository.shouldReuseCatalog(
                all, all, true, now - 60_000L, now
            )
        )
    }

    @Test
    fun `adult catalog merge applies only to its own generation`() {
        assertTrue(
            ComicRepository.shouldApplyAdultCatalog(3, 3, "k", "k")
        )
        // Superseded by a newer reset or a different key while
        // the slow sources were still fetching.
        assertFalse(
            ComicRepository.shouldApplyAdultCatalog(3, 4, "k", "k")
        )
        assertFalse(
            ComicRepository.shouldApplyAdultCatalog(3, 3, "k", "other")
        )
        // Adult completeness alone never stamps a reset fresh:
        // ordinary sources must have landed too.
        assertTrue(
            ComicRepository.shouldStampAdultCatalog(
                reset = true, adultComplete = true,
                ordinaryFetched = true
            )
        )
        assertFalse(
            ComicRepository.shouldStampAdultCatalog(
                reset = true, adultComplete = true,
                ordinaryFetched = false
            )
        )
        assertFalse(
            ComicRepository.shouldStampAdultCatalog(
                reset = true, adultComplete = false,
                ordinaryFetched = true
            )
        )
        assertFalse(
            ComicRepository.shouldStampAdultCatalog(
                reset = false, adultComplete = true,
                ordinaryFetched = true
            )
        )
        // Appending adult items dedupes against the fast list.
        val merge = ComicRepository.mergeCatalogPage(
            listOf(item("a")), listOf(item("a"), item("nh_1")), reset = false
        )
        assertEquals(listOf("a", "nh_1"), merge.items.map { it.id })
    }

    @Test
    fun `detail refreshes after ttl instead of never`() {
        val now = 100_000_000L
        assertTrue(ComicRepository.shouldRefreshDetail(false, now, now))
        assertTrue(ComicRepository.shouldRefreshDetail(true, 0L, now))
        assertFalse(
            ComicRepository.shouldRefreshDetail(true, now - 60_000L, now)
        )
        assertTrue(
            ComicRepository.shouldRefreshDetail(
                true, now - ComicRepository.DETAIL_TTL_MS, now
            )
        )
    }
}
