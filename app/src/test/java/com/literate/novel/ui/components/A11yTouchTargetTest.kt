package com.literate.novel.ui.components

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.literate.novel.ui.dialogs.RatingDialog
import com.literate.novel.ui.screens.BantuanScreen
import com.literate.novel.ui.screens.BerandaScreen
import com.literate.novel.ui.screens.GlobalSearchScreen
import com.literate.novel.ui.theme.LiterateTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A11y regression for the controls fixed in the remaining-screens
 * ViewModel migration: chips, tabs, back links and aspect-rating
 * stars must expose a role/selection and a 48dp touch target.
 * Runs on the JVM (Robolectric) like ComposeUiTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class A11yTouchTargetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `beranda genre chip is a 48dp button`() {
        var genre: String? = null
        composeRule.setContent {
            LiterateTheme {
                BerandaScreen(onGenreClick = { genre = it })
            }
        }
        composeRule.onNodeWithText("Fantasy")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("Fantasy", genre)
    }

    @Test
    fun `global search scope tabs are selected 48dp tabs`() {
        var scope: String? = null
        composeRule.setContent {
            LiterateTheme {
                GlobalSearchScreen(
                    query = "",
                    onQueryChange = {},
                    scopeFilter = "Semua",
                    onScopeFilterChange = { scope = it },
                    onBackClick = {},
                    onNovelClick = {},
                    onComicClick = {}
                )
            }
        }
        composeRule.onNodeWithText("Semua")
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Novel")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("Novel", scope)
    }

    @Test
    fun `bantuan back link and faq row are 48dp buttons`() {
        var backs = 0
        composeRule.setContent {
            LiterateTheme {
                BantuanScreen(onBackClick = { backs++ })
            }
        }
        composeRule.onNodeWithText("‹ Kembali")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, backs)
        // FAQ rows sit below the fold of the LazyColumn.
        repeat(3) {
            composeRule.onRoot().performTouchInput { swipeUp() }
        }
        composeRule.onNodeWithText(
            "Bagaimana cara menyimpan novel ke koleksi pribadi?",
            substring = true
        ).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `aspect rating stars are labeled 48dp radio buttons`() {
        composeRule.setContent {
            LiterateTheme {
                RatingDialog(
                    novelTitle = "Judul",
                    onDismiss = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        composeRule.onNodeWithContentDescription(
            "3 Bintang untuk Alur Cerita"
        )
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithContentDescription(
            "3 Bintang untuk Alur Cerita"
        ).assertIsSelected()
    }
}
