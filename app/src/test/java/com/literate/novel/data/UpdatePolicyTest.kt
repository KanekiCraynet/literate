package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {

    @Test
    fun `updater reads fork releases, not upstream`() {
        assertEquals(
            "https://api.github.com/repos/KanekiCraynet/literate/releases/latest",
            UpdatePolicy.LATEST_RELEASE_API
        )
    }

    @Test
    fun `cleanVersion strips tag prefix and suffix`() {
        assertEquals("1.3.1", UpdatePolicy.cleanVersion("v1.3.1"))
        assertEquals("1.3.1", UpdatePolicy.cleanVersion(" V1.3.1 "))
        assertEquals("1.3.1", UpdatePolicy.cleanVersion("v1.3.1-beta"))
        assertEquals("", UpdatePolicy.cleanVersion("v"))
    }

    @Test
    fun `split release is newer than last universal-only release`() {
        // v1.3.0 universal-only -> v1.3.1 split: versionName comparison
        // must offer the update regardless of per-ABI versionCode.
        assertTrue(UpdatePolicy.isNewerVersion("1.3.1", "1.3.0"))
        assertTrue(UpdatePolicy.isNewerVersion("1.3.1", "1.2.5"))
        assertTrue(UpdatePolicy.isNewerVersion("1.4.0", "1.3.9"))
        assertTrue(UpdatePolicy.isNewerVersion("2.0.0", "1.9.9"))
    }

    @Test
    fun `same or older version is not an update`() {
        assertFalse(UpdatePolicy.isNewerVersion("1.3.1", "1.3.1"))
        assertFalse(UpdatePolicy.isNewerVersion("1.3.0", "1.3.1"))
        assertFalse(UpdatePolicy.isNewerVersion("1.2.5", "1.3.0"))
    }

    @Test
    fun `malformed remote version never wins`() {
        assertFalse(UpdatePolicy.isNewerVersion("", "1.3.0"))
        assertFalse(UpdatePolicy.isNewerVersion("abc", "1.3.0"))
    }
}
