package com.literate.novel.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect

/**
 * MaterialTheme is the source of truth for components that read
 * [MaterialTheme.colorScheme]: the scheme is rebuilt from the
 * active palette on every recomposition, so a theme change
 * (DEFAULT/MIDNIGHT/EMERALD/LIGHT) reaches Material components
 * too. It used to be a top-level `val` captured from the initial
 * palette, so Material components stayed on the default dark
 * scheme whatever theme the user picked. The palette globals in
 * Color.kt remain the transitional token store the screens read
 * directly; both now derive from the same values.
 */
internal fun literateColorScheme(themeName: String): ColorScheme =
    if (themeName.equals("LIGHT", ignoreCase = true)) {
        lightColorScheme(
            // Dark on-colours: BgDark is near-white in LIGHT and
            // MintPrimary teal on light grey is ~3:1, both below
            // 4.5:1 for normal text on Material buttons.
            primary = MintPrimary,
            onPrimary = TextPrimary,
            primaryContainer = MintDark,
            onPrimaryContainer = TextPrimary,
            secondary = MintSecondary,
            onSecondary = TextPrimary,
            background = BgDark,
            onBackground = TextPrimary,
            surface = SurfaceDark,
            onSurface = TextPrimary,
            surfaceVariant = CardDark,
            onSurfaceVariant = TextSecondary,
            outline = CardBorder
        )
    } else {
        darkColorScheme(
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
    }

@Composable
fun LiterateTheme(
    themeName: String = "DEFAULT",
    content: @Composable () -> Unit
) {
    // Transitional global palette. MainActivity applies the initial theme
    // before setContent; this keeps cloud/reset changes in sync.
    // Reading the palette globals while building the scheme below
    // subscribes this composition to them, so the SideEffect
    // mutation recomposes with the new scheme.
    SideEffect { applyAppTheme(themeName) }
    MaterialTheme(
        colorScheme = literateColorScheme(themeName),
        content = content
    )
}
