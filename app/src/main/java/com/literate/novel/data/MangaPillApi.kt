package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

enum class ComicType(val label: String) {
    MANGA("Manga"),
    MANHWA("Manhwa"),
    WEBTOON("Webtoon")
}

@androidx.compose.runtime.Immutable
data class ComicChapter(
    /** Provider chapter label/identity (may start at 50, have gaps). */
    val number: Int,
    val title: String,
    val path: String,
    /**
     * 1-based position in the sanitized chapter list, 0 when unknown.
     * Progress/completion are positional; [number] is identity only.
     * Conflating them saved chapter 50 of [50, 51, 53] as 3/3 finished.
     */
    val position: Int = 0
)

@androidx.compose.runtime.Immutable
data class ComicItem(
    val id: String,
    val title: String,
    val type: ComicType,
    val path: String,
    val coverUrl: String,
    val status: String,
    val genres: List<String>,
    val synopsis: String = "",
    val chapters: List<ComicChapter> = emptyList(),
    val estimatedChapters: Int = 0,
    /** Per-title 18+ signal (adult genre/tag); whole-source
     * adult ids are gated separately by [AgeGate.isAdultItem]. */
    val isAdult: Boolean = false,
    val author: String = ""
)

private val COMIC_ADULT_GENRES = setOf(
    "ecchi", "mature", "hentai", "18+", "adult", "smut"
)

/** True when any genre/tag is an adult signal. */
internal fun comicAdultSignal(genres: List<String>): Boolean =
    genres.any { genre ->
        val g = genre.trim().lowercase()
        g in COMIC_ADULT_GENRES || g.contains("18+")
    }

/**
 * Ingestion normalization: derive [ComicItem.isAdult] from the
 * genres the source actually stated and drop legacy type-label
 * "genres" (Manga/Manhwa/Webtoon prepended by old parsers and
 * still sitting in catalog/shelf caches).
 */
internal fun ComicItem.normalizedComic(): ComicItem {
    val cleanGenres = genres.filterNot { genre ->
        ComicType.entries.any { it.label.equals(genre.trim(), ignoreCase = true) }
    }
    val adult = isAdult || comicAdultSignal(cleanGenres)
    return if (cleanGenres == genres && adult == isAdult) this
    else copy(genres = cleanGenres, isAdult = adult)
}

/**
 * Central per-title adult gate for catalog/search ingestion:
 * normalize, remember adult ids so shelves/offline entries stay
 * gated, and hide adult items while the gate is locked.
 */
internal fun gateAdultComics(
    items: List<ComicItem>,
    adultUnlocked: Boolean
): List<ComicItem> {
    val normalized = items.map { it.normalizedComic() }
    AgeGate.rememberAdultItems(
        normalized.filter { it.isAdult }.map { it.id }
    )
    return if (adultUnlocked) normalized
    else normalized.filterNot { it.isAdult || AgeGate.isAdultItem(it.id) }
}

/** Honest genre/status filter over real source fields only:
 * unknown genre/status never matches a specific filter. */
internal fun matchesComicFilter(
    item: ComicItem,
    genre: String,
    status: String
): Boolean {
    val genreOk = genre == "Semua" || genre.isBlank() ||
        item.genres.any { it.equals(genre, ignoreCase = true) }
    val statusOk = when (status) {
        "Semua", "" -> true
        "Completed" -> item.status.lowercase() in
            setOf("completed", "complete", "tamat", "finished", "end")
        "Ongoing" -> item.status.lowercase() in
            setOf("ongoing", "berjalan", "publishing")
        else -> item.status.equals(status, ignoreCase = true)
    }
    return genreOk && statusOk
}

