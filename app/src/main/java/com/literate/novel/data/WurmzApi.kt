package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Powered by Keiyoushi Extensions (src/id/wurmz — wurmz.net)
 * Provides Bahasa Indonesia Manga, Manhwa, and Manhua catalogs & chapters.
 */
object WurmzApi {
    private const val BASE_URL = "https://wurmz.net"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 9000
            readTimeout = 14000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
            setRequestProperty("Referer", "$BASE_URL/")
        }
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

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val typeParam = when (typeFilter) {
            ComicType.MANGA -> "type=manga"
            ComicType.MANHWA -> "type=manhwa"
            ComicType.WEBTOON -> "type=manhua"
            null -> ""
        }
        val url = when {
            typeParam.isNotBlank() && page <= 1 -> "$BASE_URL/?$typeParam"
            typeParam.isNotBlank() -> "$BASE_URL/?$typeParam&page=$page"
            page <= 1 -> "$BASE_URL/populer"
            else -> "$BASE_URL/populer?page=$page"
        }
        val cacheKey = "keiyoushi_wurmz_$url"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseWurmzCards(html, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$BASE_URL/search?q=$enc"
        val cacheKey = "keiyoushi_wurmz_search_$enc"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        val parsed = parseWurmzCards(html, typeFilter)
        if (typeFilter == null) parsed else parsed.filter { it.type == typeFilter }
    }

    private fun parseWurmzCards(html: String, fallbackType: ComicType?): List<ComicItem> {
        val normalized = html.replace("\\\"", "\"")
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val blocks = normalized.split(""""className":"comic-card""")
        for (i in 1 until blocks.size) {
            val block = blocks[i]
            val hrefMatch = Regex(""""href":"(/detail/(manga|manhwa|manhua)/([^"/]+))"""").find(block)
                ?: continue
            val path = hrefMatch.groupValues[1]
            val typeStr = hrefMatch.groupValues[2]
            val slug = hrefMatch.groupValues[3]
            val id = "wz_${typeStr}_$slug"
            if (!seen.add(id)) continue

            val coverMatch = Regex(""""src":"(/covers/[^"]+)"""").find(block)
            val cover = coverMatch?.groupValues?.get(1)?.let { "$BASE_URL$it" }.orEmpty()

            val titleMatch = Regex(""""className":"comic-title[^"]*","children":"([^"]+)"""").find(block)
                ?: Regex(""""aria-label":"([^"]+)"""").find(block)
                ?: continue
            val title = decodeJsonText(titleMatch.groupValues[1])
            if (title.isBlank()) continue

            val comicType = when {
                typeStr.equals("manhwa", ignoreCase = true) -> ComicType.MANHWA
                typeStr.equals("manhua", ignoreCase = true) -> ComicType.WEBTOON
                typeStr.equals("manga", ignoreCase = true) -> ComicType.MANGA
                else -> fallbackType ?: ComicType.MANGA
            }

            val chMatch = Regex("""/chapter/(\d+)""").findAll(block)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .maxOrNull() ?: 0

            result.add(
                ComicItem(
                    id = id,
                    title = title,
                    type = comicType,
                    path = "$BASE_URL$path",
                    coverUrl = cover,
                    status = "Ongoing",
                    genres = listOf(comicType.label),
                    synopsis = "",
                    estimatedChapters = chMatch
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val url = if (comic.path.startsWith("http")) comic.path else "$BASE_URL${comic.path}"
        val cacheKey = "keiyoushi_wurmz_detail_${comic.id}"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext comic

        val unescaped = html.replace("\\\"", "\"")
        val descMatch = Regex(""""@type":"ComicSeries"[\s\S]*?"description":"((?:[^"\\]|\\.)*)"""").find(unescaped)
        val synopsis = decodeJsonText(descMatch?.groupValues?.get(1).orEmpty())
            .ifBlank { "Baca ${comic.title} Bahasa Indonesia di LITERATE." }

        val genreArrMatch = Regex(""""genre":\[([^\]]+)\]""").find(unescaped)
        val parsedGenres = genreArrMatch?.groupValues?.get(1)
            ?.let { raw ->
                Regex(""""([^"]+)"""").findAll(raw).map { it.groupValues[1].trim() }.toList()
            }.orEmpty()
        val resolvedGenres = parsedGenres.ifEmpty { comic.genres }

        val relPath = url.removePrefix(BASE_URL)
        val chRegex = Regex("""href="(${Regex.escape(relPath)}/chapter/([^"/]+))"""")
        val rawChapters = chRegex.findAll(unescaped)
            .map { m -> m.groupValues[1] to m.groupValues[2] }
            .toList()
            .distinctBy { it.first }
            .sortedBy { (_, numStr) -> numStr.toDoubleOrNull() ?: 0.0 }

        val chapters = rawChapters.mapIndexed { idx, (chPath, numStr) ->
            ComicChapter(
                number = idx + 1,
                title = "Chapter $numStr",
                path = "$BASE_URL$chPath"
            )
        }

        val statusMatch = Regex(""""status"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(unescaped)
            ?: Regex("""Status[\s\S]{0,120}\b(Completed|Tamat|Finished|Ongoing|Publishing|Berjalan)\b""", RegexOption.IGNORE_CASE).find(unescaped)
        val rawStatus = statusMatch?.groupValues?.get(1).orEmpty().trim()
        val resolvedStatus = when {
            rawStatus.contains("completed", ignoreCase = true) ||
                rawStatus.contains("tamat", ignoreCase = true) ||
                rawStatus.contains("finished", ignoreCase = true) -> "Tamat"
            rawStatus.contains("ongoing", ignoreCase = true) ||
                rawStatus.contains("publishing", ignoreCase = true) ||
                rawStatus.contains("berjalan", ignoreCase = true) -> "Ongoing"
            else -> comic.status
        }

        comic.copy(
            status = resolvedStatus,
            genres = resolvedGenres,
            synopsis = synopsis,
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val url = if (chapterUrl.startsWith("http")) chapterUrl else "$BASE_URL$chapterUrl"
        val cacheKey = "keiyoushi_wurmz_pages_v2_$url"
        val cached = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { extractImages(it) }.orEmpty()
        val images = if (cached.isNotEmpty()) cached else {
            val html = httpGet(url) ?: return@withContext emptyList()
            extractImages(html).also {
                if (it.isNotEmpty()) LiterateCache.putCachedApiResponse(cacheKey, html)
            }
        }
        // Fallback away from dead yuucdn.net mirror to KomikIndo
        if (images.isEmpty() || images.any { it.contains("yuucdn.net", ignoreCase = true) }) {
            val m = Regex("""/manga/([^/]+)/chapter-([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE).find(url)
            if (m != null) {
                val slug = m.groupValues[1]
                val rawNum = m.groupValues[2]
                val padded = if (!rawNum.contains('.')) rawNum.padStart(2, '0') else rawNum
                val kiPadded = KomikIndoApi.fetchChapterPages("https://komikindo.ch/$slug-chapter-$padded/")
                if (kiPadded.isNotEmpty()) return@withContext kiPadded
                if (padded != rawNum) {
                    val kiRaw = KomikIndoApi.fetchChapterPages("https://komikindo.ch/$slug-chapter-$rawNum/")
                    if (kiRaw.isNotEmpty()) return@withContext kiRaw
                }
            }
        }
        images
    }

    private fun extractImages(html: String): List<String> {
        val unescaped = html.replace("\\\"", "\"")
        val imgStart = unescaped.indexOf("\"images\":[")
        val scope = if (imgStart >= 0) {
            val imgEnd = unescaped.indexOf("]", imgStart)
            if (imgEnd > imgStart) unescaped.substring(imgStart, imgEnd) else unescaped
        } else {
            unescaped
        }
        val imgRegex = Regex("""https?://[^"'\s\\]+\.(?:jpg|jpeg|png|webp)(?:\?[^"'\s\\]*)?""", RegexOption.IGNORE_CASE)
        return imgRegex.findAll(scope)
            .map { it.value.trim() }
            .filter {
                !it.contains("/covers/", ignoreCase = true) &&
                    !it.contains("mirrorku", ignoreCase = true) &&
                    !it.contains("favicon", ignoreCase = true) &&
                    !it.contains("icon-", ignoreCase = true)
            }
            .distinct()
            .toList()
    }

    private fun decodeJsonText(raw: String): String {
        return raw
            .replace("\\n", "\n")
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
