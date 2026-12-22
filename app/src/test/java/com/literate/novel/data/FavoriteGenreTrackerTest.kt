package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the 22 Dec 2026 god-object split:
 * normalizeGenreLabel moved from NovelRepository into
 * FavoriteGenreTracker and must keep its exact mapping, since
 * favorite-genre scoring and cloud profile labels depend on it.
 */
class FavoriteGenreTrackerTest {

    @Test
    fun `language labels normalize to blank`() {
        for (raw in listOf("Bahasa Indonesia", "english", "Semua", " all ")) {
            assertEquals("", FavoriteGenreTracker.normalizeGenreLabel(raw))
        }
    }

    @Test
    fun `indonesian genres map to english labels`() {
        assertEquals("Action", FavoriteGenreTracker.normalizeGenreLabel("aksi"))
        assertEquals("Romance", FavoriteGenreTracker.normalizeGenreLabel("Romansa"))
        assertEquals(
            "Martial Arts",
            FavoriteGenreTracker.normalizeGenreLabel("seni bela diri")
        )
        assertEquals("Sci-Fi", FavoriteGenreTracker.normalizeGenreLabel("Fiksi Ilmiah"))
    }

    @Test
    fun `unknown genre passes through trimmed`() {
        assertEquals("Cyberpunk", FavoriteGenreTracker.normalizeGenreLabel(" Cyberpunk "))
        assertEquals("", FavoriteGenreTracker.normalizeGenreLabel("  "))
    }
}
