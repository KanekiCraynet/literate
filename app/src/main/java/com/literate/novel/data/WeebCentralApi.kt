package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

object WeebCentralApi {
    private const val BASE_URL = "https://weebcentral.com"
    val ALLOWED_HOSTS = setOf("weebcentral.com", "www.weebcentral.com")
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

    suspend fun searchComics(query: String, typeFilter: ComicType? = null): List<ComicItem> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isBlank()) return@withContext emptyList()
            val enc = URLEncoder.encode(trimmed, "UTF-8")
            val url = "$BASE_URL/search/data?text=$enc"
            val cacheKey = "keiyoushi_weebcentral_search_$enc"
            val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
                ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
                ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
                ?: return@withContext emptyList()

            val result = ArrayList<ComicItem>()
            val seen = HashSet<String>()
            val blocks = html.split("""<article""")
            for (i in 1 until blocks.size) {
                val block = blocks[i]
                val linkMatch = Regex("""href="(https?://weebcentral\.com/series/([A-Za-z0-9]+)/([^"]+))"""").find(block)
                    ?: continue
                val fullUrl = linkMatch.groupValues[1]
                val seriesId = linkMatch.groupValues[2]
                if (!seen.add(seriesId)) continue

                val imgMatch = Regex("""<img[^>]+src="([^"]+)"""").find(block)
                val cover = imgMatch?.groupValues?.get(1)?.trim().orEmpty()

                val titleMatch = Regex("""class="[^"]*link-hover[^"]*"[^>]*>\s*([^<]+?)\s*</a>""").find(block)
                val rawTitle = decodeHtml(titleMatch?.groupValues?.get(1).orEmpty())
                if (rawTitle.isBlank()) continue

                val inferredType = typeFilter ?: ComicType.MANGA
                result.add(
                    ComicItem(
                        id = "wc_$seriesId",
                        title = rawTitle,
                        type = inferredType,
                        path = fullUrl,
                        coverUrl = cover,
                        status = "Ongoing",
                        genres = listOf(inferredType.label),
                        synopsis = ""
                    )
                )
            }
            result
        }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val seriesId = comic.id.removePrefix("wc_")
        // seriesId is interpolated into the chapter-list path: only a safe
        // id token may be used.
        if (!isPathSafeToken(seriesId)) return@withContext comic
        val seriesUrl = if (comic.path.startsWith("http")) comic.path else "$BASE_URL${comic.path}"

        val detailCacheKey = "keiyoushi_wc_detail_$seriesId"
        val detailHtml = LiterateCache.getCachedApiResponse(detailCacheKey, allowExpired = false)
            ?: httpGet(seriesUrl)?.also { LiterateCache.putCachedApiResponse(detailCacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(detailCacheKey, allowExpired = true)
            .orEmpty()

        val synMatch = Regex("""<p[^>]+class="[^"]*whitespace-pre-wrap[^"]*"[^>]*>([\s\S]*?)</p>""").find(detailHtml)
        val synopsis = decodeHtml(synMatch?.groupValues?.get(1).orEmpty())

        val chListUrl = "$BASE_URL/series/$seriesId/full-chapter-list"
        val chCacheKey = "keiyoushi_wc_chapters_$seriesId"
        val chHtml = LiterateCache.getCachedApiResponse(chCacheKey, allowExpired = false)
            ?: httpGet(chListUrl)?.also { LiterateCache.putCachedApiResponse(chCacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(chCacheKey, allowExpired = true)
            .orEmpty()

        val chRegex = Regex(
            """<a\s+href="(/chapters/([A-Za-z0-9]+))"[^>]*>[\s\S]*?<span class="grow[^"]*">\s*<span[^>]*>([^<]+)</span>""",
            RegexOption.IGNORE_CASE
        )
        val rawChapters = chRegex.findAll(chHtml).map { m ->
            val chPath = m.groupValues[1]
            val chTitle = decodeHtml(m.groupValues[3])
            chPath to chTitle
        }.toList().distinctBy { it.first }
            .sortedBy { (_, chTitle) ->
                Regex("""(\d+(?:\.\d+)?)""").find(chTitle)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
            }

        val chapters = rawChapters.mapIndexed { idx, (chPath, chTitle) ->
            ComicChapter(
                number = idx + 1,
                title = chTitle,
                path = "$BASE_URL$chPath"
            )
        }

        comic.copy(
            synopsis = synopsis,
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val base = if (chapterUrl.startsWith("http")) chapterUrl else "$BASE_URL$chapterUrl"
        val url = "$base/images?is_prev=False&current_page=1&reading_style=long_strip"
        val cacheKey = "keiyoushi_wc_pages_$base"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { cachedHtml ->
            val cached = extractImages(cachedHtml)
            if (cached.isNotEmpty()) return@withContext cached
        }

        val html = httpGet(url) ?: return@withContext emptyList()
        val images = extractImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putCachedApiResponse(cacheKey, html)
        }
        images
    }

    private fun extractImages(html: String): List<String> {
        val imgRegex = Regex("""<img[^>]+src="(https?://[^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        return imgRegex.findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { !it.contains("/static/") && !it.endsWith(".svg") }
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
