package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.URLEncoder
import com.literate.novel.core.AppLog

object SyosetsuApi {
    private const val API_BASE = "https://api.syosetu.com/novelapi/api/"
    private const val WEB_BASE = "https://ncode.syosetu.com"
    val ALLOWED_HOSTS = setOf("api.syosetu.com", "ncode.syosetu.com")
    private val CHAPTER_HOSTS = setOf("ncode.syosetu.com")
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    internal fun isNovelListJson(raw: String): Boolean = runCatching {
        val arr = JSONArray(raw)
        arr.length() >= 1 && (arr.length() == 1 ||
            (1 until arr.length()).any {
                arr.optJSONObject(it)?.optString("ncode", "")?.isNotBlank() == true
            })
    }.getOrDefault(false)

    internal fun isChapterListHtml(ncode: String): (String) -> Boolean = { raw ->
        raw.contains("/$ncode/") && !ProviderPayload.isErrorPage(raw)
    }

    internal fun isChapterContentHtml(raw: String): Boolean =
        (raw.contains("js-novel-text") ||
            raw.contains("id=\"novel_honbun\"")) &&
            !ProviderPayload.isErrorPage(raw)

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        return ResilientHttp.getText(url, allowedHosts, mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json,text/html")).body
    }

    suspend fun fetchPopularNovels(page: Int = 1, perPage: Int = 10): List<Novel> =
        withContext(Dispatchers.IO) {
            val st = ((page - 1) * perPage) + 1
            val url = "$API_BASE?out=json&lim=$perPage&st=$st&order=hyoka"
            val cacheKey = "syo_pop_${page}_$perPage"
            val raw = LiterateCache.cachedApiResponse(cacheKey, ::isNovelListJson) {
                httpGet(url)
            } ?: return@withContext emptyList()
            translateNovelTitles(parseNovelList(raw), cacheKey)
        }

