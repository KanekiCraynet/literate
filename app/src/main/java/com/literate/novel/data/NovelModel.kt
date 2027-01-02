package com.literate.novel.data

import androidx.compose.runtime.Immutable

@Immutable
data class ChapterItem(
    val number: Int,
    val title: String,
    val reads: String = "",
    val readTime: String = "",
    val postId: Int? = null,
    val content: String? = null,
    val externalUrl: String? = null,
    /** Body fingerprint for device-local recovery copies. */
    val offlineFingerprint: String? = null,
    /** Source-locked (premium/VIP/wait) chapter: shown as a
     * marker in the detail list, never opened or downloaded.
     * Locked chapters live in [Novel.lockedChapters], not in
     * chaptersList, so reader/progress only see readable ones. */
    val locked: Boolean = false,
    val lockedLabel: String = ""
)

@Immutable
data class CommentItem(
    val id: String,
    val userName: String,
    val avatarColor: Long = 0xFF1F1E2E,
    val content: String,
    val timestampText: String = "Baru saja"
)

@Immutable
data class ReviewItem(
    val id: String,
    val userName: String,
    val avatarColor: Long = 0xFF6366F1,
    val stars: Float,
    val content: String,
    val isSpoiler: Boolean = false,
    val progressTag: String? = null,
    val helpfulCount: Int = 0
)

@Immutable
data class ReadingProgress(
    val currentChapter: Int,
    val totalChapters: Int,
    val lastReadText: String,
    /** Client stamp of the last local/cloud write; 0 = legacy/unknown.
     * Per-item merge compares this against the cloud row's stamp so a
     * pull never overwrites newer local progress wholesale. */
    val updatedAtMs: Long = 0L
) {
    val percentage: Int
        get() = if (totalChapters > 0) {
            // Duplicate-offset keys read as their source number.
            val effective = if (currentChapter >= 100000) {
                currentChapter % 100000
            } else currentChapter
            ((effective.toFloat() / totalChapters) * 100).toInt()
                .coerceIn(0, 100)
        } else 0
}

/**
 * Reading percentage for display, or null when it cannot be
 * known honestly. Volume-encoded keys (vol*10000+chapter)
 * against an encoded total read ~99% from chapter 1 of any
 * volume past the first, so those need the ordinal position
 * in the loaded chapter list; without the list (catalog card
 * after restart) the percentage is omitted, not faked.
 */
fun Novel.readingProgressPercentage(): Int? {
    val prog = readingProgress ?: return null
    if (!volumeEncodedChapters) return prog.percentage
    if (chaptersList.isEmpty()) return null
    val reached = chaptersList.count { it.number <= prog.currentChapter }
    return ((reached.toFloat() / chaptersList.size) * 100).toInt()
        .coerceIn(0, 100)
}

/** Human chapter label for a progress key: volume-encoded
 * keys read "Vol 12 Bab 8", duplicate-offset keys read as
 * their source number. */
fun Novel.displayChapterNumber(number: Int): String = when {
    volumeEncodedChapters && number >= 10000 ->
        "Vol ${number / 10000} Bab ${number % 10000}"
    number >= 100000 -> "Bab ${number % 100000}"
    else -> "Bab $number"
}

enum class BookshelfType(val label: String) {
    WANT_TO_READ("Disimpan"),
    CURRENTLY_READING("Sedang Dibaca"),
    READ("Selesai Dibaca"),
    DNF("Did Not Finish")
}

/** Whole-source adult id prefixes (nhentai, MangaSusuku,
 * LightNovelsAI): the isAdult metadata signal for rows whose
 * source states no per-title genre. */
internal fun isAdultSourceId(id: String): Boolean =
    id.startsWith("nh_") || id.startsWith("ms_") ||
        id.startsWith("dd_") ||
        id.startsWith("lnai_")

@Immutable
data class Novel(
    val id: String,
    val title: String,
    val coverUrl: String,
    val rating: Double,
    val totalVotes: Int,
    val status: String,
    val chapters: Int,
    val genres: List<String>,
    val author: String,
    val originalLanguage: String,
    val releaseYear: Int,
    val synopsis: String,
    val chaptersList: List<ChapterItem> = emptyList(),
    val reviews: List<ReviewItem> = emptyList(),
    val readingProgress: ReadingProgress? = null,
    val bookshelf: BookshelfType? = null,
    val isWeeklyPopular: Boolean = false,
    val weeklyRank: Int? = null,
    val originalTitle: String = "",
    /** Per-title adult signal from the source (23 Dec 2026 audit):
     * Kakuyomu isSexual, Syosetsu isr15, IndoWebNovel adult label,
     * RanahNovel Mature/Smut genre, LightNovelsAI whole-source.
     * Metadata only; nothing hides or blocks on it. */
    val isAdult: Boolean = false,
    /** Source-locked chapters (premium/VIP/wait), display only. */
    val lockedChapters: List<ChapterItem> = emptyList(),
    /** Honest gap/premium note for the chapter list header,
     * e.g. chapters past a point are premium at the source. */
    val chapterNote: String = "",
    /** False when the chapter list is a partial fallback;
     * progress migration must wait for a complete list. */
    val chapterListComplete: Boolean = true,
    /** Chapter numbers encode volume*10000+chapter because the
     * source restarts numbering per volume (Kaori/RueNovel). */
    val volumeEncodedChapters: Boolean = false
)

@Immutable
data class UserProfile(
    val name: String,
    val username: String,
    val email: String,
    val bio: String,
    val totalCollections: Int,
    val totalReading: Int,
    val totalFinished: Int,
    val favoriteGenres: List<String>,
    val uid: Long = 80000001L,
    val usernameUpdatedAtMs: Long = 0L
)

@Immutable
data class NotificationSettings(
    val appNotification: Boolean = true,
    val emailNotification: Boolean = false,
    val newChapter: Boolean = true,
    val reviewReply: Boolean = true,
    val novelRecommendation: Boolean = false,
    val readingReminder: Boolean = true,
    val appUpdate: Boolean = true,
    val quietTimeEnabled: Boolean = true,
    val quietTimeRange: String = "22.00 – 07.00"
)

@Immutable
data class PrivacySettings(
    val profileVisibility: String = "Publik",
    val showLibrary: Boolean = false,
    val showReadingProgress: Boolean = false,
    val showRatingAndReview: Boolean = true
)

@Immutable
data class FaqItem(
    val question: String,
    val answer: String,
    val isExpanded: Boolean = false
)

@Immutable
data class ProfileMusicTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String,
    val durationText: String,
    val durationSeconds: Int,
    val startSeconds: Int = 0,
    val provider: String = "",
    val trackId: String = "",
    val previewUrl: String = "",
    val lyricOffsetMs: Long = 0L
)

