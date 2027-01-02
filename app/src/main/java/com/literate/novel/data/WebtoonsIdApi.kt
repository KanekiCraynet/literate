package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import com.literate.novel.core.AppLog

object WebtoonsIdApi {
    private const val WEB_BASE = "https://www.webtoons.com"
    private const val MOBILE_BASE = "https://m.webtoons.com"
    val ALLOWED_HOSTS = setOf("www.webtoons.com", "m.webtoons.com")
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun httpGet(url: String, mobile: Boolean = false, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        return ResilientHttp.getText(
            url, allowedHosts,
            mapOf(
                "User-Agent" to if (mobile) MOBILE_UA else DESKTOP_UA,
                "Accept" to "text/html,application/json,application/xhtml+xml",
                "Referer" to "$WEB_BASE/"
            )
        ).body
    }

    suspend fun fetchCatalog(
        page: Int = 1,
        query: String = "",
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        if (query.isNotBlank()) {
            if (page > 1) return@withContext emptyList()
            val enc = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "$WEB_BASE/id/search?keyword=$enc"
            val cacheKey = "keiyoushi_webtoons_id_search_$enc"
            val html = LiterateCache.cachedApiResponse(cacheKey, { ProviderPayload.isHtml(it, "webtoons") }) { httpGet(url, mobile = false) }
                ?: return@withContext providerFailure("WebtoonsId", failOnError)
            return@withContext parseWebtoonsCards(html)
        }

        val url = "$WEB_BASE/id/originals"
        val cacheKey = "keiyoushi_webtoons_id_originals"
        val html = LiterateCache.cachedApiResponse(cacheKey, { ProviderPayload.isHtml(it, "webtoons") }) { httpGet(url, mobile = false) }
            ?: return@withContext providerFailure("WebtoonsId", failOnError)

        val all = parseWebtoonsCards(html)
        val pageSize = 30
        val fromIdx = (page.coerceAtLeast(1) - 1) * pageSize
        if (fromIdx >= all.size) emptyList()
        else all.subList(fromIdx, (fromIdx + pageSize).coerceAtMost(all.size))
    }

