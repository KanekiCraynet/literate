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
        assertEquals(
            SearchAliasHelper.normalize("α'ς"),
            SearchAliasHelper.normalize("Α'Σ")
        )
        assertEquals("οσ α", SearchAliasHelper.normalize("ΟΣ'Α"))
        assertEquals(
            SearchAliasHelper.normalize("οσ'α"),
            SearchAliasHelper.normalize("ΟΣ'Α")
        )
        assertEquals("中σ", SearchAliasHelper.normalize("中Σ"))
        assertEquals(
            SearchAliasHelper.normalize("中σ"),
            SearchAliasHelper.normalize("中Σ")
        )
        // Combining marks are not \p{L}/\p{N} and become spaces.
        assertEquals("a b", SearchAliasHelper.normalize("a\u0345b"))
        assertEquals(
            1040,
            SearchAliasHelper.scoreTitleMatch("a\u0345b", listOf("a b"))
        )
        // Modifier letters are \p{L} and stay.
        assertEquals("a\u02b9b", SearchAliasHelper.normalize("a\u02b9b"))
        // Alphabetic marks (Devanagari Mc, Thai Mn) split
        // like the Kotlin \p{L}/\p{N} pattern did.
        assertEquals("द व", SearchAliasHelper.normalize("देव"))
        assertEquals(
            1040,
            SearchAliasHelper.scoreTitleMatch("देव", listOf("द व"))
        )
        assertEquals("a b", SearchAliasHelper.normalize("a\u0e31b"))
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
        // Android \d is Unicode Nd: fullwidth episodes
        // keep distinct group keys.
        assertEquals(
            "umineko no naku koro ni episode １",
            SearchAliasHelper.canonicalGroupKey("Umineko Episode １")
        )
        assertEquals(
            "umineko no naku koro ni episode ２",
            SearchAliasHelper.canonicalGroupKey("Umineko Episode ２")
        )
    }

    @Test
    fun aliasesAcronymAndScores() {
        val aliases = SearchAliasHelper.getCuratedAliases("solo leveling")
        assertTrue(aliases.contains("ore dake level up na ken"))
        assertTrue(aliases.contains("solo leveling"))
        assertEquals(emptyList<String>(), SearchAliasHelper.getCuratedAliases(""))
        // No word boundary between CJK and Latin on Android,
        // so the embedded alias does not expand.
        assertEquals(
            listOf("新solo leveling版"),
            SearchAliasHelper.getCuratedAliases("新solo leveling版")
        )
        assertTrue(
            SearchAliasHelper.getCuratedAliases("新 solo leveling 版")
                .contains("ore dake level up na ken")
        )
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

    @Test
    fun emptyResultsAndPartialBonus() {
        // Zero-field framed result is legitimate, not a rejection.
        assertTrue(RustSearch().curatedAliases("").isEmpty())
        assertTrue(
            RustSearch().rankBatch(emptyList(), emptyList(), listOf("x")).isEmpty()
        )
        // Partial-word fallback carries no primary bonus
        // (Kotlin parity): 1 of 2 words matched = 60, and a
        // weak 2-of-5 match stays below the 60 cutoff at 48.
        assertEquals(
            60,
            SearchAliasHelper.scoreTitleMatch("Alpha Beta", listOf("alpha gamma"))
        )
        assertEquals(
            48,
            SearchAliasHelper.scoreTitleMatch(
                "Mother", listOf("the beginning after the end")
            )
        )
    }
}
