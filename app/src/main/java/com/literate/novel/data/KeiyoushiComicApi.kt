package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

object KeiyoushiComicApi {
    private const val API_BASE = "https://api.komiku.org"
    private const val WEB_BASE = "https://komiku.org"
    val ALLOWED_HOSTS = setOf("api.komiku.org", "komiku.org", "www.komiku.org")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            c.setRequestProperty("Referer", "$WEB_BASE/")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { it.readCappedText() }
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
        query: String = ""
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val url = if (query.isNotBlank()) {
            val enc = URLEncoder.encode(query.trim(), "UTF-8")
            if (page <= 1) "$API_BASE/?post_type=manga&s=$enc"
            else "$API_BASE/page/$page/?post_type=manga&s=$enc"
        } else {
            val tipeParam = when (typeFilter) {
                ComicType.MANGA -> "&tipe=manga"
                ComicType.MANHWA -> "&tipe=manhwa"
                ComicType.WEBTOON -> "&tipe=manhua"
                null -> ""
            }
            if (page <= 1) "$API_BASE/manga/?orderby=meta_value_num$tipeParam"
            else "$API_BASE/manga/page/$page/?orderby=meta_value_num$tipeParam"
        }

        val cacheKey = "keiyoushi_komiku_$url"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseKomikuList(html, typeFilter)
    }

    private fun parseKomikuList(html: String, fallbackType: ComicType?): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val blocks = html.split("""<div class="bge">""")
        for (i in 1 until blocks.size) {
            val block = blocks[i]
            val linkMatch = Regex("""href="(https?://[^"]*/manga/[^"/]+/?)"|href="(/manga/[^"/]+/?)"""").find(block)
                ?: continue
            val fullUrl = linkMatch.groupValues[1].ifBlank {
                "$WEB_BASE${linkMatch.groupValues[2]}"
            }.trimEnd('/') + "/"
            // The listing page may link a manga to any host; only komiku.org
            // links are kept.
            if (!isAllowedHost(fullUrl, ALLOWED_HOSTS)) continue
            val slug = fullUrl.trimEnd('/').substringAfterLast("/")
            if (slug.isBlank() || !seen.add(slug)) continue

            val imgMatch = Regex("""<img[^>]+src="([^"]+)"""").find(block)
            val cover = imgMatch?.groupValues?.get(1)?.trim().orEmpty()
                .replace(Regex("""\?resize=.*$"""), "")

            val typeMatch = Regex("""<div class="tpe1_inf">\s*<b>([^<]+)</b>([^<]*)</div>""").find(block)
            val rawType = typeMatch?.groupValues?.get(1)?.trim().orEmpty()
            val rawGenre = typeMatch?.groupValues?.get(2)?.trim().orEmpty()
            val comicType = when {
                rawType.equals("Manhwa", ignoreCase = true) -> ComicType.MANHWA
                rawType.equals("Manhua", ignoreCase = true) -> ComicType.WEBTOON
                rawType.equals("Manga", ignoreCase = true) -> ComicType.MANGA
                else -> fallbackType ?: ComicType.MANGA
            }

            val titleMatch = Regex("""<h3>\s*([^<]+?)\s*</h3>""").find(block)
            val title = ComicRepository.cleanComicTitle(decodeHtml(titleMatch?.groupValues?.get(1).orEmpty()))
            if (title.isBlank()) continue

            val descMatch = Regex("""<p>\s*([^<]+?)\s*</p>""").find(block)
            val synopsis = decodeHtml(descMatch?.groupValues?.get(1).orEmpty())

            val genres = buildList {
                add(comicType.label)
                if (rawGenre.isNotBlank()) add(rawGenre)
            }

            val chMatch = Regex("""<span>\s*Chapter\s+(\d+)""", RegexOption.IGNORE_CASE).findAll(block)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .maxOrNull() ?: 0

            result.add(
                ComicItem(
                    id = "km_$slug",
                    title = title,
                    type = comicType,
                    path = fullUrl,
                    coverUrl = cover,
                    status = "Ongoing",
                    genres = genres,
                    synopsis = synopsis,
                    estimatedChapters = chMatch
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        if ((comic.id.startsWith("ms_") || comic.id.startsWith("nh_")) && !AgeGate.isAdult()) {
            return@withContext comic
        }
        if (comic.id.startsWith("ki_")) {
            return@withContext KomikIndoApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("bk_")) {
            return@withContext BacaKomikApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("wz_")) {
            return@withContext WurmzApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("sg_")) {
            return@withContext ShinigamiApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("md_")) {
            return@withContext MangaDexApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("wt_")) {
            return@withContext WebtoonsIdApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("ms_")) {
            return@withContext MangaSusukuApi.fetchComicDetail(comic)
        }
        if (comic.id.startsWith("nh_")) {
            return@withContext NHentaiApi.fetchComicDetail(comic)
        }
        if (!comic.id.startsWith("km_")) {
            return@withContext comic
        }
        val url = if (comic.path.startsWith("http")) comic.path else "$WEB_BASE${comic.path}"
        val cacheKey = "keiyoushi_komiku_detail_${comic.id}"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext comic

        val coverMatch = Regex("""<div class="ims">\s*<img[^>]+src="([^"]+)"""").find(html)
        val resolvedCover = coverMatch?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http") }
            ?: comic.coverUrl

        val descMatch = Regex("""<p class="desc"[^>]*>([^<]+)</p>""").find(html)
        val synopsis = decodeHtml(descMatch?.groupValues?.get(1).orEmpty()).ifBlank { comic.synopsis }

        val numRegex = Regex("""(\d+(?:\.\d+)?)""")
        val tagRegex = Regex("<[^>]+>")
        val seenUrls = HashSet<String>()
        val rawChapters = ArrayList<Triple<String, String, Double>>()
        val blocks = html.split("""<td class="judulseries">""")
        for (i in 1 until blocks.size) {
            val block = blocks[i]
            val tdEnd = block.indexOf("</td>")
            val scoped = if (tdEnd > 0) block.substring(0, tdEnd) else block.take(450)
            val hrefIdx = scoped.indexOf("href=\"")
            if (hrefIdx < 0) continue
            val hrefEnd = scoped.indexOf("\"", hrefIdx + 6)
            if (hrefEnd <= hrefIdx + 6) continue
            val rawPath = scoped.substring(hrefIdx + 6, hrefEnd).trim()
            val fullChUrl = if (rawPath.startsWith("http")) rawPath else "$WEB_BASE$rawPath"
            // Chapter links come from the scraped page: only komiku.org
            // links are kept.
            if (!isAllowedHost(fullChUrl, ALLOWED_HOSTS) || !seenUrls.add(fullChUrl)) continue

            val spanStart = scoped.indexOf("<span", hrefEnd)
            val spanClose = if (spanStart >= 0) scoped.indexOf(">", spanStart) else -1
            val spanEnd = if (spanClose >= 0) scoped.indexOf("</span>", spanClose) else -1
            if (spanClose < 0 || spanEnd <= spanClose) continue
            val chTitle = decodeHtml(scoped.substring(spanClose + 1, spanEnd).replace(tagRegex, ""))
            val num = numRegex.find(chTitle)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
            rawChapters.add(Triple(fullChUrl, chTitle, num))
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
            synopsis = synopsis,
            chapters = chapters
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        if ((chapterPath.startsWith("ms_ch_") || chapterPath.startsWith("nh_ch_")) && !AgeGate.isAdult()) {
            return@withContext emptyList()
        }
        // Route by id prefix / exact host. The old substring dispatch
        // ("evil.com/?x=komikindo.ch") could send an arbitrary URL to the
        // wrong source's fetcher; unknown hosts are refused here.
        if (chapterPath.startsWith("sg_ch_")) {
            return@withContext ShinigamiApi.fetchChapterPages(chapterPath)
        }
        if (chapterPath.startsWith("md_ch_")) {
            return@withContext MangaDexApi.fetchChapterPages(chapterPath)
        }
        if (chapterPath.startsWith("ms_ch_")) {
            return@withContext MangaSusukuApi.fetchChapterPages(chapterPath)
        }
        if (chapterPath.startsWith("nh_ch_")) {
            return@withContext NHentaiApi.fetchChapterPages(chapterPath)
        }
        if (isAllowedHost(chapterPath, KomikIndoApi.ALLOWED_HOSTS)) {
            return@withContext KomikIndoApi.fetchChapterPages(chapterPath)
        }
        if (isAllowedHost(chapterPath, BacaKomikApi.ALLOWED_HOSTS)) {
            return@withContext BacaKomikApi.fetchChapterPages(chapterPath)
        }
        if (isAllowedHost(chapterPath, WurmzApi.ALLOWED_HOSTS)) {
            return@withContext WurmzApi.fetchChapterPages(chapterPath)
        }
        if (isAllowedHost(chapterPath, WebtoonsIdApi.ALLOWED_HOSTS)) {
            return@withContext WebtoonsIdApi.fetchChapterPages(chapterPath)
        }
        if (!chapterPath.startsWith("/") && !isAllowedHost(chapterPath, ALLOWED_HOSTS)) {
            return@withContext emptyList()
        }
        val url = if (chapterPath.startsWith("http")) chapterPath else "$WEB_BASE$chapterPath"
        val cacheKey = "keiyoushi_komiku_pages_v2_$url"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { cachedHtml ->
            val cachedImgs = extractBacaKomikImages(cachedHtml)
            if (cachedImgs.isNotEmpty()) return@withContext cachedImgs
        }

        val html = httpGet(url) ?: return@withContext emptyList()
        val images = extractBacaKomikImages(html)
        if (images.isNotEmpty()) {
            LiterateCache.putCachedApiResponse(cacheKey, html)
        }
        images
    }

    private fun extractBacaKomikImages(html: String): List<String> {
        val startIdx = html.indexOf("""id="Baca_Komik"""")
        val scoped = if (startIdx >= 0) {
            val endCandidates = listOf(
                html.indexOf("</section>", startIdx),
                html.indexOf("""class="nxpr"""", startIdx),
                html.indexOf("""id="chapter_next"""", startIdx)
            ).filter { it > startIdx }
            val endIdx = endCandidates.minOrNull() ?: (startIdx + 40000).coerceAtMost(html.length)
            html.substring(startIdx, endIdx)
        } else {
            html
        }

        val imgRegex = Regex("""(?:data-src|src)="(https?://[^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""", RegexOption.IGNORE_CASE)
        return imgRegex.findAll(scoped)
            .map { it.groupValues[1].trim() }
            .filter {
                !it.contains("opening.webp", ignoreCase = true) &&
                    !it.contains("/asset/img/", ignoreCase = true) &&
                    !it.contains("logo", ignoreCase = true)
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
