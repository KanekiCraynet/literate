package com.literate.novel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.NetworkImage
import com.literate.novel.ui.components.SystemBarIconContrastEffect
import com.literate.novel.ui.components.SystemBarsFullscreenEffect
import com.literate.novel.ui.theme.*
import com.literate.novel.ui.viewmodel.ReaderViewModel
import com.literate.novel.ui.viewmodel.applyWordReplacements
import com.literate.novel.ui.viewmodel.filterReaderChapters
import com.literate.novel.ui.viewmodel.readerChapterIndex
import com.literate.novel.ui.viewmodel.shouldRestoreScroll
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlin.math.roundToInt
import com.literate.novel.data.ChapterItem
import com.literate.novel.data.Novel
import com.literate.novel.ui.viewmodel.ReaderUiState

@Composable
internal fun ReaderDialogs(
    uiState: ReaderUiState,
    viewModel: ReaderViewModel,
    themeMode: ReaderThemeMode,
    fontSizeSp: Int,
    useSerifFont: Boolean,
    lineHeightMultiplier: Float,
    chapters: List<ChapterItem>,
    novel: Novel,
    currentChapterNumber: Int?,
    isLoadingChaptersForThis: Boolean,
    wordRules: List<com.literate.novel.data.WordReplaceRule>
) {
if (uiState.showSettingsDialog) {
    AlertDialog(
        onDismissRequest = { viewModel.onSettingsDialogDismissed() },
        containerColor = CardDark,
        title = {
            Text(
                text = "Pengaturan Baca",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {

                Column {
                    Text("Tema Latar", color = TextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReaderThemeMode.entries.forEach { mode ->
                            val isSelected = mode == themeMode
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        selected = isSelected
                                        contentDescription = "Tema latar ${mode.label}"
                                    }
                                    .clickable { viewModel.onThemeSelected(mode.name) },
                                color = mode.bg,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) MintPrimary else CardBorder
                                )
                            ) {
                                // fillMaxWidth+min-height, not
                                // fillMaxHeight: a bounded parent
                                // (dialog/LazyColumn) would let
                                // the box claim its full height
                                // and stretch the chip.
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        color = mode.text,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Ukuran Huruf", color = TextSecondary, fontSize = 12.sp)
                        Text("${fontSizeSp}sp", color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Perkecil ukuran huruf"
                                }
                                .clickable { viewModel.onFontSizeDecrease() },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, CardBorder)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("A -", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Perbesar ukuran huruf"
                                }
                                .clickable { viewModel.onFontSizeIncrease() },
                            color = InputBg,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, CardBorder)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("A +", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    }
                }

                Column {
                    Text("Jenis Huruf", color = TextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(false to "Sans-Serif", true to "Serif").forEach { (isSerif, label) ->
                            val isSelected = useSerifFont == isSerif
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        selected = isSelected
                                        contentDescription = "Jenis huruf $label"
                                    }
                                    .clickable { viewModel.onSerifFontSelected(isSerif) },
                                color = if (isSelected) MintPrimary else InputBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        color = if (isSelected) OnMintPrimary else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = if (isSerif) FontFamily.Serif else FontFamily.SansSerif
                                    )
                                }
                            }
                        }
                    }
                }

                Column {
                    Text("Spasi Baris", color = TextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1.5f to "Rapat", 1.7f to "Normal", 2.0f to "Lega").forEach { (mult, label) ->
                            val isSelected = lineHeightMultiplier == mult
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        selected = isSelected
                                        contentDescription = "Spasi baris $label"
                                    }
                                    .clickable { viewModel.onLineHeightSelected(mult) },
                                color = if (isSelected) MintPrimary else InputBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        color = if (isSelected) OnMintPrimary else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { viewModel.onSettingsDialogDismissed() },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold)
            }
        }
    )
}

