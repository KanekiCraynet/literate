package com.literate.novel.data.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicSourceRegistryTest {
    @Test
    fun `every comic id prefix resolves to its source`() {
        val expected = mapOf(
            "sg_1" to "shinigami", "ki_1" to "komikindo", "bk_1" to "bacakomik",
            "ky_1" to "kiryuu", "ik_1" to "ikiru", "wz_1" to "wurmz", "km_1" to "komiku",
            "wt_1" to "webtoons-id", "wc_1" to "weebcentral", "mp_1" to "mangapill",
            "ms_1" to "mangasusuku", "nh_1" to "nhentai", "dd_1" to "doujindesu"
        )
        for ((comicId, sourceId) in expected) {
            assertEquals(sourceId, ComicSourceRegistry.forComicId(comicId)?.id)
        }
        assertNull(ComicSourceRegistry.forComicId("unknown_1"))
    }

    @Test
    fun `prefixes are unique and adult sources are flagged`() {
        val prefixes = ComicSourceRegistry.sources.map { it.idPrefix }
        assertEquals(prefixes.size, prefixes.toSet().size)
        assertEquals(
            setOf("mangasusuku", "nhentai", "doujindesu"),
            ComicSourceRegistry.sources.filter { it.adultOnly }.map { it.id }.toSet()
        )
    }

    @Test
    fun `chapter paths route by prefix then exact host`() {
        assertEquals("shinigami", ComicSourceRegistry.forChapterPath("sg_ch_1")?.id)
        assertEquals("mangasusuku", ComicSourceRegistry.forChapterPath("ms_ch_1")?.id)
        assertEquals("nhentai", ComicSourceRegistry.forChapterPath("nh_ch_1")?.id)
        assertEquals("doujindesu", ComicSourceRegistry.forChapterPath("dd_ch_1")?.id)
        assertEquals(
            "mangapill",
            ComicSourceRegistry.forChapterPath("mp_ch_/chapters/1")?.id
        )
        assertEquals(
            "komikindo",
            ComicSourceRegistry.forChapterPath("https://komikindo.ch/x-chapter-1/")?.id
        )
        assertEquals(
            "bacakomik",
            ComicSourceRegistry.forChapterPath("https://bacakomik.my/x-chapter-1/")?.id
        )
        assertEquals(
            "komiku",
            ComicSourceRegistry.forChapterPath("https://komiku.org/x-chapter-1/")?.id
        )
        assertNull(ComicSourceRegistry.forChapterPath("https://evil.example/?x=komikindo.ch"))
        assertNull(ComicSourceRegistry.forChapterPath("/legacy-relative-path"))
    }

    @Test
    fun `removed provider ids resolve to nothing, no crash`() {
        // Provider removed 24 Dec 2026: legacy md_ collection /
        // progress ids must not resolve to any provider (detail
        // passes through, chapter fetch refuses, downloads of
        // already-saved chapters stay readable offline).
        assertNull(ComicSourceRegistry.forComicId("md_123"))
        assertNull(ComicSourceRegistry.forChapterPath("md_ch_123"))
        assertEquals(12, ComicSourceRegistry.priorityFor("md_123"))
        assertTrue(
            ComicSourceRegistry.sources.none {
                it.idPrefix == "md_" || it.chapterPathPrefix == "md_ch_"
            }
        )
    }

    @Test
    fun `search priorities are preserved`() {
        assertEquals(50, ComicSourceRegistry.priorityFor("sg_1"))
        assertEquals(48, ComicSourceRegistry.priorityFor("ki_1"))
        assertEquals(46, ComicSourceRegistry.priorityFor("ky_1"))
        assertEquals(42, ComicSourceRegistry.priorityFor("ik_1"))
        assertEquals(44, ComicSourceRegistry.priorityFor("wz_1"))
        assertEquals(40, ComicSourceRegistry.priorityFor("km_1"))
        assertEquals(20, ComicSourceRegistry.priorityFor("wt_1"))
        assertEquals(18, ComicSourceRegistry.priorityFor("wc_1"))
        assertEquals(16, ComicSourceRegistry.priorityFor("ms_1"))
        assertEquals(14, ComicSourceRegistry.priorityFor("nh_1"))
        assertEquals(15, ComicSourceRegistry.priorityFor("dd_1"))
        assertEquals(12, ComicSourceRegistry.priorityFor("bk_1"))
        assertEquals(12, ComicSourceRegistry.priorityFor("unknown_1"))
        assertEquals(13, ComicSourceRegistry.sources.size)
    }
}
