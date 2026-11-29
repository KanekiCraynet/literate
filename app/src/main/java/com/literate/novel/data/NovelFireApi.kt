package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.URLEncoder

object NovelFireApi {
    private const val BASE_URL = "https://novelfire.net"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    // Hosts this API may fetch. fetchChapterContent is the generic fallback
    // in NovelRepository.loadChapterContent, so it must refuse any host
    // outside this list instead of fetching an arbitrary chapter URL.
    val ALLOWED_HOSTS = setOf("novelfire.net", "www.novelfire.net")
    private val WTR_LAB_HOSTS = setOf("wtr-lab.com", "www.wtr-lab.com")
    private val FANDOM_HOSTS = setOf("you-zitsu.fandom.com")

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 8000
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
        val words = trimmed.split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.size < 2) {
            return@withContext fetchSearchSingle(trimmed)
        }
        val queries = buildList {
            add(trimmed)
            add(words.reversed().joinToString(" "))
            words.sortedByDescending { it.length }.take(2).forEach { add(it) }
        }.distinct()

        val all = coroutineScope {
            queries.map { q ->
                async { fetchSearchSingle(q) }
            }.awaitAll().flatten()
        }
        all.distinctBy { it.id }
            .sortedByDescending { SearchAliasHelper.scoreTitleMatch(it.title, listOf(trimmed)) }
    }

    private fun fetchSearchSingle(query: String): List<Novel> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = "$BASE_URL/search?keyword=$enc"
        val cacheKey = "nf_search_$enc"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return emptyList()

        val searchSection = html.substringBefore("""<section class="popular-novels"""")
        if (searchSection.contains("with 0 results", ignoreCase = true)) {
            return emptyList()
        }
        return parseNovelCards(searchSection)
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

            val status = if (Regex("""(?:class="[^"]*\bcompleted\b[^"]*"|>\s*Completed\s*<)""", RegexOption.IGNORE_CASE).containsMatchIn(block)) "Completed" else "Ongoing"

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
            Regex("""<strong[^>]*class="[^"]*\bcompleted\b""", RegexOption.IGNORE_CASE).containsMatchIn(statsSlice) -> "Completed"
            Regex("""<strong[^>]*class="[^"]*\bongoing\b""", RegexOption.IGNORE_CASE).containsMatchIn(statsSlice) -> "Ongoing"
            statsSlice.contains("Completed", ignoreCase = true) -> "Completed"
            else -> "Ongoing"
        }

        val genreBlock = Regex("""<div[^>]*class="categories"[^>]*>([\s\S]*?)</div>""").find(html)?.groupValues?.get(1).orEmpty()
        val genres = Regex("""<a[^>]*>\s*([^<]+?)\s*</a>""").findAll(genreBlock)
            .map { decodeHtml(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
            .ifEmpty { listOf("Light Novel") }

        val adjustedChCount = if (slug.equals("please-bully-me-miss-villainess", ignoreCase = true) && chCount > 0) {
            chCount + 3
        } else {
            chCount
        }
        Novel(
            id = "nf_$slug",
            title = title,
            coverUrl = "$BASE_URL/server-1/$slug.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = status,
            chapters = adjustedChCount,
            genres = genres,
            author = author,
            originalLanguage = "EN (Auto-ID)",
            releaseYear = 2024,
            synopsis = synopsis
        )
    }

    suspend fun fetchChapters(slug: String, page: Int = 1): Pair<List<ChapterItem>, Boolean> =
        withContext(Dispatchers.IO) {
            if (slug.equals("the-angel-next-door-spoils-me-rotten", ignoreCase = true)) {
                val (zkChapters, _) = ZeroKaitoApi.fetchChapters(ZeroKaitoApi.encodeNovelId("Otonari no Tenshi-sama"))
                if (zkChapters.isNotEmpty()) {
                    return@withContext zkChapters to false
                }
            }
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
            val isBullyVillainess = slug.equals("please-bully-me-miss-villainess", ignoreCase = true)
            val isNgnl = slug.equals("no-game-no-life", ignoreCase = true)
            val parsedList = chRegex.findAll(html).map { m ->
                val chPath = m.groupValues[1]
                val rawNum = m.groupValues[2].toIntOrNull() ?: 1
                val num = if (isBullyVillainess) rawNum + 3 else rawNum
                val chTitle = decodeHtml(m.groupValues[3])
                ChapterItem(
                    number = num,
                    title = chTitle,
                    reads = "",
                    readTime = "LN",
                    externalUrl = "$BASE_URL$chPath"
                )
            }.toList()

            val list = when {
                isBullyVillainess && page == 1 -> {
                    val missingHead = listOf(
                        ChapterItem(
                            number = 1,
                            title = "Chapter 1 : Please Bully Me!",
                            reads = "",
                            readTime = "LN",
                            externalUrl = "wtrlab://22386/9"
                        ),
                        ChapterItem(
                            number = 2,
                            title = "Chapter 2 : I'm So Happy to Be Bullied",
                            reads = "",
                            readTime = "LN",
                            externalUrl = "wtrlab://22386/10"
                        ),
                        ChapterItem(
                            number = 3,
                            title = "Chapter 3 : This Is Bullying, Unqualified",
                            reads = "",
                            readTime = "LN",
                            externalUrl = "wtrlab://22386/11"
                        )
                    )
                    (missingHead + parsedList).distinctBy { it.number }.sortedBy { it.number }
                }
                isNgnl && page == 1 -> {
                    val vol1To8 = parsedList.filter { !it.title.contains("Volume 9", ignoreCase = true) }
                    val nextStart = (vol1To8.maxOfOrNull { it.number } ?: 0) + 1
                    val vol9To12 = FlipHtml5Api.fetchNgnlVol9To12(nextStart)
                    vol1To8 + vol9To12
                }
                else -> parsedList
            }

            val hasNext = html.contains("?page=${page + 1}") || html.contains("rel=\"next\"")
            list to hasNext
        }

    suspend fun fetchChapterContent(chapterUrl: String): String? = withContext(Dispatchers.IO) {
        if (chapterUrl.startsWith("fliphtml5://")) {
            return@withContext FlipHtml5Api.fetchChapterText(chapterUrl)
        }
        if (chapterUrl.startsWith("wtrlab://")) {
            val parts = chapterUrl.removePrefix("wtrlab://").split("/")
            val rawId = parts.getOrNull(0)?.toIntOrNull() ?: return@withContext null
            val chapterNo = parts.getOrNull(1)?.toIntOrNull() ?: return@withContext null
            return@withContext fetchWtrLabChapterContent(rawId, chapterNo)
        }
        // SSRF guard: only NovelFire chapter pages may be fetched here. Any
        // other host is refused instead of being fetched as a generic page
        // (the old fallback fetched arbitrary URLs).
        if (!isAllowedHost(chapterUrl, ALLOWED_HOSTS)) return@withContext null
        val cacheKey = "nf_content_v3_$chapterUrl"
        var html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet(chapterUrl)
            ?: return@withContext null

        if (!html.contains("""id="content"""")) {
            val jsRedirect = Regex("""window\.location\.href\s*=\s*["']([^"']+)["']""")
                .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            if (!jsRedirect.isNullOrBlank() && jsRedirect.startsWith("http")) {
                html = httpGet(jsRedirect) ?: return@withContext null
            }
        }
        if (!html.contains("""id="content"""")) return@withContext null
        LiterateCache.putCachedApiResponse(cacheKey, html)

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

    private fun fetchWtrLabChapterContent(rawId: Int, chapterNo: Int): String? {
        val cacheKey = "wtrlab_${rawId}_ch_$chapterNo"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.takeIf { it.isNotBlank() }?.let {
            return it
        }
        return try {
            val reqBody = """{"translate":"ai","language":"en","raw_id":$rawId,"chapter_no":$chapterNo,"retry":false,"force_retry":false}"""
            // Fixed host; the safe connection re-validates every redirect hop.
            val reqConn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(
                "https://wtr-lab.com/api/reader/get",
                configure = { c ->
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.connectTimeout = 10000
                    c.readTimeout = 12000
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    c.setRequestProperty("Referer", "https://wtr-lab.com/")
                },
                writeBody = { c -> c.outputStream.use { it.write(reqBody.toByteArray(Charsets.UTF_8)) } }
            ) ?: return null
            if (reqConn.responseCode !in 200..299) {
                reqConn.disconnect()
                return null
            }
            val metaJsonStr = reqConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            reqConn.disconnect()
            val contentPath = org.json.JSONObject(metaJsonStr).optString("content_url", "")
            if (contentPath.isBlank()) return null

            val contentUrl = if (contentPath.startsWith("http")) contentPath else "https://wtr-lab.com$contentPath"
            // content_url comes from the wtr-lab API response: only the
            // wtr-lab host is accepted, never an arbitrary URL.
            val contentJsonStr = httpGet(contentUrl, WTR_LAB_HOSTS) ?: return null
            val dataObj = org.json.JSONObject(contentJsonStr)
                .optJSONObject("data")
                ?.optJSONObject("data")
                ?: return null
            val bodyArr = dataObj.optJSONArray("body") ?: return null
            val termsArr = dataObj.optJSONObject("glossary_data")?.optJSONArray("terms")

            val placeholderRegex = Regex("""※(\d+)[\u26EC\u26F6\u3013\u300A\u300B]?""")
            val paragraphs = ArrayList<String>(bodyArr.length())
            for (i in 0 until bodyArr.length()) {
                val rawLine = bodyArr.optString(i, "").trim()
                if (rawLine.isBlank()) continue
                val cleanLine = placeholderRegex.replace(rawLine) { m ->
                    val idx = m.groupValues[1].toIntOrNull()
                    val replacement = if (idx != null && termsArr != null && idx in 0 until termsArr.length()) {
                        termsArr.optJSONArray(idx)?.optString(0, "").orEmpty()
                    } else ""
                    replacement.ifBlank { m.value }
                }
                paragraphs.add(cleanLine)
            }
            val joined = paragraphs.takeIf { it.isNotEmpty() }?.joinToString("\n\n") ?: return null
            LiterateCache.putCachedApiResponse(cacheKey, joined)
            joined
        } catch (_: Exception) {
            null
        }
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
            ?: httpGet(apiUrl, FANDOM_HOSTS)?.also { if (it.contains("imageinfo")) LiterateCache.putCachedApiResponse(cacheKey, it) }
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
