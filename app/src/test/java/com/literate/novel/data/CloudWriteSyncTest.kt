package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for the cloud write path extracted from
 * SupabaseSync into CloudWriteSync (23 Dec 2026): saved-order key
 * parsing must keep the exact pre-move semantics, including the
 * device-local legacy entries that never reach the cloud.
 */
class CloudWriteSyncTest {

    @Test
    fun `order key parses comic and novel prefixes`() {
        assertEquals(
            "comic" to "abc-123",
            parseCollectionOrderKey("c_abc-123")
        )
        assertEquals(
            "novel" to "xyz",
            parseCollectionOrderKey("n_xyz")
        )
        // Ids may themselves contain the separator characters.
        assertEquals(
            "comic" to "a_b_c",
            parseCollectionOrderKey("c_a_b_c")
        )
    }

    @Test
    fun `order key rejects unknown blank and legacy entries`() {
        assertNull(parseCollectionOrderKey("x_abc"))
        assertNull(parseCollectionOrderKey("c_"))
        assertNull(parseCollectionOrderKey("n_"))
        assertNull(parseCollectionOrderKey(""))
        assertNull(parseCollectionOrderKey("c"))
        assertNull(
            parseCollectionOrderKey("c_legacy_offline__1")
        )
        assertNull(
            parseCollectionOrderKey("n_legacy_offline__1")
        )
    }
}