object MangaPillApi {
    private const val BASE_URL = "https://mangapill.com"
    val ALLOWED_HOSTS = setOf("mangapill.com", "www.mangapill.com")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        return ResilientHttp.getText(url, allowedHosts, mapOf("User-Agent" to USER_AGENT, "Accept" to "text/html,application/xhtml+xml")).body
    }

    suspend fun searchComics(query: String, typeFilter: ComicType? = null, page: Int = 1): List<ComicItem> =
        withContext(Dispatchers.IO) {
            val sb = StringBuilder("$BASE_URL/search?page=$page&")
            if (query.isNotBlank()) {
                sb.append("q=").append(URLEncoder.encode(query.trim(), "UTF-8")).append("&")
            }
            if (typeFilter == ComicType.MANGA) {
                sb.append("type=manga")
            } else if (typeFilter == ComicType.MANHWA) {
                sb.append("type=manhua")
            }
            val url = sb.toString().trimEnd('&', '?')
            val cacheKey = "mangapill_search_$url"
            val html = LiterateCache.cachedApiResponse(cacheKey, { ProviderPayload.isHtml(it, "mangapill") }) { httpGet(url) }
                ?: return@withContext emptyList()

            parseSearchHtml(html, typeFilter ?: ComicType.MANGA)
        }

    internal fun parseSearchHtml(html: String, defaultType: ComicType): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val cardRegex = Regex(
            """<a\s+href="(/manga/\d+/[^"]+)"[^>]*class="relative block"[^>]*>\s*<figure[^>]*>\s*<img[^>]+data-src="([^"]+)"[^>]*alt="([^"]*)"[\s\S]*?<div\s+class="mt-3 font-black[^"]*">([^<]+)</div>""",
            RegexOption.IGNORE_CASE
        )
        for (m in cardRegex.findAll(html)) {
            val path = m.groupValues[1].trim()
            if (!seen.add(path)) continue
            val cover = m.groupValues[2].trim()
            val title = m.groupValues[4].trim()
                .replace("&#39;", "'")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
            val idPart = path.removePrefix("/manga/").substringBefore("/")
            // Search cards state no type/genre/status: keep the
            // requested type filter as the type and leave the
            // rest unknown instead of guessing from the title.
            result.add(
                ComicItem(
                    id = "mp_$idPart",
                    title = title,
                    type = defaultType,
                    path = path,
                    coverUrl = cover,
                    status = "Unknown",
                    genres = emptyList()
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        // comic.path must be a site path ("/manga/..."), never a full URL.
        if (!comic.path.startsWith("/")) return@withContext comic
        val url = "$BASE_URL${comic.path}"
        val cacheKey = "mangapill_detail_${comic.id}"
        val html = LiterateCache.cachedApiResponse(cacheKey, { ProviderPayload.isHtml(it, "/chapters/") }) { httpGet(url) }
            ?: return@withContext comic

        val coverMatch = Regex("""<img[^>]+data-src="(https://[^"]+)"[^>]*class="[^"]*object-cover""").find(html)
            ?: Regex("""<meta\s+property="og:image"\s+content="([^"]+)"""").find(html)
        val resolvedCover = comic.coverUrl.ifBlank { coverMatch?.groupValues?.get(1)?.trim() ?: "" }

        val synMatch = Regex("""<p\s+class="text-sm text--secondary">([^<]+)</p>""").find(html)
        val synopsis = synMatch?.groupValues?.get(1)?.trim()
            ?.replace("&#39;", "'")
            ?.replace("&amp;", "&")
            ?.ifBlank { comic.synopsis }
            ?: comic.synopsis

        val chRegex = Regex("""href="(/chapters/[^"]+)"[^>]*>([^<]+)<""")
        val rawChapters = chRegex.findAll(html).map { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        }.toList().distinctBy { it.first }
            .sortedBy { (_, chTitle) ->
                Regex("""(\d+(?:\.\d+)?)""").find(chTitle)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
            }

        val chapters = rawChapters.mapIndexed { idx, (chPath, chTitle) ->
            ComicChapter(
                number = idx + 1,
                title = chTitle.replace(Regex("\\s+"), " ").trim(),
                path = chPath
            )
        }

        comic.copy(
            coverUrl = resolvedCover,
            synopsis = synopsis,
            chapters = chapters.ifEmpty { comic.chapters }
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        // chapterPath must be a site path ("/chapters/..."), never a full URL.
        if (!chapterPath.startsWith("/")) return@withContext emptyList()
        val url = "$BASE_URL$chapterPath"
        val cacheKey = "mangapill_pages_$chapterPath"
        val pageValidator: (String) -> Boolean =
            { ProviderPayload.isHtml(it, "data-src=\"https://") }
        val html = LiterateCache.getValidatedApiResponse(
            cacheKey, allowExpired = true, pageValidator
        ) ?: httpGet(url)?.also {
            LiterateCache.putValidatedApiResponse(cacheKey, it, pageValidator)
        }?.takeIf(pageValidator)
            ?: return@withContext emptyList()

        val imgRegex = Regex("""data-src="(https://[^"]+\.(?:jpeg|jpg|png|webp)[^"]*)"""", RegexOption.IGNORE_CASE)
        imgRegex.findAll(html).map { it.groupValues[1].trim() }.distinct().toList()
    }
}
