package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Help screen in the singleton-to-ViewModel migration (see
 * docs/architecture.md, "UI state pattern"). Holds the FAQ content
 * and the screen's transient state; opening intents and reading
 * license assets stay in the composable (Context effects).
 */
data class BantuanUiState(
    val searchQuery: String = "",
    val expandedIndex: Int? = 0,
    val legalDialogType: String? = null
) {
    val faqItems: List<Pair<String, String>>
        get() = filterFaqItems(searchQuery)
}

internal val BANTUAN_FAQ_ITEMS: List<Pair<String, String>> = listOf(
    Pair(
        "Bagaimana cara menyimpan novel ke koleksi pribadi?",
        "Buka halaman detail novel, lalu tekan tombol Simpan untuk memasukkannya ke dalam rak bacaan Anda. Seluruh koleksi Anda juga dapat diakses langsung melalui tab Pustaka maupun halaman Profil."
    ),
    Pair(
        "Bagaimana sistem terjemahan otomatis bekerja saat membaca?",
        "Literate menerjemahkan bab novel berbahasa asing ke Bahasa Indonesia secara otomatis dan menyimpannya ke cache lokal perangkat agar pemuatan berikutnya berlangsung instan."
    ),
    Pair(
        "Apa perbedaan status Tamat dan Ongoing?",
        "Status Tamat menunjukkan bahwa seri novel atau komik telah selesai dirilis secara resmi oleh sumber aslinya. Status Ongoing menandakan seri masih berlanjut dan bab baru akan ditambahkan secara berkala."
    ),
    Pair(
        "Di mana saya dapat mengelola akun, privasi, dan cache aplikasi?",
        "Ketuk ikon menu di pojok kiri atas untuk membuka Sidebar Pengaturan Akun. Anda dapat memperbarui Informasi Akun, preferensi Notifikasi, Privasi, serta membersihkan Cache Offline kapan saja."
    )
)

/** Pure FAQ filter, identical to the pre-ViewModel remember. */
internal fun filterFaqItems(
    searchQuery: String,
    items: List<Pair<String, String>> = BANTUAN_FAQ_ITEMS
): List<Pair<String, String>> =
    if (searchQuery.isBlank()) items
    else items.filter {
        it.first.contains(searchQuery, ignoreCase = true) ||
            it.second.contains(searchQuery, ignoreCase = true)
    }

class BantuanViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(BantuanUiState())
    val uiState: StateFlow<BantuanUiState> = _uiState.asStateFlow()

    /**
     * Activity-scoped, so it outlives one visit; the screen calls
     * this on entry so transient state resets like the old
     * remember state did when the screen was disposed.
     */
    fun onRefresh() {
        _uiState.value = BantuanUiState()
    }

    fun onSearchQueryChange(query: String) =
        _uiState.update { it.copy(searchQuery = query) }

    fun onFaqToggle(index: Int) = _uiState.update {
        it.copy(expandedIndex = if (it.expandedIndex == index) null else index)
    }

    fun onLegalDialogShown(type: String) =
        _uiState.update { it.copy(legalDialogType = type) }

    fun onLegalDialogDismissed() =
        _uiState.update { it.copy(legalDialogType = null) }
}
