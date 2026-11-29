package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

object KomikIndoApi {
    private const val BASE_URL = "https://komikindo.ch"
    val ALLOWED_HOSTS = setOf("komikindo.ch", "www.komikindo.ch")
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            c.setRequestProperty("Referer", "$BASE_URL/")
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

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1,
        genre: String = "Semua",
        status: String = "Semua"
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val typeParam = when (typeFilter) {
            ComicType.MANGA -> "&type=Manga"
            ComicType.MANHWA -> "&type=Manhwa"
            ComicType.WEBTOON -> "&type=Manhua"
            null -> ""
        }
        val statusParam = when (status) {
            "Ongoing" -> "&status=Ongoing"
            "Tamat", "Completed" -> "&status=Completed"
            else -> ""
        }
        val genreParam = if (genre != "Semua" && genre.isNotBlank()) {
            val slug = genre.lowercase().replace(" ", "-")
            "&genre%5B%5D=$slug"
        } else ""
        val url = if (page <= 1) {
            "$BASE_URL/daftar-manga/?order=popular$typeParam$statusParam$genreParam"
        } else {
            "$BASE_URL/daftar-manga/page/$page/?order=popular$typeParam$statusParam$genreParam"
        }
        val cacheKey = "keiyoushi_komikindo_$url"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseKomikIndoList(html, typeFilter, status, genre)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$BASE_URL/?s=$enc"
        val cacheKey = "keiyoushi_komikindo_search_$enc"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        val parsed = parseKomikIndoList(html, typeFilter)
        if (typeFilter == null) parsed else parsed.filter { it.type == typeFilter }
    }

    private fun parseKomikIndoList(
        html: String,
        fallbackType: ComicType?,
        statusHint: String = "Semua",
        genreHint: String = "Semua"
    ): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val blocks = html.split("""<div class="animepost"""")
        for (i in 1 until blocks.size) {
            val block = blocks[i]
            val linkMatch = Regex("""href="(https?://komikindo\.ch/komik/([^"/]+)/?)"""").find(block)
                ?: continue
            val fullUrl = linkMatch.groupValues[1].trimEnd('/') + "/"
            val slug = linkMatch.groupValues[2]
            if (slug.isBlank() || !seen.add(slug)) continue

            val imgMatch = Regex("""<img[^>]+src="(https?://[^"]+)"""").find(block)
            val cover = imgMatch?.groupValues?.get(1)?.trim().orEmpty()

            val typeMatch = Regex("""class="typeflag\s+([^"]+)"""").find(block)
            val rawType = typeMatch?.groupValues?.get(1)?.trim().orEmpty()
            val comicType = when {
                rawType.equals("Manhwa", ignoreCase = true) -> ComicType.MANHWA
                rawType.equals("Manhua", ignoreCase = true) -> ComicType.WEBTOON
                rawType.equals("Manga", ignoreCase = true) -> ComicType.MANGA
                else -> fallbackType ?: ComicType.MANGA
            }

            val titleMatch = Regex("""<h4>\s*([^<]+?)\s*</h4>|<a[^>]+rel="bookmark"[^>]*>\s*([^<]+?)\s*</a>""", RegexOption.IGNORE_CASE)
                .findAll(block)
                .map { it.groupValues[1].ifBlank { it.groupValues[2] }.trim() }
                .firstOrNull { it.isNotBlank() }
                ?: Regex("""title="Komik\s+([^"]+)"""").find(block)?.groupValues?.get(1)
                ?: continue
            val title = ComicRepository.cleanComicTitle(decodeHtml(titleMatch))
            if (title.isBlank()) continue

            val resolvedStatus = when (statusHint) {
                "Ongoing" -> "Ongoing"
                "Tamat", "Completed" -> "Completed"
                else -> "Ongoing"
            }
            val resolvedGenres = if (genreHint != "Semua" && genreHint.isNotBlank()) {
                listOf(genreHint)
            } else {
                emptyList()
            }

            result.add(
                ComicItem(
                    id = "ki_$slug",
                    title = title,
                    type = comicType,
                    path = fullUrl,
                    coverUrl = cover,
                    status = resolvedStatus,
                    genres = resolvedGenres,
                    synopsis = ""
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val url = if (comic.path.startsWith("http")) comic.path else "$BASE_URL${comic.path}"
        val cacheKey = "keiyoushi_komikindo_detail_${comic.id}"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext comic

        val coverMatch = Regex("""<div class="thumb"[^>]*>[\s\S]*?<img[^>]+src="(https?://[^"]+)"""").find(html)
        val resolvedCover = coverMatch?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http") }
            ?: comic.coverUrl

        val synMatch = Regex("""<div[^>]+class="entry-content[^"]*"[^>]*>[\s\S]*?<p>([\s\S]*?)</p>""").find(html)
        val synopsis = decodeHtml(synMatch?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), " ").orEmpty())

        val statusMatch = Regex("""<span>\s*<b>\s*Status:\s*</b>\s*([^<]+)</span>""", RegexOption.IGNORE_CASE).find(html)
        val rawStatus = statusMatch?.groupValues?.get(1)?.trim().orEmpty()
        val resolvedStatus = when {
            rawStatus.contains("Berjalan", ignoreCase = true) || rawStatus.contains("Ongoing", ignoreCase = true) -> "Ongoing"
            rawStatus.contains("Tamat", ignoreCase = true) || rawStatus.contains("Completed", ignoreCase = true) -> "Completed"
            else -> comic.status
        }

        val genreBlock = Regex("""<div[^>]+class="genre-info[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val parsedGenres = Regex("""<a[^>]*>\s*([^<]+?)\s*</a>""", RegexOption.IGNORE_CASE)
            .findAll(genreBlock)
            .map { decodeHtml(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        val resolvedGenres = parsedGenres.ifEmpty { comic.genres }

        val numRegex = Regex("""(\d+(?:\.\d+)?)""")
        val tagRegex = Regex("<[^>]+>")
        val seenUrls = HashSet<String>()
        val rawChapters = ArrayList<Triple<String, String, Double>>()
        val lchxBlocks = html.split("""<span class="lchx">""")
        for (i in 1 until lchxBlocks.size) {
            val block = lchxBlocks[i]
            val endSpan = block.indexOf("</span>")
            val scoped = if (endSpan > 0) block.substring(0, endSpan) else block.take(400)
            val hrefIdx = scoped.indexOf("href=\"")
            if (hrefIdx < 0) continue
            val hrefEnd = scoped.indexOf("\"", hrefIdx + 6)
            if (hrefEnd <= hrefIdx + 6) continue
            val chUrl = scoped.substring(hrefIdx + 6, hrefEnd).trim()
            // Chapter links come from the scraped page: only komikindo.ch
            // links are kept.
            if (!chUrl.startsWith("http") || !isAllowedHost(chUrl, ALLOWED_HOSTS) || !seenUrls.add(chUrl)) continue

            val aClose = scoped.indexOf(">", hrefEnd)
            val aEnd = scoped.indexOf("</a>", aClose.coerceAtLeast(0))
            if (aClose < 0 || aEnd <= aClose) continue
            val chTitle = decodeHtml(scoped.substring(aClose + 1, aEnd).replace(tagRegex, " "))
            val num = (numRegex.find(chTitle) ?: numRegex.find(chUrl.trimEnd('/').substringAfterLast('/')))
                ?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
            rawChapters.add(Triple(chUrl, chTitle, num))
        }
        rawChapters.sortBy { it.third }

        val chapters = rawChapters.mapIndexed { idx, (chUrl, chTitle, _) ->
            ComicChapter(
                number = idx + 1,
                title = chTitle,
                path = chUrl
            )
        }

        comic.copy(
            coverUrl = resolvedCover,
            status = resolvedStatus,
            genres = resolvedGenres,
            synopsis = synopsis,
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val url = if (chapterUrl.startsWith("http")) chapterUrl else "$BASE_URL$chapterUrl"
        val cacheKey = "keiyoushi_komikindo_pages_$url"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { cachedHtml ->
            val cached = extractImages(cachedHtml)
            if (cached.isNotEmpty() && cached.none { it.contains("yuucdn.net", ignoreCase = true) }) {
                return@withContext cached
            }
        }

        val html = httpGet(url) ?: return@withContext emptyList()
        val images = extractImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putCachedApiResponse(cacheKey, html)
        }
        images
    }

    private fun extractImages(html: String): List<String> {
        val startIdx = html.indexOf("""id="chimg-auh"""")
        val scoped = if (startIdx >= 0) {
            val closeDiv = html.indexOf("</div>", startIdx)
            val fallbackEnd = listOf(
                html.indexOf("""class="nextprev"""", startIdx),
                html.indexOf("""class="navig"""", startIdx)
            ).filter { it > startIdx }.minOrNull()
            val endIdx = when {
                closeDiv > startIdx -> closeDiv
                fallbackEnd != null -> fallbackEnd.coerceAtMost(startIdx + 60000)
                else -> (startIdx + 50000).coerceAtMost(html.length)
            }
            html.substring(startIdx, endIdx)
        } else {
            html
        }
        val imgRegex = Regex("""<img[^>]+?(?:data-src|data-lazy-src|src)="(https?://[^"]+)"""", RegexOption.IGNORE_CASE)
        return imgRegex.findAll(scoped)
            .map {
                it.groupValues[1]
                    .trim()
                    .replace("&#038;", "&")
                    .replace("&amp;", "&")
            }
            .filter { url ->
                !url.contains("logo", ignoreCase = true) &&
                    !url.contains("data:image", ignoreCase = true) &&
                    !url.contains("youtube", ignoreCase = true) &&
                    !url.contains("youtu.be", ignoreCase = true) &&
                    !url.endsWith(".svg", ignoreCase = true)
            }
            .distinct()
            .toList()
    }

    private fun decodeHtml(raw: String): String {
        return raw
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
