package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Rust core in `native/htmltext/src/search.rs` is the only
 * search ranking/dedupe implementation. These cases pin the
 * semantics the deleted Kotlin version had (stemming, episode
 * suffix, score tiers, genre token boundaries) through the
 * real JNI path on the host library.
 */
@RunWith(RobolectricTestRunner::class)
class RustSearchParityTest {
    @Test
    fun normalizeAndKeys() {
        assertEquals("re zero kara hajimeru", SearchAliasHelper.normalize("  Re:Zero  Kara-Hajimeru! "))
        assertEquals("", SearchAliasHelper.normalize("!!!"))
        // Final sigma across the case-ignorable apostrophe:
        // uppercase and lowercase forms must agree.
        assertEquals("ασ το", SearchAliasHelper.normalize("ΑΣ'ΤΟ"))
        assertEquals(
            SearchAliasHelper.normalize("ασ'το"),
            SearchAliasHelper.normalize("ΑΣ'ΤΟ")
        )
        assertEquals("α ς", SearchAliasHelper.normalize("Α'Σ"))
        assertEquals("οσ α", SearchAliasHelper.normalize("ΟΣ'Α"))
        assertEquals("中σ", SearchAliasHelper.normalize("中Σ"))
        // Combining marks are not \p{L}/\p{N} and become spaces.
        assertEquals("a b", SearchAliasHelper.normalize("a\u0345b"))
        assertEquals("ore dake level up na ken", SearchAliasHelper.canonicalKey("Solo Leveling"))
        assertEquals(
            "heroe episode 12",
            SearchAliasHelper.canonicalGroupKey("The Heroes Episode 12")
        )
        assertEquals(
            "ore dake level up na ken episode 3",
            SearchAliasHelper.canonicalGroupKey("Solo Leveling Episode 3")
        )
        assertEquals(
            "kusuriya no hitorigoto",
            SearchAliasHelper.canonicalGroupKey("The Apothecary Diaries")
        )
    }

    @Test
    fun aliasesAcronymAndScores() {
        val aliases = SearchAliasHelper.getCuratedAliases("solo leveling")
        assertTrue(aliases.contains("ore dake level up na ken"))
        assertTrue(aliases.contains("solo leveling"))
        assertEquals(emptyList<String>(), SearchAliasHelper.getCuratedAliases(""))
        assertTrue(SearchAliasHelper.matchesAcronym("Attack on Titan", "aot"))
        assertFalse(SearchAliasHelper.matchesAcronym("Solo", "sl"))
        assertEquals(
            1040,
            SearchAliasHelper.scoreTitleMatch("Solo Leveling", listOf("solo leveling"))
        )
        assertEquals(
            820,
            SearchAliasHelper.scoreTitleMatch(
                "Solo Leveling Ragnarok", listOf("x", "solo leveling")
            )
        )
        assertEquals(
            0,
            SearchAliasHelper.scoreTitleMatch("Nothing Alike", listOf("solo leveling"))
        )
    }

    @Test
    fun rankBatch() {
        val ranked = RustSearch().rankBatch(
            titles = listOf("Solo Leveling", "Other: Title"),
            genres = listOf(listOf("Action"), emptyList()),
            variants = listOf("solo leveling")
        )
        assertEquals(1040, ranked[0].score)
        assertEquals("ore dake level up na ken", ranked[0].groupKey)
        assertEquals(0, ranked[1].score)
    }
}
