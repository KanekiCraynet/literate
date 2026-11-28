package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * English Light Novel provider (novelfire.net) with full chapters for
 * Classroom of the Elite, Re:Zero, Mushoku Tensei, etc., auto-translated to Indonesian.
 */
object NovelFireApi {
    private const val BASE_URL = "https://novelfire.net"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 5000
            readTimeout = 8000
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

    suspend fun fetchPopularNovels(page: Int = 1): List<Novel> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/genre-all/sort-popular/status-all/all-novel?page=$page"
        val cacheKey = "nf_popular_$page"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseNovelCards(html)
    }

    suspend fun searchNovels(query: String): List<Novel> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$BASE_URL/search?keyword=$enc"
        val cacheKey = "nf_search_$enc"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseNovelCards(html)
    }

    private fun parseNovelCards(html: String): List<Novel> {
        val result = ArrayList<Novel>()
        val seen = HashSet<String>()
        val blocks = html.split("""<li class="novel-item">""")
        for (i in 1 until blocks.size) {
            val block = blocks[i]
            val linkMatch = Regex("""href="(/book/([^"/]+))"""").find(block) ?: continue
            val slug = linkMatch.groupValues[2]
            if (slug.isBlank() || !seen.add(slug)) continue

            val titleMatch = Regex("""<h4[^>]*class="[^"]*novel-title[^"]*"[^>]*>\s*([^<]+?)\s*</h4>""").find(block)
                ?: Regex("""title="([^"]+)"""").find(block)
                ?: continue
            val title = decodeHtml(titleMatch.groupValues[1])
            if (title.isBlank()) continue

            val imgMatch = Regex("""(?:data-src|src)="([^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""").find(block)
            val rawCover = imgMatch?.groupValues?.get(1)?.trim().orEmpty()
            val cover = when {
                rawCover.startsWith("http") -> rawCover
                rawCover.startsWith("/") -> "$BASE_URL$rawCover"
                else -> ""
            }

            val chMatch = Regex("""([\d,]+)\s*Chapters""", RegexOption.IGNORE_CASE).find(block)
            val chCount = chMatch?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()?.coerceAtLeast(1) ?: 100

            val status = if (Regex("""(?:class="[^"]*\bcompleted\b[^"]*"|>\s*Completed\s*<)""", RegexOption.IGNORE_CASE).containsMatchIn(block)) "Tamat" else "Ongoing"

            result.add(
                Novel(
                    id = "nf_$slug",
                    title = title,
                    coverUrl = cover,
                    rating = 0.0,
                    totalVotes = 0,
                    status = status,
                    chapters = chCount,
                    genres = listOf("Light Novel", "Fantasy"),
                    author = "Unknown",
                    originalLanguage = "EN (Auto-ID)",
                    releaseYear = 2024,
                    synopsis = ""
                )
            )
        }
        return result
    }

    suspend fun fetchDetail(slug: String): Novel? = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/book/$slug"
        val cacheKey = "nf_detail_v3_$slug"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext null

        val title = decodeHtml(
            Regex("""<h1[^>]*class="[^"]*novel-title[^"]*"[^>]*>\s*([^<]+?)\s*</h1>""").find(html)?.groupValues?.get(1).orEmpty()
        )
        val author = decodeHtml(
            Regex("""<span[^>]*itemprop="author"[^>]*>([^<]+)</span>""").find(html)?.groupValues?.get(1).orEmpty()
        ).ifBlank { "Unknown" }

        val synRaw = Regex("""<div[^>]*class="[^"]*summary[^"]*"[^>]*>[\s\S]*?<div[^>]*class="[^"]*\bcontent\b[^"]*"[^>]*>([\s\S]*?)</div>""")
            .find(html)?.groupValues?.get(1).orEmpty()
            .ifBlank {
                Regex("""<meta\s+name="description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1).orEmpty()
            }
            .replace(Regex("<[^>]+>"), " ")
        val rawSynopsis = decodeHtml(synRaw)
        val synopsis = if (rawSynopsis.isNotBlank()) {
            AutoTranslator.translateEnToId(rawSynopsis, cacheKey = "nf_syn_$slug").ifBlank { rawSynopsis }
        } else {
            ""
        }

        val chCount = Regex(
            """<strong>(?:\s*<[^>]+>\s*)*([\d,]+)\s*</strong>\s*<small>\s*Chapters\s*</small>""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            ?: Regex("""latest[^>]*>\s*Chapter\s+([\d,]+)""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            ?: 100
        val statsSlice = html.indexOf("header-stats").let {
            if (it >= 0) html.substring(it, (it + 1500).coerceAtMost(html.length)) else ""
        }
        val status = when {
            Regex("""<strong[^>]*class="[^"]*\bcompleted\b""", RegexOption.IGNORE_CASE).containsMatchIn(statsSlice) -> "Tamat"
            Regex("""<strong[^>]*class="[^"]*\bongoing\b""", RegexOption.IGNORE_CASE).containsMatchIn(statsSlice) -> "Ongoing"
            statsSlice.contains("Completed", ignoreCase = true) -> "Tamat"
            else -> "Ongoing"
        }

        val genreBlock = Regex("""<div[^>]*class="categories"[^>]*>([\s\S]*?)</div>""").find(html)?.groupValues?.get(1).orEmpty()
        val genres = Regex("""<a[^>]*>\s*([^<]+?)\s*</a>""").findAll(genreBlock)
            .map { decodeHtml(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
            .ifEmpty { listOf("Light Novel") }

        Novel(
            id = "nf_$slug",
            title = title,
            coverUrl = "$BASE_URL/server-1/$slug.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = status,
            chapters = chCount,
            genres = genres,
            author = author,
            originalLanguage = "EN (Auto-ID)",
            releaseYear = 2024,
            synopsis = synopsis
        )
    }

    suspend fun fetchChapters(slug: String, page: Int = 1): Pair<List<ChapterItem>, Boolean> =
        withContext(Dispatchers.IO) {
            val url = "$BASE_URL/book/$slug/chapters?page=$page"
            val cacheKey = "nf_chapters_${slug}_p$page"
            val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
                ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
                ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
                ?: return@withContext emptyList<ChapterItem>() to false

            val chRegex = Regex(
                """<li>\s*<a\s+href="(/book/[^"]+/chapter-(\d+))"[^>]*>[\s\S]*?<strong class="chapter-title">([^<]+)</strong>""",
                RegexOption.IGNORE_CASE
            )
            val list = chRegex.findAll(html).map { m ->
                val chPath = m.groupValues[1]
                val num = m.groupValues[2].toIntOrNull() ?: 1
                val chTitle = decodeHtml(m.groupValues[3])
                ChapterItem(
                    number = num,
                    title = chTitle,
                    reads = "",
                    readTime = "LN",
                    externalUrl = "$BASE_URL$chPath"
                )
            }.toList()

            val hasNext = html.contains("?page=${page + 1}") || html.contains("rel=\"next\"")
            list to hasNext
        }

    suspend fun fetchChapterContent(chapterUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "nf_content_v3_$chapterUrl"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet(chapterUrl)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: return@withContext null

        val startIdx = html.indexOf("""id="content"""")
        if (startIdx < 0) return@withContext null
        val contentOpenEnd = html.indexOf(">", startIdx)
        if (contentOpenEnd < 0) return@withContext null
        val endIdx = listOf(
            html.indexOf("""<div class="report-container""", contentOpenEnd),
            html.indexOf("""<div class="chapter-nav""", contentOpenEnd),
            html.indexOf("""</div>""", contentOpenEnd + 20)
        ).filter { it > contentOpenEnd }.maxOrNull() ?: (contentOpenEnd + 40000).coerceAtMost(html.length)

        val scoped = AutoTranslator.preserveInlineImages(html.substring(contentOpenEnd + 1, endIdx), BASE_URL)
        val paragraphs = Regex("""<p[^>]*>([\s\S]*?)</p>|\[\[IMG:[^\]]+\]\]""", RegexOption.IGNORE_CASE)
            .findAll(scoped)
            .flatMap { m ->
                val raw = m.value
                if (raw.startsWith("[[IMG:")) sequenceOf(raw)
                else {
                    val inner = m.groupValues[1]
                    if (inner.contains("[[IMG:")) {
                        inner.split(Regex("""(?=\[\[IMG:)|(?<=\]\])"""))
                            .asSequence()
                            .map { part ->
                                if (part.startsWith("[[IMG:")) part
                                else decodeHtml(part.replace(Regex("<[^>]+>"), " "))
                            }
                    } else {
                        sequenceOf(decodeHtml(inner.replace(Regex("<[^>]+>"), " ")))
                    }
                }
            }
            .filter { it.isNotBlank() }
            .toList()

        val rawList = if (paragraphs.isNotEmpty()) paragraphs
        else listOfNotNull(decodeHtml(scoped.replace(Regex("<[^>]+>"), " ")).takeIf { it.isNotBlank() })

        val resolved = resolveCoteIllustrationsIfNeeded(chapterUrl, html, rawList)
        resolved.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun resolveCoteIllustrationsIfNeeded(
        chapterUrl: String,
        html: String,
        paragraphs: List<String>
    ): List<String> {
        if (!chapterUrl.contains("classroom-of-the-elite", ignoreCase = true)) return paragraphs
        val illustRegex = Regex("""^(?:Illustration|Ilustrasi)\s+(\d+)$""", RegexOption.IGNORE_CASE)
        val neededNums = paragraphs.mapNotNull { illustRegex.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }.distinct()
        if (neededNums.isEmpty()) return paragraphs

        val volMatch = Regex("""(?:Vol(?:ume)?\.?\s*)(\d+)""", RegexOption.IGNORE_CASE).find(html)
        val volNum = (volMatch?.groupValues?.get(1)?.toIntOrNull() ?: 1).toString().padStart(2, '0')
        val titles = neededNums.joinToString("|") { n -> "File:LN_EN_Vol_${volNum}-${n.toString().padStart(2, '0')}.jpg" }
        val apiUrl = "https://you-zitsu.fandom.com/api.php?action=query&titles=${URLEncoder.encode(titles, "UTF-8")}&prop=imageinfo&iiprop=url&format=json"
        val cacheKey = "cote_illust_${volNum}_${neededNums.joinToString("_")}"
        val jsonRaw = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet(apiUrl)?.also { if (it.contains("imageinfo")) LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: return paragraphs

        val urlByNum = HashMap<Int, String>()
        try {
            val pages = org.json.JSONObject(jsonRaw).optJSONObject("query")?.optJSONObject("pages")
            pages?.keys()?.forEach { k ->
                val pageObj = pages.optJSONObject(k) ?: return@forEach
                val t = pageObj.optString("title", "")
                val u = pageObj.optJSONArray("imageinfo")?.optJSONObject(0)?.optString("url", "").orEmpty()
                val numM = Regex("""-(\d+)\.jpg""", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.toIntOrNull()
                if (numM != null && u.startsWith("http")) urlByNum[numM] = u
            }
        } catch (_: Exception) {
        }
        if (urlByNum.isEmpty()) return paragraphs
        return paragraphs.map { p ->
            val n = illustRegex.matchEntire(p.trim())?.groupValues?.get(1)?.toIntOrNull()
            val imgUrl = if (n != null) urlByNum[n] else null
            if (!imgUrl.isNullOrBlank()) "[[IMG:$imgUrl]]" else p
        }
    }

    private fun decodeHtml(raw: String): String {
        return raw
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
