package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IndoWebNovelDetailCacheTest {

    private fun detail() = Novel(
        id = "iw_co",
        title = "Cultivation Online",
        coverUrl = "https://indowebnovel.id/cover.jpg",
        rating = 0.0,
        totalVotes = 0,
        status = "Ongoing",
        chapters = 2538,
        genres = listOf("Action", "Mature"),
        author = "YZW",
        originalLanguage = "Bahasa Indonesia (IndoWebNovel)",
        releaseYear = 0,
        synopsis = "Sinopsis.",
        chaptersList = listOf(
            ChapterItem(
                1, "Chapter 1",
                externalUrl =
                    "https://indowebnovel.id/co-chapter-1-x/"
            ),
            // Source gap + duplicate-offset number must survive
            // verbatim: they are progress keys.
            ChapterItem(
                2538, "Chapter 2538",
                externalUrl =
                    "https://indowebnovel.id/co-chapter-2538-x/"
            ),
            ChapterItem(
                102538, "Chapter 2538 (2)",
                externalUrl =
                    "https://indowebnovel.id/co-chapter-2538-y/"
            )
        ),
        isAdult = true,
        volumeEncodedChapters = true
    )

    @Test
    fun `parsed detail cache roundtrip keeps source numbers`() {
        val decoded = IndoWebNovelApi.decodeParsedDetail(
            "co", IndoWebNovelApi.encodeParsedDetail(detail())
        )!!
        assertEquals("iw_co", decoded.id)
        assertEquals("Cultivation Online", decoded.title)
        assertEquals(
            listOf(1, 2538, 102538),
            decoded.chaptersList.map { it.number }
        )
        assertTrue(
            decoded.chaptersList[1].externalUrl!!
                .contains("chapter-2538-x")
        )
        assertTrue(decoded.isAdult)
        assertTrue(decoded.volumeEncodedChapters)
        assertEquals(listOf("Action", "Mature"), decoded.genres)
    }

    @Test
    fun `parsed cache rejects wrong slug version and host`() {
        val raw = IndoWebNovelApi.encodeParsedDetail(detail())
        assertNull(IndoWebNovelApi.decodeParsedDetail("lain", raw))
        assertNull(
            IndoWebNovelApi.decodeParsedDetail(
                "co", raw.replace("\"v\":1", "\"v\":99")
            )
        )
        assertNull(
            IndoWebNovelApi.decodeParsedDetail(
                "co",
                raw.replace("indowebnovel.id", "evil.example")
            )
        )
        assertNull(
            IndoWebNovelApi.decodeParsedDetail("co", "bukan json")
        )
    }

    @Test
    fun `parsed cache uses detail ttl and bounded retry`() {
        // "_detail_" in the key puts the parsed list on the
        // 6h detail TTL (stale-if-error bound in LiterateCache).
        assertEquals(
            LiterateCache.DETAIL_API_TTL_MS,
            LiterateCache.apiTtlMsFor(
                IndoWebNovelApi.parsedDetailCacheKey("co")
            )
        )
        assertEquals(2, IndoWebNovelApi.DETAIL_ATTEMPTS)
    }
}
