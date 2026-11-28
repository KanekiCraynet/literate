package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Full Umineko no Naku Koro ni (Episodes 1-8, 376 chapters) provider via LPArchive,
 * auto-translated to Indonesian by AutoTranslator.
 */
object UminekoApi {
    private const val BASE_URL = "https://lparchive.org/Umineko-no-Naku-Koro-ni"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 9000
            readTimeout = 14000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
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

    suspend fun fetchChapters(): List<ChapterItem> = withContext(Dispatchers.IO) {
        val cacheKey = "lp_umineko_chapters"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet("$BASE_URL/")?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        val regex = Regex("""href="((?:https://lparchive\.org/Umineko-no-Naku-Koro-ni/)?Update[^"]+)"[^>]*>([^<]+)<""")
        val out = ArrayList<ChapterItem>()
        val seen = HashSet<String>()
        var idx = 1
        for (m in regex.findAll(html)) {
            val rawHref = m.groupValues[1].trim()
            val fullUrl = if (rawHref.startsWith("http")) rawHref else "$BASE_URL/$rawHref"
            if (!seen.add(fullUrl)) continue
            val title = decodeHtml(m.groupValues[2].trim())
            if (title.isBlank()) continue
            out.add(
                ChapterItem(
                    idx++,
                    title,
                    "—",
                    "10 min read",
                    externalUrl = fullUrl
                )
            )
        }
        out
    }

    suspend fun fetchChapterContent(chapterUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "lp_umineko_ch_${chapterUrl.hashCode()}"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(chapterUrl)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext null

        val contentStart = html.indexOf("""<div id="content"""")
        if (contentStart < 0) return@withContext null
        val afterStart = html.indexOf('>', contentStart)
        if (afterStart < 0) return@withContext null
        val contentEnd = html.indexOf("""<div id="footer"""", afterStart).let {
            if (it > 0) it else html.indexOf("""<div class="navigation"""", afterStart)
        }.let { if (it > 0) it else html.length }

        var body = html.substring(afterStart + 1, contentEnd)
        body = body.replace(Regex("""<img[^>]*>""", RegexOption.IGNORE_CASE), "")
        body = body.replace(Regex("""<b>\s*<a[^>]*>BGM:[^<]*</a>\s*</b>""", RegexOption.IGNORE_CASE), "")
        body = body.replace(Regex("""<h3[^>]*>.*?</h3>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
        body = body.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        body = body.replace(Regex("""</?(?:p|div|blockquote)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
        body = body.replace(Regex("""<[^>]+>"""), "")
        body = decodeHtml(body)

        val paragraphs = body
            .split(Regex("""\n{2,}"""))
            .map { it.replace(Regex("""\s*\n\s*"""), " ").trim() }
            .filter { it.length >= 2 }

        if (paragraphs.isEmpty()) null else paragraphs.joinToString("\n\n")
    }

    private fun decodeHtml(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&rsquo;", "’")
            .replace("&lsquo;", "‘")
            .replace("&rdquo;", "”")
            .replace("&ldquo;", "“")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "...")
            .replace("&nbsp;", " ")
            .trim()
    }
}
