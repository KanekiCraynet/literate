package com.literate.novel.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
            // On-colours for the darkened LIGHT fills are white:
            // TextPrimary (111827) on MintPrimary is 3.17:1 and
            // BgDark is near-white; white is 5.59:1 on primary,
            // 5.93:1 on secondary, 7.09:1 on tertiary.
            primary = MintPrimary,
            onPrimary = OnMintPrimary,
            primaryContainer = MintDark,
            onPrimaryContainer = TextPrimary,
            secondary = MintSecondary,
            onSecondary = OnMintSecondary,
            tertiary = GoldStar,
            onTertiary = Color.White,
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
            onPrimary = OnMintPrimary,
            primaryContainer = MintDark,
            onPrimaryContainer = MintPrimary,
            secondary = MintSecondary,
            onSecondary = OnMintSecondary,
            tertiary = GoldStar,
            onTertiary = BgDark,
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
        typography = literateTypography,
        shapes = literateShapes,
        content = content
    )
}

/**
 * Midnight Library type scale. No bundled Inter/Lora (APK size on
 * low-RAM devices): UI uses the system sans, which tracks Inter's
 * proportions closely; the reader opts into FontFamily.Serif for
 * the editorial voice. Tight tracking on display sizes, generous
 * line height on body text.
 */
internal val literateTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.4).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp, lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.5.sp
    )
)

/** One radius family everywhere: 12 chips/covers, 14 controls, 18 cards. */
internal val literateShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(18.dp)
)
