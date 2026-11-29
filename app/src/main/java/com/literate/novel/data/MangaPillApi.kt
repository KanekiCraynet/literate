package com.literate.novel.data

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
    val number: Int,
    val title: String,
    val path: String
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
    val estimatedChapters: Int = 0
)

object MangaPillApi {
    private const val BASE_URL = "https://mangapill.com"
    val ALLOWED_HOSTS = setOf("mangapill.com", "www.mangapill.com")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 12000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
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
            val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
                ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
                ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
                ?: return@withContext emptyList()

            parseSearchHtml(html, typeFilter ?: ComicType.MANGA)
        }

    private fun parseSearchHtml(html: String, defaultType: ComicType): List<ComicItem> {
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
            val inferredType = when {
                defaultType != ComicType.MANGA -> defaultType
                title.contains("Solo", true) || title.contains("Tower", true) || title.contains("Omniscient", true) -> ComicType.MANHWA
                else -> ComicType.MANGA
            }
            result.add(
                ComicItem(
                    id = "mp_$idPart",
                    title = title,
                    type = inferredType,
                    path = path,
                    coverUrl = cover,
                    status = "Ongoing",
                    genres = listOf(inferredType.label, "Action")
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
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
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
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        // chapterPath must be a site path ("/chapters/..."), never a full URL.
        if (!chapterPath.startsWith("/")) return@withContext emptyList()
        val url = "$BASE_URL$chapterPath"
        val cacheKey = "mangapill_pages_$chapterPath"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: return@withContext emptyList()

        val imgRegex = Regex("""data-src="(https://[^"]+\.(?:jpeg|jpg|png|webp)[^"]*)"""", RegexOption.IGNORE_CASE)
        imgRegex.findAll(html).map { it.groupValues[1].trim() }.distinct().toList()
    }
}
