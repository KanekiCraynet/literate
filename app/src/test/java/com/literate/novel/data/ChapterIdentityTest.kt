package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterIdentityTest {
    private fun item(id: String, title: String) = ComicItem(
        id = id, title = title, type = ComicType.MANGA, path = "",
        coverUrl = "", status = "Ongoing", genres = emptyList()
    )

    @Test
    fun `different work never lends chapters`() {
        val candidates = listOf(item("md_1", "Solo Leveling"), item("md_2", "One Piece"))
        assertNull(
            ComicRepository.pickChapterSourceMatch(
                "Tower of God", listOf("Tower of God"), candidates
            )
        )
    }

    @Test
    fun `same work matches by title`() {
        val candidates = listOf(item("md_1", "Solo Leveling"), item("md_2", "Tower of God"))
        assertEquals(
            "md_2",
            ComicRepository.pickChapterSourceMatch(
                "Tower of God", listOf("Tower of God"), candidates
            )?.id
        )
    }

    @Test
    fun `different episode never lends chapters`() {
        val candidates = listOf(
            item("bk_1", "Umineko no Naku Koro ni Episode 1"),
            item("bk_8", "Umineko no Naku Koro ni Episode 8")
        )
        assertEquals(
            "bk_8",
            ComicRepository.pickChapterSourceMatch(
                "Umineko no Naku Koro ni Episode 8",
                listOf("Umineko no Naku Koro ni"),
                candidates
            )?.id
        )
        assertNull(
            ComicRepository.pickChapterSourceMatch(
                "Umineko no Naku Koro ni Episode 8",
                listOf("Umineko no Naku Koro ni"),
                listOf(candidates[0])
            )
        )
    }

    @Test
    fun `unrelated detail cannot match itself`() {
        // Returned detail Solo Leveling with alternativeTitle Solo
        // Leveling must not satisfy a Tower of God request: trusted
        // aliases come only from the requested title.
        assertNull(
            ComicRepository.pickChapterSourceMatch(
                "Tower of God", listOf("Tower of God"),
                listOf(item("ms_x", "Solo Leveling"))
            )
        )
    }

    @Test
    fun `umineko candidate must be umineko`() {
        val candidates = listOf(item("bk_1", "Higurashi no Naku Koro ni"))
        assertNull(
            ComicRepository.pickChapterSourceMatch(
                "Umineko no Naku Koro ni",
                listOf("Umineko no Naku Koro ni"),
                candidates.filter { it.title.contains("Umineko", ignoreCase = true) }
            )
        )
    }
}
