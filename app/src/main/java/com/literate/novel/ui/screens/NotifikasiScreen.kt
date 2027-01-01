package com.literate.novel.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.viewmodel.NotifikasiViewModel
import com.literate.novel.notifications.LiterateNotificationScheduler
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*

@Composable
fun NotifikasiScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    // Pilot ViewModel screen: state lives in NotifikasiViewModel, this
    // composable only renders UiState and forwards events. The
    // notification permission launcher stays here because it needs an
    // Activity result; its result is forwarded as an event.
    // The ViewModel outlives rotation, so its sync lambda must capture
    // applicationContext, never the Activity from LocalContext.current.
    val appContext = context.applicationContext
    val viewModel: NotifikasiViewModel = viewModel(
        factory = NotifikasiViewModel.factory { settings ->
            LiterateNotificationScheduler.syncSchedule(appContext, settings)
        }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Activity-scoped ViewModel outlives this visit; reload on entry so
    // cloud-synced settings are not masked by a stale copy.
    LaunchedEffect(Unit) { viewModel.onRefresh() }
    val settings = uiState.settings

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAppNotificationChange(granted)
        onShowMessage(
            if (granted) "Notifikasi aplikasi diaktifkan"
            else "Izin notifikasi ditolak di perangkat"
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(horizontal = 16.dp)
    ) {

        item {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "‹ Kembali",
                color = MintSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onBackClick)
                    .padding(vertical = 4.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        item {
            Text(
                text = "Notifikasi",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Pilih kabar yang ingin kamu terima.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Saluran Notifikasi")
            Spacer(modifier = Modifier.height(10.dp))

            NotificationToggleCard(
                title = "Notifikasi Aplikasi",
                subtitle = "Terima pemberitahuan langsung di perangkat.",
                checked = settings.appNotification,
                onCheckedChange = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            return@NotificationToggleCard
                        }
                    }
                    viewModel.onAppNotificationChange(enabled)
                }
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Novel & Aktivitas")
            Spacer(modifier = Modifier.height(10.dp))

            NotificationToggleCard(
                title = "Chapter Baru",
                subtitle = "Pembaruan novel yang ada di perpustakaanmu.",
                checked = settings.newChapter,
                onCheckedChange = viewModel::onNewChapterChange
            )
            Spacer(modifier = Modifier.height(6.dp))
            NotificationToggleCard(
                title = "Rekomendasi Novel",
                subtitle = "Cerita pilihan sesuai genre favoritmu.",
                checked = settings.novelRecommendation,
                onCheckedChange = viewModel::onNovelRecommendationChange
            )
            Spacer(modifier = Modifier.height(6.dp))
            NotificationToggleCard(
                title = "Pengingat Membaca",
                subtitle = "Luangkan waktu untuk melanjutkan cerita.",
                checked = settings.readingReminder,
                onCheckedChange = viewModel::onReadingReminderChange
            )
            Spacer(modifier = Modifier.height(6.dp))
            NotificationToggleCard(
                title = "Update Aplikasi",
                subtitle = "Pemberitahuan ketika versi baru LITERATE tersedia.",
                checked = settings.appUpdate,
                onCheckedChange = viewModel::onAppUpdateChange
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            SectionHeader(title = "Waktu Tenang")
            Spacer(modifier = Modifier.height(10.dp))

            NotificationToggleCard(
                title = "Jeda Notifikasi",
                subtitle = "Nonaktifkan suara dan notifikasi sementara.",
                checked = settings.quietTimeEnabled,
                onCheckedChange = viewModel::onQuietTimeEnabledChange
            )
            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(text = "Setiap hari", color = TextSecondary, fontSize = 11.sp)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = settings.quietTimeRange,
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Ubah ›",
                        color = MintSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.minimumInteractiveComponentSize().semantics(mergeDescendants = true) { role = Role.Button }.clickable { viewModel.onQuietTimeDialogShown() }.wrapContentSize(Alignment.Center)
                    )
                }
            }
            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    viewModel.onSaveClick()
                    onShowMessage("Preferensi notifikasi disimpan!")
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MintPrimary,
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(23.dp)
            ) {
                Text(
                    text = if (uiState.isSaved) "Preferensi Disimpan!" else "Simpan Preferensi",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            Spacer(modifier = Modifier.height(30.dp))
        }
    }

    if (uiState.showQuietTimeDialog) {
        val presets = listOf("21.00 – 06.00", "22.00 – 07.00", "23.00 – 07.00", "00.00 – 08.00")
        AlertDialog(
            onDismissRequest = { viewModel.onQuietTimeDialogDismissed() },
            containerColor = CardDark,
            title = { Text("Atur Waktu Tenang", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { range ->
                        val selected = quietTimeRangesMatch(range, settings.quietTimeRange)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) { role = Role.RadioButton; this.selected = selected }
                                .clickable {
                                    viewModel.onQuietTimeRangeSelected(range)
                                    onShowMessage("Waktu tenang diatur ke $range")
                                },
                            color = if (selected) MintPrimary else InputBg,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = range,
                                color = if (selected) Color.Black else TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.onQuietTimeDialogDismissed() }) { Text("Tutup", color = CyanAccent) }
            }
        )
    }
}

/**
 * Cloud sync writes "22:00 - 07:00" while presets use "22.00 – 07.00";
 * compare the parsed start/end minutes so equivalent ranges match.
 */
internal fun quietTimeRangesMatch(first: String, second: String): Boolean {
    fun minutes(range: String): List<Int>? {
        val match = Regex("""^\s*(\d{1,2})[.:](\d{2})\s*[-–—]\s*(\d{1,2})[.:](\d{2})\s*$""")
            .matchEntire(range) ?: return null
        return listOf(1, 3).map { index ->
            val hour = match.groupValues[index].toInt()
            val minute = match.groupValues[index + 1].toInt()
            if (hour in 0..23 && minute in 0..59) hour * 60 + minute else return null
        }
    }
    val a = minutes(first)
    val b = minutes(second)
    return if (a != null && b != null) a == b else first.trim() == second.trim()
}

@Composable
private fun NotificationToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardDark,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
            Switch(
                modifier = Modifier.minimumInteractiveComponentSize().semantics { contentDescription = title },
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = BgDark,
                    checkedTrackColor = MintPrimary,
                    uncheckedThumbColor = TextMuted,
                    uncheckedTrackColor = ButtonDarkBg
                )
            )
        }
    }
}