if (uiState.showChapterListDialog) {
    val chapterQuery = uiState.chapterQuery
    val filteredChapters = remember(chapters, chapterQuery) {
        filterReaderChapters(chapters, chapterQuery)
    }
    AlertDialog(
        onDismissRequest = { viewModel.onChapterListDialogDismissed() },
        containerColor = CardDark,
        title = {
            Text(
                text = "Daftar Chapter (${chapters.size} / ${novel.chapters})",
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = chapterQuery,
                    onValueChange = viewModel::onChapterQueryChange,
                    label = { Text("Cari chapter", fontSize = 12.sp) },
                    placeholder = {
                        Text(
                            text = "Cari nomor/judul chapter...",
                            color = TextMuted,
                            fontSize = 12.sp
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = InputBg,
                        unfocusedContainerColor = InputBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = MintPrimary,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (filteredChapters.isEmpty()) {
                        item {
                            Text(
                                text = "Chapter tidak ditemukan.",
                                color = TextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }
                    } else {
                        itemsIndexed(filteredChapters, key = { _, ch -> ch.number }) { _, ch ->
                            val isCurrent = ch.number == currentChapterNumber
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        selected = isCurrent
                                        contentDescription =
                                            ch.title + if (isCurrent) ", chapter saat ini" else ""
                                    }
                                    .clickable {
                                        viewModel.onChapterSelected(ch.number)
                                    },
                                color = if (isCurrent) MintPrimary.copy(alpha = 0.16f) else InputBg,
                                shape = RoundedCornerShape(8.dp),
                                border = if (isCurrent) BorderStroke(1.dp, MintPrimary) else null
                            ) {
                                Text(
                                    text = ch.title,
                                    color = if (isCurrent) MintPrimary else TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                    if (chapterQuery.isBlank() && uiState.data.hasMoreChapters) {
                        item {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription = "Muat chapter berikutnya"
                                    }
                                    .clickable {
                                        viewModel.onLoadMoreChaptersClick()
                                    },
                                color = ButtonDarkBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (isLoadingChaptersForThis) "Memuat chapter..." else "Muat Chapter Berikutnya ›",
                                        color = CyanAccent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { viewModel.onChapterListDialogDismissed() },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Tutup", color = CyanAccent)
            }
        }
    )
}

if (uiState.showWordReplaceDialog) {
    val fromWord = uiState.wordFrom
    val toWord = uiState.wordTo
    val wholeWordOnly = uiState.wordWholeWordOnly

    AlertDialog(
        onDismissRequest = { viewModel.onWordReplaceDialogDismissed() },
        containerColor = CardDark,
        title = {
            Column {
                Text(
                    text = "Ganti Kata",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Hanya berlaku untuk '${novel.title}', tidak mengubah novel lain.",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = fromWord,
                    onValueChange = viewModel::onWordFromChange,
                    label = { Text("Kata asli", fontSize = 12.sp) },
                    placeholder = { Text("Kata asli", color = TextMuted, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = InputBg,
                        unfocusedContainerColor = InputBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(10.dp),
                    singleLine = true
                )

                OutlinedTextField(
                    value = toWord,
                    onValueChange = viewModel::onWordToChange,
                    label = { Text("Ganti menjadi", fontSize = 12.sp) },
                    placeholder = { Text("Ganti menjadi", color = TextMuted, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = InputBg,
                        unfocusedContainerColor = InputBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(10.dp),
                    singleLine = true
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = wholeWordOnly,
                            role = Role.Switch,
                            onValueChange = viewModel::onWordWholeWordChange
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Cocokkan kata utuh saja"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Cocokkan kata utuh saja",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    // Decorative: the row is the one switch control.
                    Switch(
                        modifier = Modifier.clearAndSetSemantics {},
                        checked = wholeWordOnly,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = OnMintPrimary,
                            checkedTrackColor = MintPrimary,
                            // Null callback (row owns the toggle)
                            // renders with disabled colors; map
                            // them back to the active palette.
                            disabledCheckedThumbColor = OnMintPrimary,
                            disabledCheckedTrackColor = MintPrimary,
                            disabledUncheckedThumbColor = TextMuted,
                            disabledUncheckedTrackColor = InputBg,
                            disabledUncheckedBorderColor = CardBorder
                        )
                    )
                }

                Button(
                    onClick = { viewModel.onAddWordRuleClick() },
                    enabled = fromWord.isNotBlank() && toWord.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = OnMintPrimary,
                        disabledContainerColor = ButtonDarkBg,
                        disabledContentColor = TextMuted
                    ),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Tambah Aturan", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }

                if (wordRules.isNotEmpty()) {
                    HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
                    Text(
                        text = "Aturan Aktif (${wordRules.size})",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(wordRules) { index, rule ->
                            Surface(
                                color = InputBg,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "\"${rule.from}\" → \"${rule.to}\"",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    IconButton(
                                        onClick = {
                                            viewModel.onRemoveWordRuleClick(index)
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Hapus aturan \"${rule.from}\"",
                                            tint = TextMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { viewModel.onWordReplaceDialogDismissed() },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Selesai", color = MintPrimary, fontWeight = FontWeight.Bold)
            }
        }
    )
}
}
