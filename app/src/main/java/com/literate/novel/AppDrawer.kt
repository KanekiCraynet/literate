package com.literate.novel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AppUpdater
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.components.AppUpdateCard
import com.literate.novel.ui.components.NavigationTab
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Navigation drawer content, extracted from MainActivity's
 * LiterateApp. App-shell composable in the root package (not a
 * screen): it reads profile/update state for display and reports
 * navigation, logout, and cache-clear intents through callbacks;
 * layout and copy are unchanged.
 */
@Composable
internal fun AppDrawerContent(
    currentTab: NavigationTab,
    currentSubScreen: AppSubScreen,
    cacheSizeLabel: String,
    onNavigate: (NavigationTab, AppSubScreen) -> Unit,
    onLogoutClick: () -> Unit,
    onClearCache: () -> Unit
) {
    ModalDrawerSheet(
        drawerContainerColor = CardDark,
        drawerContentColor = TextPrimary,
        modifier = Modifier.width(290.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    color = MintPrimary,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "LITERATE",
                        color = Color.Black,
                        fontWeight = FontWeight.Black,
                        fontSize = 15.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                color = InputBg,
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigate(NavigationTab.PROFIL, AppSubScreen.NONE) }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sidebarAvatarPath = NovelRepository.avatarImagePath
                    val sidebarAvatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, sidebarAvatarPath) {
                        value = if (sidebarAvatarPath.isNotBlank()) {
                            withContext(Dispatchers.IO) {
                                com.literate.novel.ui.components.decodeLocalImageDownsampled(sidebarAvatarPath, 160)
                            }
                        } else null
                    }.value
                    val isGuestMode = !NovelRepository.isLoggedIn
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = if (isGuestMode) Color(0xFF2B2D31) else Color(NovelRepository.avatarColor),
                        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isGuestMode) {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = "Guest",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(22.dp)
                                )
                            } else if (sidebarAvatarBitmap != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = sidebarAvatarBitmap,
                                    contentDescription = "Foto Profil",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                )
                            } else {
                                Text(
                                    text = NovelRepository.avatarText,
                                    color = if (NovelRepository.avatarText == "[ Foto ]") TextSecondary else Color.White,
                                    fontSize = if (NovelRepository.avatarText == "[ Foto ]") 9.sp else 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (isGuestMode) "Guest" else NovelRepository.userProfile.name,
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (!isGuestMode) {
                            Text(
                                text = "UID: ${NovelRepository.userProfile.uid}",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "PENGATURAN AKUN",
                color = TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )

            SidebarNavItem(
                label = "Pengaturan",
                icon = Icons.Default.Settings,
                isSelected = currentSubScreen == AppSubScreen.INFORMASI_AKUN,
                onClick = { onNavigate(currentTab, AppSubScreen.INFORMASI_AKUN) }
            )
            SidebarNavItem(
                label = "Notifikasi",
                icon = Icons.Default.Notifications,
                isSelected = currentSubScreen == AppSubScreen.NOTIFIKASI,
                onClick = { onNavigate(currentTab, AppSubScreen.NOTIFIKASI) }
            )
            SidebarNavItem(
                label = "Privasi",
                icon = Icons.Default.Lock,
                isSelected = currentSubScreen == AppSubScreen.PRIVASI,
                onClick = { onNavigate(currentTab, AppSubScreen.PRIVASI) }
            )
            SidebarNavItem(
                label = "Bantuan & Tentang",
                icon = Icons.Default.Info,
                isSelected = currentSubScreen == AppSubScreen.BANTUAN,
                onClick = { onNavigate(currentTab, AppSubScreen.BANTUAN) }
            )
            if (NovelRepository.isLoggedIn) {
                SidebarNavItem(
                    label = "Keluar Akun",
                    icon = Icons.AutoMirrored.Filled.ExitToApp,
                    isSelected = false,
                    onClick = onLogoutClick
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            HorizontalDivider(color = DividerDark, thickness = 1.dp)
            Spacer(modifier = Modifier.height(14.dp))

            if (AppUpdater.availableUpdate != null) {
                AppUpdateCard()
                Spacer(modifier = Modifier.height(10.dp))
            }

            Surface(
                color = InputBg,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cache Offline",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = cacheSizeLabel,
                            color = CyanAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Cover & katalog tersimpan otomatis di memori HP agar loading instan.",
                        color = TextMuted,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onClearCache),
                        color = ButtonDarkBg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Bersihkan Cache",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clickable(onClick = onClick),
        color = if (isSelected) InputBg else Color.Transparent,
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) MintPrimary else TextSecondary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                color = if (isSelected) MintPrimary else TextPrimary,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}
