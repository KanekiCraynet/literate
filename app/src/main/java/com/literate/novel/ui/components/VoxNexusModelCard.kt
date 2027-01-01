package com.literate.novel.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.data.translate.VoxNexusModelManager
import com.literate.novel.data.translate.VoxNexusTranslator
import com.literate.novel.ui.theme.CardBorder
import com.literate.novel.ui.theme.CardDark
import com.literate.novel.ui.theme.MintPrimary
import com.literate.novel.ui.theme.MintSecondary
import com.literate.novel.ui.theme.OnMintPrimary
import com.literate.novel.ui.theme.TextPrimary
import com.literate.novel.ui.theme.TextSecondary
import kotlinx.coroutines.launch

// VoxNexus is the only translator (PR #141): no online/ML Kit
// fallback exists, so the card must say the original text is
// shown with a notice when the model is absent or fails.
internal const val VOX_CARD_UNSUPPORTED =
    "Butuh Android 9 atau lebih baru. Tanpa model VoxNexus, " +
        "teks asli ditampilkan dengan pemberitahuan."
internal const val VOX_CARD_INSTALLED =
    "Terpasang (346 MiB, terverifikasi). Terjemahan VoxNexus " +
        "berjalan di perangkat; bila gagal, teks asli " +
        "ditampilkan dengan pemberitahuan."
internal const val VOX_CARD_NOT_INSTALLED =
    "Opsional, 346 MiB sekali unduh. Sesudah terpasang, " +
        "terjemahan berjalan di perangkat; tanpa model atau " +
        "bila gagal, teks asli ditampilkan dengan " +
        "pemberitahuan."
internal const val VOX_CARD_BENCHMARK_FAILED =
    "Benchmark gagal; periksa model lalu coba lagi."

@Composable
fun VoxNexusModelCard(onShowMessage: (String) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VoxNexusModelManager.state.collectAsState()
    var benchmarkText by remember { mutableStateOf<String?>(null) }
    var benchmarking by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            VoxNexusModelManager.importModel {
                context.contentResolver.openInputStream(uri)
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardDark,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, CardBorder)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = "Model VoxNexus di Perangkat",
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = when {
                    !state.supported ->
                        VOX_CARD_UNSUPPORTED
                    state.installed ->
                        VOX_CARD_INSTALLED
                    state.phase == VoxNexusModelManager.Phase.DOWNLOADING ->
                        "Mengunduh ${formatMiB(state.downloadedBytes)} dari 346 MiB. Bisa dibatalkan dan dilanjutkan."
                    state.phase == VoxNexusModelManager.Phase.IMPORTING ->
                        "Mengimpor dan memeriksa file model…"
                    state.phase == VoxNexusModelManager.Phase.VERIFYING ->
                        "Memverifikasi checksum model…"
                    state.phase == VoxNexusModelManager.Phase.PARTIAL ->
                        "Unduhan berhenti di ${formatMiB(state.downloadedBytes)}. Lanjutkan kapan saja."
                    else ->
                        VOX_CARD_NOT_INSTALLED
                },
                color = TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
            state.error?.let { error ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = error, color = MintSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            }
            if (state.busy || state.phase == VoxNexusModelManager.Phase.PARTIAL) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = MintPrimary
                )
            }
            benchmarkText?.let { result ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = result, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    !state.supported -> Unit
                    state.busy -> {
                        OutlinedButton(
                            onClick = { VoxNexusModelManager.cancelDownload() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Batalkan", fontSize = 12.sp) }
                    }
                    state.installed -> {
                        Button(
                            onClick = {
                                if (!benchmarking) {
                                    benchmarking = true
                                    benchmarkText = "Benchmark berjalan…"
                                    scope.launch {
                                        try {
                                            val result = VoxNexusTranslator.benchmark()
                                            benchmarkText = if (result == null) {
                                                VOX_CARD_BENCHMARK_FAILED
                                            } else {
                                                "Benchmark: ${result.elapsedMs} ms — ${result.output}"
                                            }
                                        } finally {
                                            benchmarking = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = OnMintPrimary
                            )
                        ) { Text("Benchmark", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    VoxNexusModelManager.deleteModel()
                                    benchmarkText = null
                                    onShowMessage("Model VoxNexus dihapus")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Hapus Model", fontSize = 12.sp) }
                    }
                    else -> {
                        Button(
                            onClick = { VoxNexusModelManager.startDownload() },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MintPrimary,
                                contentColor = OnMintPrimary
                            )
                        ) {
                            Text(
                                if (state.phase == VoxNexusModelManager.Phase.PARTIAL) {
                                    "Lanjutkan Unduhan"
                                } else {
                                    "Unduh Model"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Impor File", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

private fun formatMiB(bytes: Long): String =
    "%.1f MiB".format(bytes / (1024.0 * 1024.0))
