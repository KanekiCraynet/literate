package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogWindowTest {
    @Test
    fun `window starts at 30 and grows by 30`() {
        assertEquals(30, CatalogWindow.PAGE_SIZE)
        assertEquals(60, CatalogWindow.next(30, 90))
        assertEquals(90, CatalogWindow.next(60, 90))
        // Window overshot loaded rows: anchor to loaded count
        // so one tap reveals at most 30 new rows.
        assertEquals(75, CatalogWindow.next(60, 45))
    }

    @Test
    fun `button shows while loaded rows remain hidden`() {
        assertTrue(CatalogWindow.hasMore(30, 45, hasRemoteMore = false))
        assertFalse(CatalogWindow.hasMore(60, 45, hasRemoteMore = false))
    }

    @Test
    fun `button shows for remote page after loaded rows exhausted`() {
        assertTrue(CatalogWindow.hasMore(30, 30, hasRemoteMore = true))
        assertFalse(CatalogWindow.hasMore(30, 30, hasRemoteMore = false))
    }

    @Test
    fun `fetch only when window reaches loaded end`() {
        assertFalse(CatalogWindow.needsFetch(30, 45))
        assertTrue(CatalogWindow.needsFetch(30, 30))
        assertTrue(CatalogWindow.needsFetch(60, 45))
    }
}
