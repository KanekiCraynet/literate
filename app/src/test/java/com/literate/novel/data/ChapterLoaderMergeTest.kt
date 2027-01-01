package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detail defaults must not erase catalog metadata/adult gate. */
class ChapterLoaderMergeTest {
    private fun novel(
        status: String, genres: List<String>, author: String,
        synopsis: String, isAdult: Boolean, rating: Double = 0.0,
        year: Int = 0
    ) = Novel(
        id = "lnt_x", title = "X", coverUrl = "c", rating = rating,
        totalVotes = 0, status = status, chapters = 10,
        genres = genres, author = author, originalLanguage = "en",
        releaseYear = year, synopsis = synopsis, isAdult = isAdult
    )

    @Test
    fun `detail defaults keep catalog metadata and adult flag`() {
        val catalog = novel(
            "Ongoing", listOf("Fantasy", "Mature"), "Real Author",
            "Real synopsis.", isAdult = true, rating = 4.5, year = 2020
        )
        val detail = novel(
            "Unknown", listOf("Novel"), "Unknown",
            "Novel dari LightNovelsTranslations, dibaca langsung " +
                "dari sumbernya.",
            isAdult = false
        )
        val merged = mergeNovelDetail(catalog, detail)
        assertEquals("Ongoing", merged.status)
        assertEquals(listOf("Fantasy", "Mature"), merged.genres)
        assertEquals("Real Author", merged.author)
        assertEquals("Real synopsis.", merged.synopsis)
        assertTrue(merged.isAdult)
        assertEquals(4.5, merged.rating, 0.0)
        assertEquals(2020, merged.releaseYear)
    }

    @Test
    fun `real detail fields win over catalog`() {
        val catalog = novel(
            "Ongoing", listOf("Fantasy"), "Old", "Old synopsis.",
            isAdult = false
        )
        val detail = novel(
            "Completed", listOf("Action"), "New", "New synopsis.",
            isAdult = true
        )
        val merged = mergeNovelDetail(catalog, detail)
        assertEquals("Completed", merged.status)
        assertEquals(listOf("Action"), merged.genres)
        assertEquals("New", merged.author)
        assertEquals("New synopsis.", merged.synopsis)
        assertTrue(merged.isAdult)
    }
}
