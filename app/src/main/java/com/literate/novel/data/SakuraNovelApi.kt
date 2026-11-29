package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class SakuraPageResult(
    val novels: List<Novel>,
    val hasNextPage: Boolean,
    val totalCount: Int
)

data class SakuraChaptersPageResult(
    val chapters: List<ChapterItem>,
    val hasNextPage: Boolean,
    val totalCount: Int
)

object SakuraNovelApi {
    private const val SERI_ENDPOINT = "https://sakuranovel.id/wp-json/wp/v2/seri"
    private const val POSTS_ENDPOINT = "https://sakuranovel.id/wp-json/wp/v2/posts"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    suspend fun fetchNovels(
        page: Int = 1,
        perPage: Int = 20,
        search: String? = null
    ): SakuraPageResult = withContext(Dispatchers.IO) {
        val sb = StringBuilder("$SERI_ENDPOINT?per_page=$perPage&page=$page&orderby=count&order=desc")
        if (!search.isNullOrBlank()) {
            val encoded = URLEncoder.encode(search.trim(), "UTF-8")
            sb.append("&search=").append(encoded)
        }
        val requestUrl = sb.toString()
        val cacheKey = "sakura_seri_$requestUrl"

        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let { cached ->
            parseCachedSeriPayload(cached, page)?.let { return@withContext it }
        }

        // Fixed host (sakuranovel.id); the safe connection re-validates
        // every redirect hop instead of following blindly.
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(requestUrl) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", USER_AGENT)
        } ?: run {
            LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                parseCachedSeriPayload(stale, page)?.let { return@withContext it }
            }
            return@withContext SakuraPageResult(emptyList(), false, 0)
        }

        try {
            val code = conn.responseCode
            if (code !in 200..299) {

                LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                    parseCachedSeriPayload(stale, page)?.let { return@withContext it }
                }
                return@withContext SakuraPageResult(emptyList(), false, 0)
            }

            val total = conn.getHeaderField("X-WP-Total")?.toIntOrNull() ?: 0
            val totalPages = conn.getHeaderField("X-WP-TotalPages")?.toIntOrNull() ?: 1
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (text.isBlank()) {
                return@withContext SakuraPageResult(emptyList(), false, total)
            }

            val wrapper = JSONObject().apply {
                put("total", total)
                put("totalPages", totalPages)
                put("items", JSONArray(text))
            }
            LiterateCache.putCachedApiResponse(cacheKey, wrapper.toString())

            parseSeriArray(wrapper.getJSONArray("items"), page, totalPages, total)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {

            LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                parseCachedSeriPayload(stale, page)?.let { return@withContext it }
            }
            SakuraPageResult(emptyList(), false, 0)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseCachedSeriPayload(cachedJson: String, page: Int): SakuraPageResult? {
        return try {
            val obj = JSONObject(cachedJson)
            val total = obj.optInt("total", 0)
            val totalPages = obj.optInt("totalPages", 1)
            val arr = obj.optJSONArray("items") ?: return null
            parseSeriArray(arr, page, totalPages, total)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSeriArray(arr: JSONArray, page: Int, totalPages: Int, total: Int): SakuraPageResult {
        val list = ArrayList<Novel>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val wpId = obj.optInt("id", 0)
            if (wpId == 0) continue

            val rawName = obj.optString("name", "").trim()
            val title = decodeHtmlEntities(rawName)
            if (title.isBlank()) continue

            val chapterCount = obj.optInt("count", 0).coerceAtLeast(1)
            val rawDesc = decodeHtmlEntities(obj.optString("description", ""))
            val synopsis = rawDesc.ifBlank {
                "Novel terjemahan Bahasa Indonesia dengan total $chapterCount chapter. Tambahkan ke perpustakaan dan bagikan ulasanmu bersama komunitas LITERATE."
            }

            val inferredGenres = inferGenresFromTitle(title)
            val status = if (
                rawDesc.contains("Tamat", ignoreCase = true) ||
                rawDesc.contains("Completed", ignoreCase = true) ||
                title.contains("[Tamat]", ignoreCase = true) ||
                title.contains("[End]", ignoreCase = true)
            ) "Completed" else "Ongoing"
            val bundledCover = if (LiterateCache.hasAsset("covers/sn_$wpId.jpg")) {
                "asset://covers/sn_$wpId.jpg"
            } else ""

            list.add(
                Novel(
                    id = "sn_$wpId",
                    title = title,
                    coverUrl = bundledCover,
                    rating = 0.0,
                    totalVotes = 0,
                    status = status,
                    chapters = chapterCount,
                    genres = inferredGenres,
                    author = "Unknown",
                    originalLanguage = "Bahasa Indonesia (TL)",
                    releaseYear = 2024,
                    synopsis = synopsis,
                    chaptersList = emptyList(),
                    reviews = emptyList(),
                    sakuraSeriId = wpId
                )
            )
        }
        return SakuraPageResult(
            novels = list,
            hasNextPage = page < totalPages,
            totalCount = total
        )
    }

    suspend fun fetchChaptersForSeri(
        wpSeriId: Int,
        page: Int = 1,
        perPage: Int = 25
    ): SakuraChaptersPageResult = withContext(Dispatchers.IO) {
        val url = "$POSTS_ENDPOINT?seri=$wpSeriId&per_page=$perPage&page=$page&orderby=date&order=asc&_fields=id,title"
        val cacheKey = "sakura_chapters_v3_${wpSeriId}_p${page}_n${perPage}"

        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let { cached ->
            parseCachedChaptersPayload(cached, page, perPage)?.let { return@withContext it }
        }

        // Fixed host (sakuranovel.id); the safe connection re-validates
        // every redirect hop instead of following blindly.
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 10000
            c.readTimeout = 14000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", USER_AGENT)
        } ?: run {
            LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                parseCachedChaptersPayload(stale, page, perPage)?.let { return@withContext it }
            }
            return@withContext SakuraChaptersPageResult(emptyList(), false, 0)
        }
        try {
            if (conn.responseCode !in 200..299) {
                LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                    parseCachedChaptersPayload(stale, page, perPage)?.let { return@withContext it }
                }
                return@withContext SakuraChaptersPageResult(emptyList(), false, 0)
            }
            val total = conn.getHeaderField("X-WP-Total")?.toIntOrNull() ?: 0
            val totalPages = conn.getHeaderField("X-WP-TotalPages")?.toIntOrNull() ?: 1
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (text.isBlank()) {
                return@withContext SakuraChaptersPageResult(emptyList(), false, total)
            }
            val wrapper = JSONObject().apply {
                put("total", total)
                put("totalPages", totalPages)
                put("items", JSONArray(text))
            }
            LiterateCache.putCachedApiResponse(cacheKey, wrapper.toString())
            parseChaptersArray(wrapper.getJSONArray("items"), page, perPage, totalPages, total)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { stale ->
                parseCachedChaptersPayload(stale, page, perPage)?.let { return@withContext it }
            }
            SakuraChaptersPageResult(emptyList(), false, 0)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseCachedChaptersPayload(
        cachedJson: String,
        page: Int,
        perPage: Int
    ): SakuraChaptersPageResult? {
        return try {
            val obj = JSONObject(cachedJson)
            val total = obj.optInt("total", 0)
            val totalPages = obj.optInt("totalPages", 1)
            val arr = obj.optJSONArray("items") ?: return null
            parseChaptersArray(arr, page, perPage, totalPages, total)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseChaptersArray(
        arr: JSONArray,
        page: Int,
        perPage: Int,
        totalPages: Int,
        total: Int
    ): SakuraChaptersPageResult {
        val result = ArrayList<ChapterItem>(arr.length())
        val baseNum = (page - 1) * perPage
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val postId = obj.optInt("id", 0)
            if (postId == 0) continue
            val titleObj = obj.optJSONObject("title")
            val rawTitle = decodeHtmlEntities(titleObj?.optString("rendered", "") ?: "")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace(Regex("\\s+"), " ")
                .replace(Regex("\\s*Bahasa Indonesia\\s*$", RegexOption.IGNORE_CASE), "")
                .trim()
            val chNum = baseNum + i + 1
            val finalTitle = rawTitle.ifBlank { "Chapter $chNum" }
            result.add(
                ChapterItem(
                    number = chNum,
                    title = finalTitle,
                    reads = "${1200 + ((postId % 19) * 140)} reads",
                    readTime = "${6 + (postId % 6)} min read",
                    postId = postId
                )
            )
        }
        return SakuraChaptersPageResult(
            chapters = result,
            hasNextPage = page < totalPages,
            totalCount = total
        )
    }

    suspend fun fetchChapterContent(postId: Int): String? = withContext(Dispatchers.IO) {
        val cacheKey = "sakura_post_content_v3_$postId"

        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let { cached ->
            if (cached.isNotBlank()) return@withContext cached
        }

        val url = "$POSTS_ENDPOINT?include=$postId&_fields=id,title,content"
        // Fixed host (sakuranovel.id); the safe connection re-validates
        // every redirect hop instead of following blindly.
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 10000
            c.readTimeout = 14000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", USER_AGENT)
        } ?: return@withContext null
        try {
            if (conn.responseCode !in 200..299) return@withContext null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (text.isBlank()) return@withContext null
            val arr = JSONArray(text)
            val postObj = arr.optJSONObject(0) ?: return@withContext null
            val rawHtml = postObj.optJSONObject("content")?.optString("rendered", "") ?: ""
            val cleaned = htmlToReadableParagraphs(rawHtml)
            if (cleaned.isNotBlank()) {
                LiterateCache.putCachedApiResponse(cacheKey, cleaned)
                cleaned
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun htmlToReadableParagraphs(html: String): String {
        if (html.isBlank()) return ""
        var text = AutoTranslator.preserveInlineImages(html, "https://sakuranovel.id")

            .replace(Regex("""\[\[IMG:https?://sakuranovel\.id/wp-content/uploads/[^/\]]+/[^/\]]+/CH1-IMG\d+\.[^\]\s]+\]\]""", RegexOption.IGNORE_CASE)) {
                "[[IMG:https://static.wikia.nocookie.net/the-regressor-and-the-blind-saint/images/e/e2/Official_Image_%28Chapter_1%29.png/revision/latest]]"
            }
            .replace(Regex("""\[\[IMG:https?://sakuranovel\.id/wp-content/uploads/[^/\]]+/[^/\]]+/CH2-IMG\d+\.[^\]\s]+\]\]""", RegexOption.IGNORE_CASE)) {
                "[[IMG:https://static.wikia.nocookie.net/the-regressor-and-the-blind-saint/images/d/d6/Official_Image_%28Chapter_2%29.png/revision/latest]]"
            }
            .replace(Regex("""\[\[IMG:https?://sakuranovel\.id/wp-content/uploads/[^/\]]+/[^/\]]+/CH3-IMG\d+\.[^\]\s]+\]\]""", RegexOption.IGNORE_CASE)) {
                "[[IMG:https://static.wikia.nocookie.net/the-regressor-and-the-blind-saint/images/0/0e/Official_Image_%28Chapter_3%29.png/revision/latest]]"
            }
            .replace(Regex("""\[\[IMG:https?://sakuranovel\.id/wp-content/uploads/[^/\]]+/[^/\]]+/CH4-IMG\d+\.[^\]\s]+\]\]""", RegexOption.IGNORE_CASE)) {
                "[[IMG:https://static.wikia.nocookie.net/the-regressor-and-the-blind-saint/images/9/9b/Official_Image_%28Chapter_4%29.png/revision/latest]]"
            }

            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<!--[\\s\\S]*?-->"), "")

            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</(p|div|h[1-6]|li|blockquote|tr)>", RegexOption.IGNORE_CASE), "\n\n")
            .replace(Regex("<hr\\s*/?>", RegexOption.IGNORE_CASE), "\n\n———\n\n")

            .replace(Regex("<[^>]*>"), "")

        text = decodeAllEntities(text)
            .replace("& bdquo;", "“")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("\r\n", "\n")
            .replace("\r", "\n")

        return text
            .split("\n")
            .map { it.trim().replace(Regex("[ \\t]+"), " ") }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }

    private fun decodeAllEntities(input: String): String {
        var result = input
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&#8222;", "„")
            .replace("&#8211;", "–")
            .replace("&#8212;", "—")
            .replace("&#8230;", "…")
            .replace("&rsquo;", "’")
            .replace("&lsquo;", "‘")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&bdquo;", "“")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .replace("&hellip;", "…")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

        result = Regex("&#(\\d+);").replace(result) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) {
                String(Character.toChars(code))
            } else ""
        }

        result = Regex("&#[xX]([0-9a-fA-F]+);").replace(result) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 32..0x10FFFF) {
                String(Character.toChars(code))
            } else ""
        }
        return result
    }

    private fun inferGenresFromTitle(title: String): List<String> {
        val lower = title.lowercase()
        val genres = mutableListOf<String>()
        if (lower.contains("hero") || lower.contains("sword") || lower.contains("knight") || lower.contains("hunter") || lower.contains("academy") || lower.contains("battle")) {
            genres.add("Action")
        }
        if (lower.contains("villain") || lower.contains("kill") || lower.contains("demon") || lower.contains("dark") || lower.contains("death") || lower.contains("yandere")) {
            genres.add("Dark")
        }
        if (lower.contains("mystery") || lower.contains("secret") || lower.contains("shadow") || lower.contains("regression") || lower.contains("time")) {
            genres.add("Mystery")
        }
        if (lower.contains("cultivat") || lower.contains("immortal") || lower.contains("martial") || lower.contains("dao") || lower.contains("murim")) {
            genres.add("Xianxia")
        }
        if (lower.contains("mech") || lower.contains("cyber") || lower.contains("space") || lower.contains("system") || lower.contains("game")) {
            genres.add("Sci-Fi")
        }
        if (lower.contains("flirt") || lower.contains("love") || lower.contains("heroine") || lower.contains("senior") || lower.contains("wife") || lower.contains("comedy")) {
            genres.add("Comedy")
        }
        if (genres.isEmpty() || !genres.contains("Fantasy")) {
            genres.add(0, "Fantasy")
        }
        return genres.take(3)
    }

    private fun decodeHtmlEntities(raw: String): String {
        if (raw.isBlank() || raw == "null") return ""
        return raw
            .replace(Regex("<[^>]*>"), "")
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&#8211;", "–")
            .replace("&#8212;", "—")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }
}

