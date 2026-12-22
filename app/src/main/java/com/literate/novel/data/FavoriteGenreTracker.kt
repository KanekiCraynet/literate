package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Favorite-genre scoring extracted verbatim from
 * [NovelRepository]. Novel lists and the profile stay owned by
 * NovelRepository and are reached through the callbacks below.
 */
internal class FavoriteGenreTracker(
    private val repoScope: CoroutineScope,
    private val novelsProvider: () -> List<Novel>,
    private val remoteNovelsProvider: () -> List<Novel>,
    private val userProfileProvider: () -> UserProfile,
    private val userProfileSetter: (UserProfile) -> Unit,
    private val persistProfile: () -> Unit
) {
    private val novels: List<Novel> get() = novelsProvider()
    private val remoteNovels: List<Novel> get() = remoteNovelsProvider()
    private var userProfile: UserProfile
        get() = userProfileProvider()
        set(value) = userProfileSetter(value)


    fun computeAccurateFavoriteGenres(): List<String> {
        val scores = mutableMapOf<String, Int>()
        fun addGenre(rawGenre: String, weight: Int) {
            val g = normalizeGenreLabel(rawGenre)
            if (g.isNotBlank()) {
                scores[g] = (scores[g] ?: 0) + weight
            }
        }

        (novels + remoteNovels)
            .distinctBy { it.id }
            .filter { it.bookshelf != null || it.readingProgress != null }
            .forEach { n ->
                val shelfWeight = if (n.bookshelf != null) 2 else 0
                val progressWeight = n.readingProgress?.let { 2 + (it.currentChapter / 5).coerceAtMost(6) } ?: 0
                val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
                n.genres.forEach { addGenre(it, totalWeight) }
            }

        val comicProgressById = GuestStorage.loadAllComicProgress().associateBy { it.comicId }
        val bookmarkedComics = BookshelfType.entries
            .flatMap { ComicRepository.getBookmarkedComics(it) }
            .distinctBy { it.id }
        val comicIds = (bookmarkedComics.map { it.id } + comicProgressById.keys).distinct()
        comicIds.forEach { cid ->
            val comic = ComicRepository.getComicById(cid) ?: return@forEach
            val shelfWeight = if (ComicRepository.getComicBookshelf(cid) != null) 2 else 0
            val progressWeight = comicProgressById[cid]?.let { 2 + (it.effectivePosition / 5).coerceAtMost(6) } ?: 0
            val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
            comic.genres.forEach { addGenre(it, totalWeight) }
        }

        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
            .map { it.key }
    }

    fun refreshFavoriteGenres() {
        repoScope.launch(Dispatchers.Default) {
            val computed = computeAccurateFavoriteGenres()
            withContext(Dispatchers.Main) {
                if (computed != userProfile.favoriteGenres) {
                    userProfile = userProfile.copy(favoriteGenres = computed)
                    persistProfile()
                }
            }
        }
    }

    companion object {
        fun normalizeGenreLabel(raw: String): String {
            val trimmed = raw.trim()
            return when (trimmed.lowercase()) {
                "bahasa indonesia", "indonesia", "english", "japanese", "korean", "chinese", "all", "semua" -> ""
                "aksi" -> "Action"
                "petualangan" -> "Adventure"
                "komedi" -> "Comedy"
                "fantasi" -> "Fantasy"
                "romantis", "romansa" -> "Romance"
                "supranatural" -> "Supernatural"
                "horor" -> "Horror"
                "misteri" -> "Mystery"
                "sejarah" -> "Historical"
                "olahraga" -> "Sports"
                "psikologis" -> "Psychological"
                "tragedi" -> "Tragedy"
                "kehidupan sekolah", "sekolah" -> "School Life"
                "seni bela diri", "bela diri" -> "Martial Arts"
                "fiksi ilmiah" -> "Sci-Fi"
                "penggalan kehidupan" -> "Slice of Life"
                "reinkarnasi" -> "Reincarnation"
                "sistem" -> "System"
                "dewasa" -> "Mature"
                "gelap" -> "Dark"
                else -> trimmed
            }
        }
    }
}