    suspend fun searchNovels(query: String, limit: Int = 8): List<Novel> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.length < 2) return@withContext emptyList()
            val enc = URLEncoder.encode(trimmed, "UTF-8")
            val url = "$API_BASE?out=json&lim=$limit&order=hyoka&word=$enc"
            val cacheKey = "syo_search_$enc"
            val raw = LiterateCache.cachedApiResponse(cacheKey, ::isNovelListJson) {
                httpGet(url)
            } ?: return@withContext emptyList()
            translateNovelTitles(parseNovelList(raw), cacheKey)
        }

    private suspend fun translateNovelTitles(novels: List<Novel>, cachePrefix: String): List<Novel> {
        if (novels.isEmpty()) return novels
        val joined = novels.joinToString("\n\n") { it.title }
        val result = kotlinx.coroutines.withTimeoutOrNull(20000L) {
            AutoTranslator.translateEnToIdResult(joined, cacheKey = "nt_$cachePrefix")
        } ?: return novels
        if (!result.complete) return novels
        val lines = result.text.split(Regex("""\n+""")).map { it.trim() }.filter { it.isNotBlank() }
        if (lines.size != novels.size) return novels
        return novels.mapIndexed { idx, n -> n.copy(title = lines[idx], originalTitle = n.title) }
    }

    internal fun parseNovelList(jsonRaw: String): List<Novel> {
        val list = ArrayList<Novel>()
        try {
            val arr = JSONArray(jsonRaw)

            for (i in 1 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ncode = obj.optString("ncode", "").trim().lowercase()
                val title = obj.optString("title", "").trim()
                if (ncode.isBlank() || title.isBlank()) continue
                val writer = obj.optString("writer", "Unknown").trim().ifBlank { "Unknown" }
                val story = obj.optString("story", "").trim()
                val totalCh = obj.optInt("general_all_no", 1).coerceAtLeast(1)
                val endFlag = obj.optInt("end", 1)
                // Field is novel_type (1 serial, 2 short story);
                // "noveltype" never exists (audit 23 Dec 2026).
                val novelType = obj.optInt("novel_type", 1)
                val status = when {
                    novelType == 2 || endFlag == 0 -> "Completed"
                    obj.optInt("isstop", 0) == 1 -> "Hiatus"
                    else -> "Ongoing"
                }
                val keyword = obj.optString("keyword", "")
                val genres = syosetsuGenres(
                    obj.optInt("genre", 0), keyword,
                    istensei = obj.optInt("istensei", 0) == 1,
                    istenni = obj.optInt("istenni", 0) == 1
                )
                val releaseYear = obj.optString("general_firstup", "")
                    .take(4).toIntOrNull() ?: 0
                // all_point is the summed evaluation points,
                // all_hyoka_cnt the evaluator count. Each
                // evaluator awards 2-10 points (1-5 stars x2),
                // so the ratio is a 2-10 average and the
                // 5-star rating is half of it; using the raw
                // ratio clamped nearly every title to 5.0.
                val votes = obj.optInt("all_hyoka_cnt", 0)
                val rating = if (votes > 0) {
                    val avg = obj.optInt("all_point", 0)
                        .toDouble() / votes / 2.0
                    (kotlin.math.round(avg * 10.0) / 10.0)
                        .coerceIn(0.0, 5.0)
                } else 0.0

                list.add(
                    Novel(
                        id = "syo_$ncode",
                        title = title,
                        coverUrl = "",
                        rating = rating,
                        totalVotes = votes,
                        status = status,
                        chapters = totalCh,
                        genres = genres,
                        author = writer,
                        originalLanguage = "Japanese (Auto-ID)",
                        releaseYear = releaseYear,
                        synopsis = story.ifBlank {
                            "Web/Light Novel Jepang dari Syosetsu ($totalCh chapter, otomatis diterjemahkan ke Bahasa Indonesia saat dibaca)."
                        },
                        // One age-gate policy (23 Dec 2026):
                        // R15 stays gated per owner decision,
                        // cruel depiction (iszankoku) gates like
                        // Kakuyomu isViolent. isbl/isgl are
                        // romance genres without a rating and
                        // do not gate on their own.
                        isAdult = obj.optInt("isr15", 0) == 1 ||
                            obj.optInt("iszankoku", 0) == 1
                    )
                )
            }
        } catch (e: Exception) {
            AppLog.swallowed("SyosetsuApi", e)
        }
        return list
    }


    /** Syosetsu genre code + Japanese keywords mapped to the
     * Jelajah filter vocabulary; raw Japanese keywords never
     * matched a filter (audit 23 Dec 2026). */
    internal fun syosetsuGenres(
        genreCode: Int,
        keyword: String,
        istensei: Boolean = false,
        istenni: Boolean = false
    ): List<String> {
        val byCode = when (genreCode) {
            101, 102 -> "Romance"
            201, 202 -> "Fantasy"
            301, 302 -> "Drama"
            303 -> "Historical"
            304 -> "Mystery"
            305 -> "Horror"
            306 -> "Action"
            307 -> "Comedy"
            401 -> "System"
            402, 403 -> "Sci-Fi"
            404 -> "Thriller"
            // Non-fiction/other codes outside 101-404 used to
            // collapse to a fake Light Novel genre.
            9901 -> "Fairy Tale"
            9902 -> "Poetry"
            9903 -> "Essay"
            9904 -> "Replay"
            else -> ""
        }
        val keywordMap = mapOf(
            "異世界転生" to "Reincarnation",
            "異世界転移" to "Isekai",
            "異世界" to "Isekai",
            "残酷な描写あり" to "Dark",
            "R15" to "Mature",
            "ほのぼの" to "Slice of Life",
            "ハーレム" to "Harem",
            "学園" to "School Life",
            "魔法" to "Fantasy",
            "冒険" to "Adventure",
            "恋愛" to "Romance",
            "コメディ" to "Comedy",
            "シリアス" to "Drama",
            "バトル" to "Action",
            "武侠" to "Wuxia",
            "仙侠" to "Xianxia",
            "チート" to "System",
            "無双" to "Action",
            "復讐" to "Tragedy",
            "ホラー" to "Horror",
            "ミステリー" to "Mystery",
            "歴史" to "Historical",
            "SF" to "Sci-Fi",
            "ロボット" to "Mecha",
            "心理" to "Psychological",
            "超能力" to "Supernatural",
            "妖怪" to "Supernatural"
        )
        val fromKeywords = keyword.split(Regex("""[\s　]+"""))
            .mapNotNull { keywordMap[it.trim()] }
        // API isekai flags (転生/転移) are authoritative even
        // when the keyword list omits 異世界.
        val isekai = if (istensei || istenni) {
            listOf("Isekai")
        } else emptyList()
        return (listOf(byCode) + isekai + fromKeywords)
            .filter { it.isNotBlank() }.distinct().take(6)
            .ifEmpty { listOf("Light Novel") }
    }

    suspend fun fetchChapters(ncode: String, page: Int = 1): Pair<List<ChapterItem>, Boolean> =
        withContext(Dispatchers.IO) {
            val cleanCode = ncode.trim().lowercase()
            if (!isPathSafeToken(cleanCode)) return@withContext emptyList<ChapterItem>() to false
            val url = if (page <= 1) "$WEB_BASE/$cleanCode/" else "$WEB_BASE/$cleanCode/?p=$page"
            val cacheKey = "syo_ch_${cleanCode}_p$page"
            val html = LiterateCache.cachedApiResponse(
                cacheKey, isChapterListHtml(cleanCode)
            ) { httpGet(url) } ?: return@withContext emptyList<ChapterItem>() to false

            val regex = Regex("""href="/$cleanCode/(\d+)/"[^>]*>([^<]+)<""", RegexOption.IGNORE_CASE)
            val seen = HashSet<Int>()
            val out = ArrayList<ChapterItem>()
            for (m in regex.findAll(html)) {
                val num = m.groupValues[1].toIntOrNull() ?: continue
                if (!seen.add(num)) continue
                val title = decodeHtml(m.groupValues[2].trim())
                if (title.isBlank()) continue
                out.add(
                    ChapterItem(
                        num,
                        title,
                        "—",
                        "8 min read",
                        externalUrl = "$WEB_BASE/$cleanCode/$num/"
                    )
                )
            }
            // Short story (novel_type=2): the work page itself
            // is the single chapter; /ncode/1/ is 404 (audit
            // 23 Dec 2026, e.g. n9937fx).
            if (out.isEmpty() && page <= 1 &&
                html.contains("js-novel-text")
            ) {
                val title = Regex("""<title>([\s\S]*?)</title>""")
                    .find(html)?.groupValues?.get(1)
                    ?.let { decodeHtml(it) }.orEmpty()
                out.add(
                    ChapterItem(
                        1,
                        title.ifBlank { "Chapter 1" },
                        "—",
                        "8 min read",
                        externalUrl = "$WEB_BASE/$cleanCode/"
                    )
                )
            }
            val hasMore = html.contains("?p=${page + 1}")
            val cachedTitles = LiterateCache.getValidatedApiResponse(
                "syo_cht_v4_${cleanCode}_p$page", allowExpired = true
            ) { it.split("\n").count { line -> line.isNotBlank() } == out.size }
            val finalOut = if (!cachedTitles.isNullOrBlank()) {
                val lines = cachedTitles.split("\n").map { it.trim() }
                if (lines.size == out.size) {
                    out.mapIndexed { idx, ch -> ch.copy(title = lines[idx].ifBlank { ch.title }) }
                } else out
            } else out
            finalOut to hasMore
        }

    suspend fun translateChapterTitlesInBackground(
        ncode: String,
        page: Int,
        chapters: List<ChapterItem>
    ): List<ChapterItem>? = withContext(Dispatchers.IO) {
        if (chapters.isEmpty()) return@withContext null
        val cleanCode = ncode.trim().lowercase()
        val cacheKey = "syo_cht_v4_${cleanCode}_p$page"
        // A cached title list with the wrong line count is poison
        // from an older partial write: evict it and retranslate.
        val cached = LiterateCache.getValidatedApiResponse(cacheKey, allowExpired = true) {
            it.split("\n").count { line -> line.isNotBlank() } == chapters.size
        }
        if (!cached.isNullOrBlank()) return@withContext null
        val chunks = chapters.chunked(25)
        val translatedTitles = ArrayList<String>(chapters.size)
        var complete = true
        for ((cIdx, chunk) in chunks.withIndex()) {
            val joined = chunk.joinToString("\n\n") { it.title }
            val result = kotlinx.coroutines.withTimeoutOrNull(60000L) {
                AutoTranslator.translateEnToIdResult(
                    joined, cacheKey = "syo_cht_v4_${cleanCode}_p${page}_$cIdx"
                )
            }
            val tr = result?.text
            val lines = tr?.split(Regex("""\n+"""))?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
            // A chunk that timed out or lost lines leaves source
            // titles in place: usable now, but never cached as the
            // finished translation (it would block every retry).
            if (result?.complete != true || lines.size != chunk.size || tr == joined) complete = false
            for (i in chunk.indices) {
                translatedTitles.add(lines.getOrNull(i) ?: chunk[i].title)
            }
        }
        if (complete && translatedTitles.size == chapters.size) {
            LiterateCache.putValidatedApiResponse(
                cacheKey, translatedTitles.joinToString("\n")
            ) { it.split("\n").count { line -> line.isNotBlank() } == chapters.size }
            chapters.mapIndexed { idx, ch -> ch.copy(title = translatedTitles[idx]) }
        } else null
    }

    suspend fun fetchChapterContent(chapterUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "syo_content_v2_${LiterateCache.sha256Hex(chapterUrl)}"
        val html = LiterateCache.cachedApiResponse(cacheKey, ::isChapterContentHtml) {
            httpGet(chapterUrl, CHAPTER_HOSTS)
        } ?: return@withContext null

        val marker = """class="js-novel-text p-novel__text""""
        val idx = html.indexOf(marker).let { if (it >= 0) it else html.indexOf("""id="novel_honbun"""") }
        if (idx < 0) return@withContext null
        val openEnd = html.indexOf('>', idx)
        if (openEnd < 0) return@withContext null
        val endIdx = html.indexOf("</div>", openEnd).let { if (it > openEnd) it else (openEnd + 80000).coerceAtMost(html.length) }

        var scoped = html.substring(openEnd + 1, endIdx)
        scoped = scoped.replace(Regex("""<r[pt]>[\s\S]*?</r[pt]>""", RegexOption.IGNORE_CASE), "")
        val paragraphs = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
            .findAll(scoped)
            .map { decodeHtml(it.groupValues[1].replace(Regex("<[^>]+>"), "")) }
            .filter { it.isNotBlank() }
            .toList()

        if (paragraphs.isNotEmpty()) paragraphs.joinToString("\n\n")
        else decodeHtml(scoped.replace(Regex("<[^>]+>"), " ")).takeIf { it.isNotBlank() }
    }

    private fun decodeHtml(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
