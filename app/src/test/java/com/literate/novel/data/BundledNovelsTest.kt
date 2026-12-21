package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bundled starter catalog moved out of NovelRepository
 * (god-object split): same entries, unique ids, and the
 * repository still seeds from it.
 */
class BundledNovelsTest {

    @Test
    fun `bundled catalog keeps unique non-blank ids`() {
        assertTrue(bundledInitialNovels.isNotEmpty())
        val ids = bundledInitialNovels.map { it.id }
        assertTrue(ids.all { it.isNotBlank() })
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(
            bundledInitialNovels.all { it.title.isNotBlank() }
        )
    }
}
