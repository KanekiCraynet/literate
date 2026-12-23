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
    val offlineFingerprint: String? = null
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
            ((currentChapter.toFloat() / totalChapters) * 100).toInt()
                .coerceIn(0, 100)
        } else 0
}

enum class BookshelfType(val label: String) {
    WANT_TO_READ("Disimpan"),
    CURRENTLY_READING("Sedang Dibaca"),
    READ("Selesai Dibaca"),
    DNF("Did Not Finish")
}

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
     * RanahNovel Mature/Smut genre. LightNovelsAI is gated whole
     * by prefix in AgeGate instead. */
    val isAdult: Boolean = false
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

