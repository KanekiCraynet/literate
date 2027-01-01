package com.literate.novel.ui.screens

import kotlinx.coroutines.launch
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.BookshelfType
import com.literate.novel.data.ComicItem
import com.literate.novel.data.CrashReporter
import com.literate.novel.data.DownloadManager
import com.literate.novel.data.LyricLine
import com.literate.novel.data.Novel
import com.literate.novel.data.ProfileMusicPlayer
import com.literate.novel.data.ProfileMusicTrack
import com.literate.novel.ui.components.CollectionGridItem
import com.literate.novel.ui.components.ManageCollectionToolbar
import com.literate.novel.ui.components.ManageableCollectionGrid
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.ProfileMusicPickerSheet
import com.literate.novel.ui.components.ProfileMusicTrimmerSheet
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.ProfilViewModel
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local crash reports, shared by the signed-in profile and the guest
 * prompt: crashes happen signed out too. Shown only when a report
 * exists. Nothing is sent anywhere from here unless the user taps
 * copy or share; reports live in private storage until deleted.
 */
@Composable
internal fun CrashReportSection(onShowMessage: (String) -> Unit = {}) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val reports = remember(refreshKey) { CrashReporter.listReports(context) }
    var openReport by remember { mutableStateOf<File?>(null) }
    if (reports.isEmpty()) return

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        SectionHeader(title = "Laporan Crash (${reports.size})")
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Aplikasi sempat berhenti tiba-tiba. Laporan tersimpan hanya di perangkat ini " +
                "dan tidak terkirim ke mana pun. Bagikan ke pengembang bila ingin membantu perbaikan.",
            color = TextMuted,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        val dateFormat = remember { SimpleDateFormat("dd MMM yyyy HH:mm", Locale.forLanguageTag("id-ID")) }
        reports.forEach { report ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openReport = report },
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = dateFormat.format(Date(report.lastModified())),
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(report.length() + 1023) / 1024} KB ›",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        Surface(
            modifier = Modifier.clickable {
                val deleted = CrashReporter.deleteAllReports(context)
                refreshKey++
                onShowMessage(
                    if (deleted) "Semua laporan crash dihapus"
                    else "Sebagian laporan gagal dihapus"
                )
            },
            color = CardDark,
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = "Hapus semua laporan",
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        Spacer(modifier = Modifier.height(22.dp))
    }

    openReport?.let { report ->
        val reportText = remember(report) { CrashReporter.readReport(report) }
        AlertDialog(
            onDismissRequest = { openReport = null },
            title = { Text("Laporan Crash", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = reportText,
                        color = TextSecondary,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(reportText))
                                onShowMessage("Laporan crash disalin")
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Salin", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Literate crash report")
                                    putExtra(Intent.EXTRA_TEXT, reportText)
                                }
                                runCatching {
                                    context.startActivity(
                                        Intent.createChooser(send, "Bagikan laporan crash")
                                    )
                                }
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Bagikan", fontSize = 12.sp) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { openReport = null }) { Text("Tutup") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val deleted = CrashReporter.deleteReport(report)
                    openReport = null
                    refreshKey++
                    onShowMessage(
                        if (deleted) "Laporan crash dihapus"
                        else "Laporan gagal dihapus"
                    )
                }) { Text("Hapus", color = MaterialTheme.colorScheme.error) }
            }
        )
    }
}

/**
 * Download-folder settings, shared by the signed-in profile and the
 * guest prompt: guests can download too, so the folder choice, export
 * errors, and the retry action must not hide behind sign-in.
 */
