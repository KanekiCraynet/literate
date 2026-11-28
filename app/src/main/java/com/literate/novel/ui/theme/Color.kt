package com.literate.novel.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

// Reactive app theme palette — updates live when user changes theme in Pengaturan
var BgDark by mutableStateOf(Color(0xFF000000))
var SurfaceDark by mutableStateOf(Color(0xFF0F0F16))
var CardDark by mutableStateOf(Color(0xFF12121A))
var CardDarkSecondary by mutableStateOf(Color(0xFF181824))
var CardBorder by mutableStateOf(Color(0xFF20202C))
var InputBg by mutableStateOf(Color(0xFF1B1B26))

var MintPrimary by mutableStateOf(Color(0xFFD4FFF6))
var MintSecondary by mutableStateOf(Color(0xFF9EF5FF))
var MintAccent by mutableStateOf(Color(0xFFD4FFF6))
var MintDark by mutableStateOf(Color(0xFF1B1B26))

var CyanAccent by mutableStateOf(Color(0xFF9EF5FF))
val GoldStar = Color(0xFFF5B841)

var TextPrimary by mutableStateOf(Color(0xFFF9FAFB))
var TextSecondary by mutableStateOf(Color(0xFFA1A1AA))
var TextMuted by mutableStateOf(Color(0xFF71717A))
var TextLightTeal by mutableStateOf(Color(0xFF9EF5FF))

var ButtonDarkBg by mutableStateOf(Color(0xFF232330))
var ButtonDarkBorder by mutableStateOf(Color(0xFF2E2E3E))
var DividerDark by mutableStateOf(Color(0xFF1E1E2A))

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
            MintAccent = Color(0xFF7DD3FC)
            MintDark = Color(0xFF1A2540)
            CyanAccent = Color(0xFF60A5FA)
            TextPrimary = Color(0xFFF8FAFC)
            TextSecondary = Color(0xFF94A3B8)
            TextMuted = Color(0xFF64748B)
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
            BgDark = Color(0xFFF3F4F6)
            SurfaceDark = Color(0xFFFFFFFF)
            CardDark = Color(0xFFFFFFFF)
            CardDarkSecondary = Color(0xFFE5E7EB)
            CardBorder = Color(0xFFD1D5DB)
            InputBg = Color(0xFFE5E7EB)
            MintPrimary = Color(0xFF0D9488)
            MintSecondary = Color(0xFF0284C7)
            MintAccent = Color(0xFF0D9488)
            MintDark = Color(0xFFE5E7EB)
            CyanAccent = Color(0xFF0284C7)
            TextPrimary = Color(0xFF111827)
            TextSecondary = Color(0xFF4B5563)
            TextMuted = Color(0xFF6B7280)
            TextLightTeal = Color(0xFF0284C7)
            ButtonDarkBg = Color(0xFFE5E7EB)
            ButtonDarkBorder = Color(0xFFD1D5DB)
            DividerDark = Color(0xFFE5E7EB)
        }
        else -> { // AMOLED
            BgDark = Color(0xFF000000)
            SurfaceDark = Color(0xFF0F0F16)
            CardDark = Color(0xFF12121A)
            CardDarkSecondary = Color(0xFF181824)
            CardBorder = Color(0xFF20202C)
            InputBg = Color(0xFF1B1B26)
            MintPrimary = Color(0xFFD4FFF6)
            MintSecondary = Color(0xFF9EF5FF)
            MintAccent = Color(0xFFD4FFF6)
            MintDark = Color(0xFF1B1B26)
            CyanAccent = Color(0xFF9EF5FF)
            TextPrimary = Color(0xFFF9FAFB)
            TextSecondary = Color(0xFFA1A1AA)
            TextMuted = Color(0xFF71717A)
            TextLightTeal = Color(0xFF9EF5FF)
            ButtonDarkBg = Color(0xFF232330)
            ButtonDarkBorder = Color(0xFF2E2E3E)
            DividerDark = Color(0xFF1E1E2A)
        }
    }
}
