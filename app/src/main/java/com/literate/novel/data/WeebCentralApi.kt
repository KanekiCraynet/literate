package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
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
        return ResilientHttp.getText(url, allowedHosts, mapOf("User-Agent" to USER_AGENT, "Accept" to "text/html,application/xhtml+xml", "Referer" to "$BASE_URL/")).body
    }

    suspend fun searchComics(query: String, typeFilter: ComicType? = null): List<ComicItem> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isBlank()) return@withContext emptyList()
            val enc = URLEncoder.encode(trimmed, "UTF-8")
            val url = "$BASE_URL/search/data?text=$enc"
            val cacheKey = "keiyoushi_weebcentral_search_$enc"
            val html = LiterateCache.cachedApiResponse(cacheKey, { it.contains("<article") && !ProviderPayload.isErrorPage(it) }) { httpGet(url) }
                ?: return@withContext emptyList()

            parseSearchHtml(html, typeFilter)
        }

    /**
     * Search blocks carry Status/Type/Author(s)/Tag(s) lines;
     * parse them instead of stamping Ongoing + the type label.
     */
    internal fun parseSearchHtml(
        html: String,
        typeFilter: ComicType?
    ): List<ComicItem> {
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

            val rawType = labeledValue(block, "Type")
            val type = when {
                rawType.contains("manhwa", true) -> ComicType.MANHWA
                rawType.contains("manhua", true) -> ComicType.WEBTOON
                rawType.contains("manga", true) -> ComicType.MANGA
                else -> typeFilter ?: ComicType.MANGA
            }
            val rawStatus = labeledValue(block, "Status")
            val status = when {
                rawStatus.contains("complete", true) -> "Completed"
                rawStatus.contains("ongoing", true) -> "Ongoing"
                rawStatus.isNotBlank() -> rawStatus
                else -> "Unknown"
            }
            val tags = labeledValue(block, "Tag(s)")
                .split(",").map { it.trim() }.filter { it.isNotBlank() }
            result.add(
                ComicItem(
                    id = "wc_$seriesId",
                    title = rawTitle,
                    type = type,
                    path = fullUrl,
                    coverUrl = cover,
                    status = status,
                    genres = tags,
                    synopsis = "",
                    isAdult = comicAdultSignal(tags),
                    author = labeledValue(block, "Author(s)")
                )
            )
        }
        return result
    }

    /** Text after a `<strong>Label:</strong>` line, tags stripped,
     * up to the next label or block end. */
    private fun labeledValue(block: String, label: String): String {
        val m = Regex(
            """<strong>\s*${Regex.escape(label)}\s*:?\s*</strong>([\s\S]*?)(?=<strong>|</div>|</article>|$)""",
            RegexOption.IGNORE_CASE
        ).find(block) ?: return ""
        return decodeHtml(m.groupValues[1].replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ").trim().trim(',')
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val seriesId = comic.id.removePrefix("wc_")
        // seriesId is interpolated into the chapter-list path: only a safe
        // id token may be used.
        if (!isPathSafeToken(seriesId)) return@withContext comic
        val seriesUrl = if (comic.path.startsWith("http")) comic.path else "$BASE_URL${comic.path}"

        val detailCacheKey = "keiyoushi_wc_detail_$seriesId"
        val detailHtml = LiterateCache.cachedApiResponse(detailCacheKey, { ProviderPayload.isHtml(it, "whitespace-pre-wrap", "weebcentral") }) { httpGet(seriesUrl) }
            .orEmpty()

        val synMatch = Regex("""<p[^>]+class="[^"]*whitespace-pre-wrap[^"]*"[^>]*>([\s\S]*?)</p>""").find(detailHtml)
        val synopsis = decodeHtml(synMatch?.groupValues?.get(1).orEmpty())

        val chListUrl = "$BASE_URL/series/$seriesId/full-chapter-list"
        val chCacheKey = "keiyoushi_wc_chapters_$seriesId"
        val chHtml = LiterateCache.cachedApiResponse(chCacheKey, { it.contains("/chapters/") && !ProviderPayload.isErrorPage(it) }) { httpGet(chListUrl) }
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
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters }
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val base = if (chapterUrl.startsWith("http")) chapterUrl else "$BASE_URL$chapterUrl"
        val url = "$base/images?is_prev=False&current_page=1&reading_style=long_strip"
        val cacheKey = "keiyoushi_wc_pages_$base"
        LiterateCache.getValidatedApiResponse(cacheKey, allowExpired = true) {
            extractImages(it).isNotEmpty()
        }?.let { cachedHtml ->
            val cached = extractImages(cachedHtml)
            if (cached.isNotEmpty()) return@withContext cached
        }

        val html = httpGet(url) ?: return@withContext emptyList()
        val images = extractImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putValidatedApiResponse(cacheKey, html) {
                extractImages(it).isNotEmpty()
            }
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
