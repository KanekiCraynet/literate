package com.literate.novel.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect

private val DarkColorScheme = darkColorScheme(
    primary = MintPrimary,
    onPrimary = BgDark,
    primaryContainer = MintDark,
    onPrimaryContainer = MintPrimary,
    secondary = MintSecondary,
    onSecondary = BgDark,
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = CardDark,
    onSurfaceVariant = TextSecondary,
    outline = CardBorder
)

@Composable
fun LiterateTheme(
    themeName: String = "DEFAULT",
    content: @Composable () -> Unit
) {
    // Transitional global palette. MainActivity applies the initial theme
    // before setContent; this keeps cloud/reset changes in sync.
    SideEffect { applyAppTheme(themeName) }
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}

