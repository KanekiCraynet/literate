package com.literate.novel

import androidx.compose.runtime.saveable.SaverScope
import com.literate.novel.ui.components.NavigationTab
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Process-death restore of the main navigation state relies on
 * [enumSaver] round-tripping tab/sub-screen names and degrading
 * gracefully when saved state names an entry that no longer
 * exists (state written by an older build).
 */
class NavigationStateSaverTest {

    private val scope = SaverScope { true }

    @Test
    fun `tab names round trip through the saver`() {
        val saver = enumSaver(NavigationTab.entries)
        for (tab in NavigationTab.entries) {
            val saved = with(saver) { scope.save(tab) }
            assertEquals(tab.name, saved)
            assertEquals(tab, saver.restore(saved!!))
        }
    }

    @Test
    fun `sub screen names round trip through the saver`() {
        val saver = enumSaver(AppSubScreen.entries)
        for (screen in AppSubScreen.entries) {
            val saved = with(saver) { scope.save(screen) }
            assertEquals(screen, saver.restore(saved!!))
        }
    }

    @Test
    fun `overlay key prefers detail over sub screen and skips global search`() {
        assertEquals(
            "novel_abc",
            overlayKey("abc", "xyz", AppSubScreen.PRIVASI)
        )
        assertEquals("comic_xyz", overlayKey(null, "xyz", AppSubScreen.PRIVASI))
        assertEquals(
            "sub_PRIVASI",
            overlayKey(null, null, AppSubScreen.PRIVASI)
        )
        assertEquals("", overlayKey(null, null, AppSubScreen.GLOBAL_SEARCH))
        assertEquals("", overlayKey(null, null, AppSubScreen.NONE))
    }

    @Test
    fun `unknown saved name restores to the first entry`() {
        val saver = enumSaver(NavigationTab.entries)
        assertEquals(NavigationTab.BERANDA, saver.restore("TAB_YANG_SUDAH_DIHAPUS"))
    }
}
