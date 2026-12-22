package com.literate.novel.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.literate.novel.ui.components.LiterateIcons
import com.literate.novel.ui.components.SectionHeader
import com.literate.novel.ui.theme.*

@Composable
fun BantuanScreen(
    onBackClick: () -> Unit = {},
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var expandedIndex by remember { mutableStateOf<Int?>(0) }
    var legalDialogType by remember { mutableStateOf<String?>(null) }

    val allFaqItems = listOf(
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

    val faqItems = remember(searchQuery) {
        if (searchQuery.isBlank()) allFaqItems
        else allFaqItems.filter {
            it.first.contains(searchQuery, ignoreCase = true) ||
                it.second.contains(searchQuery, ignoreCase = true)
        }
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
                text = "Bantuan & Tentang",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Pusat informasi, panduan penggunaan, serta dokumentasi resmi Literate.",
                color = TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            // Private DNS strict guide: shown for TLS-stage blocking
            // that in-app DoH cannot fix (SNI/DPI). One tap copies
            // the hostname, one tap opens network settings.
            val clipboard = LocalClipboardManager.current
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Konten terblokir jaringan? Aktifkan Private DNS",
                        color = TextPrimary, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Bila error tahap TLS muncul, jaringan mungkin memblokir koneksi aman. Salin hostname ini, lalu di Pengaturan Android cari Private DNS (biasanya di Jaringan) pilih mode ketat (hostname) dan tempel. Peringatan: mode ketat tanpa fallback, bila jaringan memblokirnya seluruh DNS perangkat bisa mati. Jalan pulang: kembalikan Private DNS ke Otomatis.",
                        color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "1dot1dot1dot1.cloudflare-dns.com",
                        color = MintSecondary, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            clipboard.setText(AnnotatedString("1dot1dot1dot1.cloudflare-dns.com"))
                            onShowMessage("Hostname Private DNS disalin")
                        }) { Text("Salin hostname") }
                        OutlinedButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                            }.onFailure {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_SETTINGS))
                                }
                            }
                        }) { Text("Buka pengaturan") }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = "Cari topik bantuan atau pertanyaan...",
                        color = TextMuted,
                        fontSize = 13.sp
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Cari Bantuan",
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = InputBg,
                    unfocusedContainerColor = InputBg,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = CardBorder,
                    unfocusedBorderColor = CardBorder
                ),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(20.dp))
        }

        item {
            SectionHeader(title = "Pertanyaan yang Sering Diajukan")
            Spacer(modifier = Modifier.height(10.dp))
        }

        items(faqItems.size) { index ->
            val (question, answer) = faqItems[index]
            val isExpanded = expandedIndex == index

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { expandedIndex = if (isExpanded) null else index },
                color = CardDark,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = question,
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else LiterateIcons.ChevronRight,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    if (isExpanded) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = answer,
                            color = Color(0xFFD1D5DB),
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(20.dp))
            SectionHeader(title = "Layanan Dukungan Pengguna")
            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Sampaikan Kendala atau Masukan Teknis",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Apabila Anda menemukan gangguan pemuatan bab, kesalahan terjemahan, atau kendala akun, silakan kirimkan laporan melalui formulir dukungan resmi kami.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = {
                            val subject = Uri.encode("[Literate Support] Laporan Pengguna")
                            val intent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:ysin25167@gmail.com?subject=$subject")
                            }
                            try {
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                onShowMessage("Tidak ada aplikasi email terpasang. Hubungi: ysin25167@gmail.com")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MintPrimary,
                            contentColor = Color.Black
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = "Hubungi Tim Dukungan",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }

        item {
            SectionHeader(title = "Tentang Literate")
            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CardDark,
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Literate",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Versi 1.0.2",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Literate adalah platform pembacaan Light Novel, Web Novel, dan Komik digital terpadu dengan fitur terjemahan Bahasa Indonesia otomatis, manajemen pustaka pribadi, serta dukungan pembacaan offline.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Powered by VoxNexus",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Modul terjemahan di perangkat yang sedang disiapkan memakai model VoxNexus-MT-0.6B di bawah VoxNexus MT Community License 1.0 dan Gemma Terms of Use. Penggunaan komersial gratis untuk organisasi dengan pendapatan tahunan tidak melebihi USD 1.000.000 dan wajib registrasi sebelum penggunaan komersial pertama di voxnexus.ai/community-license/register. Organisasi di atas batas itu memerlukan Enterprise License.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LegalMenuRow(
                title = "Syarat & Ketentuan Layanan",
                onClick = { legalDialogType = "terms" }
            )
            Spacer(modifier = Modifier.height(8.dp))
            LegalMenuRow(
                title = "Kebijakan Privasi",
                onClick = { legalDialogType = "privacy" }
            )
            Spacer(modifier = Modifier.height(8.dp))
            LegalMenuRow(
                title = "Lisensi VoxNexus & Gemma",
                onClick = { legalDialogType = "voxnexus" }
            )

            Spacer(modifier = Modifier.height(30.dp))
        }
    }

    if (legalDialogType != null) {
        val isTerms = legalDialogType == "terms"
        val title = when (legalDialogType) {
            "terms" -> "Terms & Conditions"
            "voxnexus" -> "Lisensi VoxNexus & Gemma"
            else -> "Privacy Policy"
        }
        val body = if (legalDialogType == "voxnexus") {
            listOf("NOTICE", "LICENSE", "GEMMA_TERMS").joinToString("\n\n") { name ->
                runCatching {
                    context.assets.open("licenses/voxnexus/$name")
                        .bufferedReader().use { it.readText() }
                }.getOrDefault("$name tidak dapat dimuat.")
            }
        } else if (isTerms) {
            """
            Last Updated: November 2026

            Welcome to Literate ("Application", "Service", "we", "us", or "our"). By downloading, accessing, or using this Application, you acknowledge that you have read, understood, and agree to be bound by these Terms & Conditions.

            1. Scope of Service
            Literate is a digital reading platform for Android that provides catalog browsing, personal library management, reading progress tracking, profile customization, and automated translation tools for Light Novels, Web Novels, and Digital Comics.

            2. Eligibility & User Accounts
            a. You may use the Application in Guest mode or register a personal account through the available Sign In / Sign Up options.
            b. You are solely responsible for maintaining the confidentiality of your account information and all activities conducted under your profile.
            c. Profile details—including display name, username, avatar, banner, bio, and profile music—must remain respectful and must not impersonate any third party or violate applicable laws.

            3. Acceptable Use & Restrictions
            You agree to use Literate strictly for personal, non-commercial reading purposes. You must not:
            a. Perform automated scraping, mass harvesting, or place an unreasonable load on our network or third-party infrastructure.
            b. Reverse engineer, decompile, modify, or redistribute the Application outside official channels without prior written authorization.
            c. Submit unlawful, abusive, infringing, or harmful content through support forms or interactive features.

            4. Third-Party Content & Automated Translations
            a. Certain catalog metadata, cover artwork, illustrations, chapters, lyrics, and audio previews are fetched dynamically from public third-party sources over the internet.
            b. Automated translation features are provided on an "as-is" basis for reading convenience. We do not warrant 100% linguistic accuracy or uninterrupted availability of external sources.
            c. All copyrights, trademarks, and intellectual property rights in literary works, illustrations, and audio remain the property of their respective authors, artists, publishers, and rights holders.

            5. Local Storage & Offline Cache
            The Application stores your reading history, bookshelves, downloaded chapters, and image/translation caches locally on your device. Clearing application cache or uninstalling the Application may permanently remove unbacked local data.

            6. Disclaimer of Warranties & Limitation of Liability
            The Service is provided on an "AS IS" and "AS AVAILABLE" basis without warranties of any kind, either express or implied. To the fullest extent permitted by applicable law, Literate shall not be liable for any direct, indirect, incidental, or consequential damages resulting from network interruptions, third-party service outages, or local data loss.

            7. Modifications to Service & Terms
            We reserve the right to update features, perform technical maintenance, or revise these Terms & Conditions at any time. Continued use of the Application following any revision constitutes your acceptance of the updated terms.

            8. Contact Information
            If you have any questions, feedback, or concerns regarding these Terms & Conditions, please reach out through the Help & Support section inside the Application.
            """.trimIndent()
        } else {
            """
            Last Updated: November 2026

            This Privacy Policy explains how Literate ("we", "us", or "our") collects, uses, stores, and protects your information when you use our Application. We are committed to safeguarding your privacy and maintaining transparency regarding your data.

            1. Information We Collect
            a. Local Profile Information: Display name, username, email address (if provided), bio, profile media (avatar/banner), and preferred genres configured in your Account & Profile settings.
            b. Library & Reading Activity: Titles saved to your bookshelves (Want to Read, Currently Reading, Finished), last-read chapter/page progress, and chapters downloaded for offline reading.
            c. Technical & Cache Data: Cover artwork, illustrations, catalog API responses, lyrics/tempo metadata, and translation caches stored temporarily to improve performance and reduce mobile data usage.

            2. How We Use Information
            Your information is used strictly to:
            a. Deliver a personalized reading experience across Home, Library, and Profile screens, including Continue Reading and Collections.
            b. Automatically save and restore your reading progress across chapters.
            c. Maintain application performance through offline cache management and apply your notification and privacy preferences.

            3. Data Storage & Security
            a. Profile details, bookshelves, and reading history are stored locally on your device's internal storage (Guest / Local Storage).
            b. We apply reasonable technical measures to protect stored data from unauthorized access, alteration, or loss within the Application environment.
            c. Literate does NOT sell, rent, or trade your personal data to third parties or advertisers.

            4. Third-Party Connections
            To retrieve novel and comic metadata, artwork, translations, and profile music/lyrics data, the Application communicates with external public APIs over encrypted HTTPS connections. These requests transmit only the search queries or text required to fulfill the feature, without attaching your personal identity.

            5. Your Privacy Controls & Rights
            You retain full control over your data in Literate:
            a. Edit or update your profile details at any time via Edit Profile or Account Settings.
            b. Manage profile visibility and privacy preferences under Sidebar -> Privacy.
            c. Clear cached images and catalog data anytime using the Clear Cache option in the Sidebar.
            d. Sign out or reset your active session anytime via Sign Out in the Sidebar.

            6. Children's Privacy
            Literate is not intended to knowingly collect personal information from children under the age of 13. Certain catalog entries may carry age-appropriate genre tags or content advisories.

            7. Changes to This Privacy Policy
            We may update this Privacy Policy periodically to reflect new features or regulatory requirements. Any revisions will be reflected on this page along with the updated effective date.

            8. Privacy Inquiries
            If you have questions or requests regarding your privacy or data handling in Literate, please contact us through the User Support form on the Help & About page.
            """.trimIndent()
        }
        AlertDialog(
            onDismissRequest = { legalDialogType = null },
            containerColor = CardDark,
            title = { Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = body,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 19.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { legalDialogType = null }) {
                    Text("Tutup", color = MintPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun LegalMenuRow(title: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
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
            Text(
                text = title,
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Icon(
                imageVector = LiterateIcons.ChevronRight,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
