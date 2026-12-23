package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogWindowTest {
    private val window = CatalogWindow()
    @Test
    fun `window starts at 30 and grows by 30`() {
        assertEquals(30, CATALOG_PAGE_SIZE)
        assertEquals(60, window.next(30, 90))
        assertEquals(90, window.next(60, 90))
        // Window overshot loaded rows: anchor to loaded count
        // so one tap reveals at most 30 new rows.
        assertEquals(75, window.next(60, 45))
    }

    @Test
    fun `button shows while loaded rows remain hidden`() {
        assertTrue(window.hasMore(30, 45, hasRemoteMore = false))
        assertFalse(window.hasMore(60, 45, hasRemoteMore = false))
    }

    @Test
    fun `button shows for remote page after loaded rows exhausted`() {
        assertTrue(window.hasMore(30, 30, hasRemoteMore = true))
        assertFalse(window.hasMore(30, 30, hasRemoteMore = false))
    }

    @Test
    fun `fetch only when window reaches loaded end`() {
        assertFalse(window.needsFetch(30, 45))
        assertTrue(window.needsFetch(30, 30))
        assertTrue(window.needsFetch(60, 45))
    }
}
