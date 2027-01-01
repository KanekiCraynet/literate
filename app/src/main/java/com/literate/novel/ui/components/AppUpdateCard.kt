package com.literate.novel.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.AppUpdater
import com.literate.novel.ui.theme.ButtonDarkBg
import com.literate.novel.ui.theme.CyanAccent
import com.literate.novel.ui.theme.InputBg
import com.literate.novel.ui.theme.MintPrimary
import com.literate.novel.ui.theme.OnMintPrimary
import com.literate.novel.ui.theme.TextMuted
import com.literate.novel.ui.theme.TextPrimary

@Composable
fun AppUpdateCard(
    modifier: Modifier = Modifier
) {
    val update = AppUpdater.availableUpdate ?: return
    val context = LocalContext.current
    val isDownloading = AppUpdater.isDownloading
    val progress = AppUpdater.progress
    val downloadedBytes = AppUpdater.downloadedBytes
    val totalBytes = AppUpdater.totalBytes
    val speed = AppUpdater.speedBytesPerSec
    val downloadedFile = AppUpdater.downloadedApkFile
    val errorMsg = AppUpdater.errorMessage

    Surface(
        color = InputBg,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(0.dp, Color.Transparent),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Update Tersedia",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "v${update.versionName}",
                    color = MintPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            if (isDownloading) {
                val pct = (progress * 100).toInt().coerceIn(0, 100)
                val sizeInfo = if (totalBytes > 0L) {
                    "${AppUpdater.formatBytes(downloadedBytes)} / ${AppUpdater.formatBytes(totalBytes)}"
                } else {
                    AppUpdater.formatBytes(downloadedBytes)
                }
                Text(
                    text = "$pct% · $sizeInfo · ${AppUpdater.formatSpeed(speed)}",
                    color = CyanAccent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = MintPrimary,
                    trackColor = ButtonDarkBg
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Mengunduh di latar belakang...",
                    color = TextMuted,
                    fontSize = 10.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { AppUpdater.cancelDownload() },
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
                            text = "Batalkan",
                            color = Color(0xFFEF4444),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else if (downloadedFile != null && downloadedFile.exists()) {
                Text(
                    text = "File update siap dipasang (${AppUpdater.formatBytes(downloadedFile.length())}).",
                    color = TextMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { AppUpdater.installApk(context, downloadedFile) },
                    color = MintPrimary,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Pasang Update",
                            color = OnMintPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                val sizeLabel = if (update.assetSize > 0L) " (${AppUpdater.formatBytes(update.assetSize)})" else ""
                Text(
                    text = if (!errorMsg.isNullOrBlank()) errorMsg else "Versi terbaru dari GitHub tersedia$sizeLabel.",
                    color = if (!errorMsg.isNullOrBlank()) Color(0xFFEF4444) else TextMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { AppUpdater.startDownload(context) },
                    color = MintPrimary,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Update ke v${update.versionName}",
                            color = OnMintPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
