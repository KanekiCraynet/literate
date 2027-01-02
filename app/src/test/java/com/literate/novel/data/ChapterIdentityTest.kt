package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    // Greptile PR #84 round 2 P1: cloud position 3 of [3, 7, 9] is
    // chapter 9; storing it as currentChapter opened chapter 3.
    @Test
    fun `unresolved cloud position resumes by position not identity`() {
        val chapters = listOf(3, 7, 9).map { ComicChapter(it, "Chapter $it", "/$it") }
        assertEquals(
            9,
            ComicRepository.resolveResumeChapter(chapters, 3, isPosition = true)?.number
        )
        assertEquals(
            3,
            ComicRepository.resolveResumeChapter(chapters, 3, isPosition = false)?.number
        )
        // No chapters loaded yet: identity stays unresolved, never
        // the position masquerading as an identity.
        assertEquals(
            0 to false,
            ComicRepository.cloudProgressIdentity(null, emptyList(), cloudPosition = 3)
        )
        // Chapters loaded: position converts to identity.
        assertEquals(
            9 to true,
            ComicRepository.cloudProgressIdentity(null, chapters, cloudPosition = 3)
        )
        // A resolved local identity at the same position is kept.
        val prev = GuestStorage.ComicProgressEntry(
            comicId = "c", title = "t", coverUrl = "",
            currentChapter = 9, currentPosition = 3, totalChapters = 3,
            path = "", updatedAt = 0L, identityResolved = true
        )
        assertEquals(
            9 to true,
            ComicRepository.cloudProgressIdentity(prev, emptyList(), cloudPosition = 3)
        )
        // An unresolved local row is not reused as an identity.
        val unresolved = prev.copy(currentChapter = 0, identityResolved = false)
        assertTrue(unresolved.resumeIsPosition)
        assertEquals(3, unresolved.resumeChapterOrPosition)
        assertEquals(3, unresolved.displayChapter)
        assertEquals(
            0 to false,
            ComicRepository.cloudProgressIdentity(
                unresolved, emptyList(), cloudPosition = 3
            )
        )
        // Legacy rows (position in currentChapter, no position field)
        // also resume positionally.
        val legacy = prev.copy(currentChapter = 3, currentPosition = 0)
        assertTrue(legacy.resumeIsPosition)
        assertEquals(3, legacy.resumeChapterOrPosition)
        assertFalse(prev.resumeIsPosition)
        assertEquals(9, prev.resumeChapterOrPosition)
    }

    // CodeRabbit PR #153: a 1..N permutation is only a legacy
    // identity contract for MangaSusuku (ms_ch_ paths).
    // Keiyoushi/KomikIndo sort volume-prefixed labels by volume
    // before numbering, so preserving their numbers retargets
    // saved progress; they keep positional renumbering in
    // chapter-label order.
    @Test
    fun `volume prefixed decimal labels renumber positionally outside mangasusuku`() {
        fun rows(prefix: String) = listOf(
            ComicChapter(1, "Vol 1 Chapter 2", "${prefix}vol1-ch2"),
            ComicChapter(2, "Vol 2 Chapter 1.5", "${prefix}vol2-ch15"),
            ComicChapter(3, "Vol 2 Chapter 1", "${prefix}vol2-ch1")
        )
        val positional = ComicRepository.sanitizeChapters(
            rows("https://komikindo.example/")
        )
        assertEquals(
            listOf("Vol 2 Chapter 1", "Vol 2 Chapter 1.5", "Vol 1 Chapter 2"),
            positional.map { it.title }
        )
        assertEquals(listOf(1, 2, 3), positional.map { it.number })
        // Saved identity 1 still selects the historical chapter.
        assertEquals(
            "Vol 2 Chapter 1",
            ComicRepository.resolveResumeChapter(
                positional, 1, isPosition = false
            )?.title
        )
        // MangaSusuku saved identities are the historical
        // sanitized rank, not raw provider numbers sorted by
        // volume: saved 1 selects Vol 2 Chapter 1.
        val legacy = ComicRepository.sanitizeChapters(rows("ms_ch_"))
        assertEquals(
            listOf("Vol 2 Chapter 1", "Vol 2 Chapter 1.5", "Vol 1 Chapter 2"),
            legacy.map { it.title }
        )
        assertEquals(listOf(1, 2, 3), legacy.map { it.number })
        assertEquals(listOf(1, 2, 3), legacy.map { it.position })
        assertEquals(
            "Vol 2 Chapter 1",
            ComicRepository.resolveResumeChapter(
                legacy, 1, isPosition = false
            )?.title
        )
    }

    // CodeRabbit PR #153: adding a decimal chapter on refresh
    // must not renumber existing DoujinDesu chapters; resume of
    // saved chapter 11 opens chapter 11, by identity and by the
    // stored chapter path.
    @Test
    fun `doujin refresh adding decimal keeps saved chapter identity`() {
        fun chapters(vararg values: Double) =
            ComicRepository.sanitizeChapters(
                DoujinDesuApi.orderChapters(
                    values.map { value ->
                        val label = if (value == value.toInt().toDouble()) {
                            value.toInt().toString()
                        } else {
                            value.toString()
                        }
                        value to ComicChapter(
                            value.toInt(), "Chapter $label", "dd_ch_$label"
                        )
                    }
                )
            )
        val before = chapters(10.0, 11.0, 12.0)
        assertEquals(listOf(10, 11, 12), before.map { it.number })
        val after = chapters(10.0, 11.0, 12.0, 12.5)
        assertEquals(
            listOf("Chapter 10", "Chapter 11", "Chapter 12", "Chapter 12.5"),
            after.map { it.title }
        )
        assertEquals(listOf(10, 11, 12), after.take(3).map { it.number })
        assertEquals(after.size, after.map { it.number }.distinct().size)
        assertEquals(listOf(1, 2, 3, 4), after.map { it.position })
        // Pre-fix saved progress (identity only, no path).
        assertEquals(
            "Chapter 11",
            ComicRepository.resolveResumeChapter(
                after, 11, isPosition = false
            )?.title
        )
        // Stored path wins even if the identity was renumbered.
        assertEquals(
            "Chapter 11",
            ComicRepository.resolveResumeChapter(
                after, 2, isPosition = false, chapterPath = "dd_ch_11"
            )?.title
        )
        // A duplicate chapter number also leaves 11 untouched.
        val duplicated = ComicRepository.sanitizeChapters(
            DoujinDesuApi.orderChapters(
                listOf(
                    10.0 to ComicChapter(10, "Chapter 10", "dd_ch_10"),
                    11.0 to ComicChapter(11, "Chapter 11", "dd_ch_11"),
                    11.0 to ComicChapter(11, "Chapter 11", "dd_ch_11b"),
                    12.0 to ComicChapter(12, "Chapter 12", "dd_ch_12")
                )
            )
        )
        assertEquals(
            "dd_ch_11",
            ComicRepository.resolveResumeChapter(
                duplicated, 11, isPosition = false
            )?.path
        )
        assertEquals(
            duplicated.size,
            duplicated.map { it.number }.distinct().size
        )
    }

    @Test
    fun `doujin provider order survives numberless titles`() {
        val chapters = ComicRepository.sanitizeChapters(
            listOf(
                ComicChapter(1, "Prolog", "dd_ch_1"),
                ComicChapter(2, "Chapter 2", "dd_ch_2"),
                ComicChapter(3, "Chapter 3", "dd_ch_3")
            )
        )
        assertEquals(
            listOf("Prolog", "Chapter 2", "Chapter 3"),
            chapters.map { it.title }
        )
        assertEquals(listOf(1, 2, 3), chapters.map { it.number })
        assertEquals(listOf(1, 2, 3), chapters.map { it.position })
    }
}
