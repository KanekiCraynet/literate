package com.literate.novel.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

// Midnight Library (DEFAULT): charcoal shelf, mint accent,
// amber secondary. Initial values match the DEFAULT branch of
// applyAppTheme so the first frame is already on-palette.
var BgDark by mutableStateOf(Color(0xFF0B0E10))
var SurfaceDark by mutableStateOf(Color(0xFF10161A))
var CardDark by mutableStateOf(Color(0xFF141C21))
var CardDarkSecondary by mutableStateOf(Color(0xFF1B252C))
var CardBorder by mutableStateOf(Color(0xFF26333B))
var InputBg by mutableStateOf(Color(0xFF182228))

var MintPrimary by mutableStateOf(Color(0xFF63E6BE))
var MintSecondary by mutableStateOf(Color(0xFFE8B34B))
var MintAccent by mutableStateOf(Color(0xFF63E6BE))
var MintDark by mutableStateOf(Color(0xFF12332A))

// Foreground for text/icons on a MintPrimary/MintSecondary fill.
// Dark themes use bright fills (black is >10:1); LIGHT darkens
// the fills so mint text passes on light surfaces, which drops
// black-on-mint to 3.76:1, so LIGHT flips these to white
// (5.59:1 on MintPrimary, 5.93:1 on MintSecondary). Hardcoded
// Color.Black/BgDark on a mint fill is a LIGHT contrast bug.
var OnMintPrimary by mutableStateOf(Color.Black)
var OnMintSecondary by mutableStateOf(Color.Black)

var CyanAccent by mutableStateOf(Color(0xFF63E6BE))
// Theme-aware: the bright amber is 1.91:1 on LIGHT white
// (filled stars and rating text); LIGHT uses a dark amber.
var GoldStar by mutableStateOf(Color(0xFFE8B34B))

var TextPrimary by mutableStateOf(Color(0xFFF2F5F3))
var TextSecondary by mutableStateOf(Color(0xFFA8B5B0))
var TextMuted by mutableStateOf(Color(0xFF84948E))
var TextLightTeal by mutableStateOf(Color(0xFF63E6BE))

var ButtonDarkBg by mutableStateOf(Color(0xFF1E2A31))
var ButtonDarkBorder by mutableStateOf(Color(0xFF2E3D46))
var DividerDark by mutableStateOf(Color(0xFF1E2A31))

fun applyAppTheme(themeName: String) {
    when (themeName.uppercase()) {
        "MIDNIGHT" -> {
            BgDark = Color(0xFF090F1D)
            SurfaceDark = Color(0xFF10182B)
            CardDark = Color(0xFF131D33)
            CardDarkSecondary = Color(0xFF1A2642)
            CardBorder = Color(0xFF243356)
            InputBg = Color(0xFF1A2540)
            MintPrimary = Color(0xFF7DD3FC)
            MintSecondary = Color(0xFF93C5FD)
            OnMintPrimary = Color.Black
            OnMintSecondary = Color.Black
            GoldStar = Color(0xFFE8B34B)
            MintAccent = Color(0xFF7DD3FC)
            MintDark = Color(0xFF1A2540)
            CyanAccent = Color(0xFF60A5FA)
            TextPrimary = Color(0xFFF8FAFC)
            TextSecondary = Color(0xFF94A3B8)
            // 4.60-5.87:1 on MIDNIGHT surfaces (was 3.15-4.02).
            TextMuted = Color(0xFF7E90A8)
            TextLightTeal = Color(0xFF7DD3FC)
            ButtonDarkBg = Color(0xFF1E293B)
            ButtonDarkBorder = Color(0xFF334155)
            DividerDark = Color(0xFF1E293B)
        }
        "EMERALD" -> {
            BgDark = Color(0xFF06110E)
            SurfaceDark = Color(0xFF0B1C17)
            CardDark = Color(0xFF0F241E)
            CardDarkSecondary = Color(0xFF153129)
            CardBorder = Color(0xFF1F4238)
            InputBg = Color(0xFF142D26)
            MintPrimary = Color(0xFF6EE7B7)
            MintSecondary = Color(0xFF5EEAD4)
            OnMintPrimary = Color.Black
            OnMintSecondary = Color.Black
            GoldStar = Color(0xFFE8B34B)
            MintAccent = Color(0xFF6EE7B7)
            MintDark = Color(0xFF142D26)
            CyanAccent = Color(0xFF34D399)
            TextPrimary = Color(0xFFF0FDF4)
            TextSecondary = Color(0xFFA7F3D0)
            TextMuted = Color(0xFF6EE7B7)
            TextLightTeal = Color(0xFF5EEAD4)
            ButtonDarkBg = Color(0xFF16352C)
            ButtonDarkBorder = Color(0xFF244F42)
            DividerDark = Color(0xFF18362D)
        }
        "LIGHT" -> {
            // Mint/muted darkened for >=4.5:1 text contrast on
            // every LIGHT surface incl. CardDarkSecondary/InputBg
            // (mint 0A7568: 4.51-5.59, muted 596273: 4.96-6.14),
            // so MintPrimary text itself passes in LIGHT. Labels
            // ON a mint fill use OnMintPrimary (white, 5.59:1);
            // black on that fill would be 3.76:1.
            BgDark = Color(0xFFF3F4F6)
            SurfaceDark = Color(0xFFFFFFFF)
            CardDark = Color(0xFFFFFFFF)
            CardDarkSecondary = Color(0xFFE5E7EB)
            CardBorder = Color(0xFFD1D5DB)
            InputBg = Color(0xFFE5E7EB)
            MintPrimary = Color(0xFF0A7568)
            MintSecondary = Color(0xFF0369A1)
            OnMintPrimary = Color.White
            OnMintSecondary = Color.White
            // 7.09:1 on white, 5.73:1 on InputBg grey.
            GoldStar = Color(0xFF92400E)
            MintAccent = Color(0xFF0A7568)
            MintDark = Color(0xFFE5E7EB)
            CyanAccent = Color(0xFF0369A1)
            TextPrimary = Color(0xFF111827)
            TextSecondary = Color(0xFF4B5563)
            TextMuted = Color(0xFF596273)
            TextLightTeal = Color(0xFF0369A1)
            ButtonDarkBg = Color(0xFFE5E7EB)
            ButtonDarkBorder = Color(0xFFD1D5DB)
            DividerDark = Color(0xFFE5E7EB)
        }
        else -> {
            // DEFAULT and unknown names: Midnight Library.
            BgDark = Color(0xFF0B0E10)
            SurfaceDark = Color(0xFF10161A)
            CardDark = Color(0xFF141C21)
            CardDarkSecondary = Color(0xFF1B252C)
            CardBorder = Color(0xFF26333B)
            InputBg = Color(0xFF182228)
            MintPrimary = Color(0xFF63E6BE)
            MintSecondary = Color(0xFFE8B34B)
            OnMintPrimary = Color.Black
            OnMintSecondary = Color.Black
            GoldStar = Color(0xFFE8B34B)
            MintAccent = Color(0xFF63E6BE)
            MintDark = Color(0xFF12332A)
            CyanAccent = Color(0xFF63E6BE)
            TextPrimary = Color(0xFFF2F5F3)
            TextSecondary = Color(0xFFA8B5B0)
            TextMuted = Color(0xFF84948E)
            TextLightTeal = Color(0xFF63E6BE)
            ButtonDarkBg = Color(0xFF1E2A31)
            ButtonDarkBorder = Color(0xFF2E3D46)
            DividerDark = Color(0xFF1E2A31)
        }
    }
}