    internal fun parseWebtoonsCards(html: String): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val cardRegex = Regex(
            """<a\s+href="(https?://www\.webtoons\.com/id/([^/]+)/([^/]+)/list\?title_no=(\d+))"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        for (m in cardRegex.findAll(html)) {
            // Bound the parse: a pathological page must not
            // materialize an unbounded catalog.
            if (result.size >= MAX_CARDS) break
            val fullUrl = m.groupValues[1]
            val genreRaw = m.groupValues[2]
            val titleNo = m.groupValues[4]
            val inner = m.groupValues[5]
            if (!seen.add(titleNo)) continue

            val imgMatch = Regex("""<img[^>]+(?:src|data-url)="(https?://[^"]+)"""", RegexOption.IGNORE_CASE).find(inner)
            val cover = imgMatch?.groupValues?.get(1)?.trim().orEmpty()

            val titleMatch = Regex("""<(?:strong|p|div)[^>]+class="(?:title|subj)[^"]*"[^>]*>\s*([^<]+?)\s*</(?:strong|p|div)>""", RegexOption.IGNORE_CASE).find(inner)
            val title = decodeHtml(titleMatch?.groupValues?.get(1).orEmpty())
            if (title.isBlank()) continue

            val genreMatch = Regex("""<div[^>]+class="genre"[^>]*>\s*([^<]+?)\s*</div>""", RegexOption.IGNORE_CASE).find(inner)
            val genreLabel = decodeHtml(genreMatch?.groupValues?.get(1).orEmpty())
                .ifBlank { genreRaw.replace("-", " ").replaceFirstChar { it.uppercase() } }

            result.add(
                ComicItem(
                    id = "wt_$titleNo",
                    title = title,
                    type = ComicType.WEBTOON,
                    path = fullUrl,
                    coverUrl = cover,
                    status = "Unknown",
                    genres = listOf(genreLabel),
                    synopsis = ""
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val titleNo = comic.id.removePrefix("wt_")
        // titleNo is interpolated into the mobile API path: it must be numeric.
        if (titleNo.toLongOrNull() == null) return@withContext comic
        // comic.path may be a full webtoons.com URL or a site path; any other
        // host is refused instead of being fetched.
        val mobileListUrl = when {
            comic.path.startsWith("/") -> "$MOBILE_BASE${comic.path}"
            isAllowedHost(comic.path, setOf("www.webtoons.com")) ->
                comic.path.replace("https://www.webtoons.com", MOBILE_BASE)
            else -> return@withContext comic
        }
        val detailCacheKey = "keiyoushi_webtoons_detail_$titleNo"
        val detailHtml = LiterateCache.cachedApiResponse(detailCacheKey, { ProviderPayload.isHtml(it, "synopsis", "titleStatusString") }) { httpGet(mobileListUrl, mobile = true) }
            .orEmpty()

        val synopsisMatch = Regex(""""synopsis":"((?:[^"\\]|\\.)*)"""").find(detailHtml)
        val synopsis = decodeJsonString(synopsisMatch?.groupValues?.get(1).orEmpty())

        val statusMatch = Regex(""""titleStatusString":"((?:[^"\\]|\\.)*)"""").find(detailHtml)
        val rawStatusText = decodeJsonString(statusMatch?.groupValues?.get(1).orEmpty())
        val statusText = when {
            rawStatusText.contains("COMPLETED", ignoreCase = true) ||
                rawStatusText.contains("Tamat", ignoreCase = true) ||
                rawStatusText.equals("END", ignoreCase = true) -> "Completed"
            rawStatusText.contains("ONGOING", ignoreCase = true) ||
                rawStatusText.contains("Bersambung", ignoreCase = true) -> "Ongoing"
            else -> comic.status
        }

        // Episodes page at 1000: series past that cap lost
        // every later episode. Walk pages until a short page
        // or a page with no new episode numbers (an API that
        // ignores the page parameter repeats page 1, which
        // the dedupe reads as the end), bounded overall.
        val chapters = ArrayList<ComicChapter>()
        val seenEpisodes = HashSet<Int>()
        var epPage = 1
        while (epPage <= MAX_EPISODE_PAGES) {
            val epCacheKey =
                "keiyoushi_webtoons_eps_${titleNo}_p$epPage"
            val epUrl = "$MOBILE_BASE/api/v1/webtoon/$titleNo" +
                "/episodes?pageSize=$EPISODE_PAGE_SIZE&page=$epPage"
            val epJsonRaw = LiterateCache.cachedApiResponse(
                epCacheKey,
                { ProviderPayload.isJsonObjectField(it, "result") }
            ) { httpGet(epUrl, mobile = true) }
            val pageChapters = parseEpisodes(epJsonRaw)
            if (pageChapters.isEmpty()) break
            val fresh = pageChapters.filter {
                seenEpisodes.add(it.number)
            }
            if (fresh.isEmpty()) break
            chapters.addAll(fresh)
            if (pageChapters.size < EPISODE_PAGE_SIZE) break
            epPage++
        }
        chapters.sortBy { it.number }

        comic.copy(
            status = statusText,
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters }
        )
    }

    private const val MAX_CARDS = 1000
    private const val EPISODE_PAGE_SIZE = 1000
    private const val MAX_EPISODE_PAGES = 10
    private const val MAX_CHAPTER_IMAGES = 1000

    /** One episodes-API page; empty on any shape failure. */
    internal fun parseEpisodes(epJsonRaw: String?): List<ComicChapter> {
        if (epJsonRaw.isNullOrBlank()) return emptyList()
        val chapters = ArrayList<ComicChapter>()
        try {
            val root = JSONObject(epJsonRaw)
            val list = root.optJSONObject("result")
                ?.optJSONArray("episodeList") ?: return emptyList()
            for (i in 0 until minOf(list.length(), EPISODE_PAGE_SIZE)) {
                val obj = list.optJSONObject(i) ?: continue
                val epNo = obj.optInt("episodeNo", i + 1)
                val epTitle = obj.optString(
                    "episodeTitle", "Episode $epNo"
                )
                val viewerLink = obj.optString("viewerLink", "")
                if (viewerLink.isBlank()) continue
                // viewerLink comes from the API JSON: it must be a
                // site path or a webtoons.com URL, never another host.
                val chPath = if (viewerLink.startsWith("/")) {
                    "$WEB_BASE$viewerLink"
                } else if (isAllowedHost(viewerLink, ALLOWED_HOSTS)) {
                    viewerLink
                } else ""
                if (chPath.isNotBlank()) {
                    chapters.add(
                        ComicChapter(
                            number = epNo,
                            title = epTitle,
                            path = chPath
                        )
                    )
                }
            }
        } catch (e: Exception) {
            AppLog.swallowed("WebtoonsIdApi", e)
        }
        return chapters
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val url = if (chapterUrl.startsWith("http")) chapterUrl else "$WEB_BASE$chapterUrl"
        val cacheKey = "keiyoushi_webtoons_pages_$url"
        LiterateCache.getValidatedApiResponse(cacheKey, allowExpired = true) {
            extractViewerImages(it).isNotEmpty()
        }?.let { cachedHtml ->
            val cached = extractViewerImages(cachedHtml)
            if (cached.isNotEmpty()) return@withContext cached
        }

        val html = httpGet(url, mobile = false) ?: return@withContext emptyList()
        val images = extractViewerImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putValidatedApiResponse(cacheKey, html) {
                extractViewerImages(it).isNotEmpty()
            }
        }
        images
    }

    private fun extractViewerImages(html: String): List<String> {
        val imgRegex = Regex(
            """<img[^>]+class="[^"]*\b_images\b[^"]*"[^>]+data-url="(https?://[^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        return imgRegex.findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { !it.contains("bg_transparency", ignoreCase = true) }
            .distinct()
            .take(MAX_CHAPTER_IMAGES)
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

    private fun decodeJsonString(raw: String): String {
        return raw
            .replace("\\n", "\n")
            .replace("\\\"", "\"")
            .replace("\\/", "/")
            .trim()
    }
}
