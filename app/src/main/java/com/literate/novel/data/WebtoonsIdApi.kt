package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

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
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("User-Agent", if (mobile) MOBILE_UA else DESKTOP_UA)
            c.setRequestProperty("Accept", "text/html,application/json,application/xhtml+xml")
            c.setRequestProperty("Referer", "$WEB_BASE/")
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
        page: Int = 1,
        query: String = ""
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        if (query.isNotBlank()) {
            if (page > 1) return@withContext emptyList()
            val enc = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "$WEB_BASE/id/search?keyword=$enc"
            val cacheKey = "keiyoushi_webtoons_id_search_$enc"
            val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
                ?: httpGet(url, mobile = false)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
                ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
                ?: return@withContext emptyList()
            return@withContext parseWebtoonsCards(html)
        }

        val url = "$WEB_BASE/id/originals"
        val cacheKey = "keiyoushi_webtoons_id_originals"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url, mobile = false)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        val all = parseWebtoonsCards(html)
        val pageSize = 30
        val fromIdx = (page - 1) * pageSize
        if (fromIdx >= all.size) emptyList()
        else all.subList(fromIdx, (fromIdx + pageSize).coerceAtMost(all.size))
    }

    private fun parseWebtoonsCards(html: String): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val cardRegex = Regex(
            """<a\s+href="(https?://www\.webtoons\.com/id/([^/]+)/([^/]+)/list\?title_no=(\d+))"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        for (m in cardRegex.findAll(html)) {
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
                    status = "Ongoing",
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
        val detailHtml = LiterateCache.getCachedApiResponse(detailCacheKey, allowExpired = false)
            ?: httpGet(mobileListUrl, mobile = true)?.also { LiterateCache.putCachedApiResponse(detailCacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(detailCacheKey, allowExpired = true)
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

        val epCacheKey = "keiyoushi_webtoons_eps_$titleNo"
        val epUrl = "$MOBILE_BASE/api/v1/webtoon/$titleNo/episodes?pageSize=1000"
        val epJsonRaw = LiterateCache.getCachedApiResponse(epCacheKey, allowExpired = false)
            ?: httpGet(epUrl, mobile = true)?.also { LiterateCache.putCachedApiResponse(epCacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(epCacheKey, allowExpired = true)

        val chapters = ArrayList<ComicChapter>()
        if (!epJsonRaw.isNullOrBlank()) {
            try {
                val root = JSONObject(epJsonRaw)
                val list = root.optJSONObject("result")?.optJSONArray("episodeList")
                if (list != null) {
                    for (i in 0 until list.length()) {
                        val obj = list.optJSONObject(i) ?: continue
                        val epNo = obj.optInt("episodeNo", i + 1)
                        val epTitle = obj.optString("episodeTitle", "Episode $epNo")
                        val viewerLink = obj.optString("viewerLink", "")
                        if (viewerLink.isNotBlank()) {
                            // viewerLink comes from the API JSON: it must be a
                            // site path or a webtoons.com URL, never another host.
                            val chPath = if (viewerLink.startsWith("/")) "$WEB_BASE$viewerLink"
                                else if (isAllowedHost(viewerLink, ALLOWED_HOSTS)) viewerLink
                                else ""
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
                    }
                }
            } catch (_: Exception) {
            }
        }

        comic.copy(
            status = statusText,
            synopsis = synopsis,
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        val url = if (chapterUrl.startsWith("http")) chapterUrl else "$WEB_BASE$chapterUrl"
        val cacheKey = "keiyoushi_webtoons_pages_$url"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { cachedHtml ->
            val cached = extractViewerImages(cachedHtml)
            if (cached.isNotEmpty()) return@withContext cached
        }

        val html = httpGet(url, mobile = false) ?: return@withContext emptyList()
        val images = extractViewerImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putCachedApiResponse(cacheKey, html)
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
