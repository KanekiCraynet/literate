package com.literate.novel.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.literate.novel.ui.theme.LiterateTheme
import com.literate.novel.ui.theme.applyAppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Critical Compose UI tests on the JVM (Robolectric, no
 * emulator): navigation tabs, section actions, star rating
 * announcement and the theme source of truth. These run in
 * testDebugUnitTest like every other unit test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `bottom bar tabs are selectable tabs with 48dp targets`() {
        var selected: NavigationTab? = null
        composeRule.setContent {
            LiterateTheme {
                LiterateBottomBar(
                    currentTab = NavigationTab.BERANDA,
                    onTabSelected = { selected = it }
                )
            }
        }
        composeRule.onNodeWithContentDescription("Beranda")
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Komik")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(NavigationTab.KOMIK, selected)
    }

    @Test
    fun `section header trailing action is a 48dp button`() {
        var clicks = 0
        composeRule.setContent {
            LiterateTheme {
                SectionHeader(
                    title = "Koleksi",
                    trailingText = "Kelola ›",
                    onTrailingClick = { clicks++ }
                )
            }
        }
        composeRule.onNodeWithText("Kelola ›")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `star display announces the rating once`() {
        composeRule.setContent {
            LiterateTheme {
                StarDisplay(rating = 4.0)
            }
        }
        composeRule.onNodeWithContentDescription("Rating 4.0 dari 5")
            .assertExists()
    }

    @Test
    fun `material theme follows the light palette`() {
        applyAppTheme("LIGHT")
        var background: Color? = null
        composeRule.setContent {
            LiterateTheme(themeName = "LIGHT") {
                background = MaterialTheme.colorScheme.background
                Text("x")
            }
        }
        composeRule.runOnIdle {
            assertEquals(Color(0xFFF3F4F6), background)
        }
        applyAppTheme("DEFAULT")
    }

    @Test
    fun `tab role is exposed for navigation`() {
        composeRule.setContent {
            LiterateTheme {
                LiterateBottomBar(
                    currentTab = NavigationTab.PROFIL,
                    onTabSelected = {}
                )
            }
        }
        val node = composeRule.onNodeWithContentDescription("Profil")
            .fetchSemanticsNode()
        assertEquals(
            Role.Tab,
            node.config[androidx.compose.ui.semantics.SemanticsProperties.Role]
        )
    }
}