@Composable
internal fun DownloadFolderSection() {
    var exportFolder by remember { mutableStateOf(DownloadManager.exportTreeUri()?.toString()) }
    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null && DownloadManager.setExportTree(uri)) {
            exportFolder = uri.toString()
        }
    }
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        SectionHeader(title = "Folder Download")
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (exportFolder == null) {
                "Belum dipilih. Download hanya tersimpan di dalam aplikasi."
            } else {
                "Download juga disalin ke folder pilihanmu dan bisa dibuka dari file manager."
            },
            color = TextMuted,
            fontSize = 12.sp
        )
        DownloadManager.downloadError?.let { error ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp
            )
        }
        DownloadManager.exportError?.let { error ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            modifier = Modifier.clickable { folderPicker.launch(null) },
            color = CardDark,
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
        ) {
            Text(
                text = if (exportFolder == null) "Pilih folder download" else "Ganti folder download",
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        if (exportFolder != null) {
            Spacer(modifier = Modifier.height(8.dp))
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            Surface(
                modifier = Modifier.clickable(enabled = !DownloadManager.isRetryingExport) {
                    scope.launch { DownloadManager.retryExports() }
                },
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Text(
                    text = if (DownloadManager.isRetryingExport) {
                        "Menyalin ulang..."
                    } else {
                        "Salin ulang semua download ke folder ini"
                    },
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
internal fun GuestProfilePrompt(
    isSyncingAuthProfile: Boolean = false,
    onSignInClick: () -> Unit,
    onSignUpClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isSyncingAuthProfile) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    color = MintPrimary,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "Memuat profil...",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        } else {
            Column(
                modifier = Modifier.widthIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = CardDark,
                    shape = RoundedCornerShape(18.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "✦ MIDNIGHT LIBRARY",
                            color = MintPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = "Masuk ke Akun Literate",
                            color = TextPrimary,
                            fontFamily = FontFamily.Serif,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Masuk atau daftar untuk melihat dan mengatur profilmu.",
                            color = TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Button(
                            onClick = onSignInClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = Color.Black
                            )
                        ) {
                            Text("Masuk", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onSignUpClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = TextPrimary
                            )
                        ) {
                            Text("Daftar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                DownloadFolderSection()
                CrashReportSection()
            }
        }
    }
}

@Composable
internal fun MiniAudioSpectrum(
    bpm: Float,
    isAudioOutputting: Boolean,
    positionSec: Float,
    lyrics: List<LyricLine>,
    modifier: Modifier = Modifier
) {

    val sectionEnergy = remember(isAudioOutputting, positionSec, lyrics) {
        if (!isAudioOutputting) {
            0f
        } else if (lyrics.isEmpty()) {
            0.85f
        } else {
            val firstTime = lyrics.first().timeSec
            if (positionSec < firstTime - 1.5f) {

                0.14f
            } else {
                val curIdx = lyrics.indexOfLast { it.timeSec <= positionSec + 0.25f }
                if (curIdx < 0) {
                    0.2f
                } else {
                    val cur = lyrics[curIdx]
                    val next = lyrics.getOrNull(curIdx + 1)
                    val sinceLine = (positionSec - cur.timeSec).coerceAtLeast(0f)
                    val gapToNext = if (next != null) (next.timeSec - cur.timeSec) else 4f
                    when {

                        gapToNext > 5.5f && sinceLine > 3.2f -> 0.10f

                        sinceLine <= 2.6f -> 0.95f
                        else -> 0.45f
                    }
                }
            }
        }
    }
    val smoothEnergy by animateFloatAsState(
        targetValue = sectionEnergy,
        animationSpec = tween(durationMillis = 360),
        label = "spectrumSectionEnergy"
    )

    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var startNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos == 0L) startNanos = frameNanos
                timeSec = (frameNanos - startNanos) / 1_000_000_000f
            }
        }
    }

    Canvas(
        modifier = modifier.height(20.dp)
    ) {
        val w = size.width
        val midY = size.height / 2f
        if (w <= 0f) return@Canvas

        val path = Path()
        val steps = 140

        val norm = ((bpm - 60f) / 100f).coerceIn(0f, 1.25f)
        val tempoHz = 0.55f + norm * 0.7f + norm * norm * 2.5f
        val beatPulse = kotlin.math.abs(kotlin.math.sin((timeSec * tempoHz * kotlin.math.PI).toDouble())).toFloat()
        val phraseSwell = kotlin.math.abs(kotlin.math.sin((timeSec * tempoHz * kotlin.math.PI * 0.45f + 0.8f).toDouble())).toFloat()
        val dynamicLevel = ((0.20f + 0.80f * (0.65f * beatPulse + 0.35f * phraseSwell)) * smoothEnergy)
            .coerceIn(0f, 1f)

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = t * w
            val bell = kotlin.math.sin(t * kotlin.math.PI).toFloat()
            val spatialEnv = 0.40f + 0.60f * kotlin.math.abs(
                kotlin.math.sin((t * 5.5f + timeSec * tempoHz * 0.8f).toDouble())
            ).toFloat()
            val carrier = kotlin.math.sin((t * 42f - timeSec * tempoHz * 3.0f).toDouble()).toFloat()
            val y = midY + carrier * bell * spatialEnv * dynamicLevel * (size.height * 0.45f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = TextPrimary.copy(alpha = 0.92f),
            style = Stroke(
                width = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
internal fun StatColumn(
    number: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = number,
            color = MintPrimary,
            fontFamily = FontFamily.Serif,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 11.sp
        )
    }
}
