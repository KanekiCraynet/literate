package com.literate.novel.data

import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

object ScribdApi {
    private const val DOC_ID = "890791524"
    private const val DOC_URL = "https://id.scribd.com/document/890791524/Book-All-Tomorrows-1"
    private const val TOTAL_PAGES = 122
    private const val PAGES_PER_CHAPTER = 5

    fun buildAllTomorrowsChapters(): List<ChapterItem> {
        val list = ArrayList<ChapterItem>()
        var num = 1
        var start = 1
        while (start <= TOTAL_PAGES) {
            val end = (start + PAGES_PER_CHAPTER - 1).coerceAtMost(TOTAL_PAGES)
            list.add(
                ChapterItem(
                    number = num,
                    title = "Bagian $num (Hal. $start–$end)",
                    reads = "—",
                    readTime = "6 min read",
                    externalUrl = "scribd://$DOC_ID/$start-$end"
                )
            )
            num++
            start = end + 1
        }
        return list
    }

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Accept", "*/*")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun getPageJsonpUrls(): Map<Int, String> {
        val cacheKey = "scribd_pages_v1_$DOC_ID"
        val rawUrls = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: run {
                val html = httpGet(DOC_URL) ?: return emptyMap()
                val matches = Regex("""https://html\.scribdassets\.com/[^"'\s]+\.jsonp""")
                    .findAll(html)
                    .map { it.value }
                    .distinct()
                    .toList()
                if (matches.isEmpty()) return emptyMap()
                val joined = matches.joinToString("\n")
                LiterateCache.putCachedApiResponse(cacheKey, joined)
                joined
            }
        val map = LinkedHashMap<Int, String>()
        for (url in rawUrls.lines()) {
            val pageNum = Regex("""/pages/(\d+)-""").find(url)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            map[pageNum] = url.trim()
        }
        return map
    }

    suspend fun fetchChapterContent(externalUrl: String): String? = withContext(Dispatchers.IO) {
        if (!externalUrl.startsWith("scribd://")) return@withContext null
        val cacheKey = "scribd_ch_v3_$externalUrl"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.takeIf { it.isNotBlank() }?.let {
            return@withContext it
        }

        val rangePart = externalUrl.removePrefix("scribd://").substringAfter("/", "")
        val parts = rangePart.split("-")
        val startPage = parts.getOrNull(0)?.toIntOrNull() ?: return@withContext null
        val endPage = parts.getOrNull(1)?.toIntOrNull() ?: startPage

        val urlMap = getPageJsonpUrls()
        if (urlMap.isEmpty()) return@withContext null

        val pageBodies = coroutineScope {
            (startPage..endPage).mapNotNull { pageNum ->
                val url = urlMap[pageNum] ?: return@mapNotNull null
                async {
                    val raw = httpGet(url) ?: return@async null
                    parseJsonpPage(pageNum, raw)
                }
            }.awaitAll().filterNotNull()
        }

        val combined = pageBodies.joinToString("\n\n").trim()
        if (combined.isNotBlank()) {
            LiterateCache.putCachedApiResponse(cacheKey, combined)
        }
        combined.ifBlank { null }
    }

    private fun parseJsonpPage(pageNum: Int, jsonp: String): String? {
        val arrStart = jsonp.indexOf('[')
        val arrEnd = jsonp.lastIndexOf(']')
        if (arrStart < 0 || arrEnd <= arrStart) return null
        val html = try {
            JSONArray(jsonp.substring(arrStart, arrEnd + 1)).optString(0, "")
        } catch (_: Exception) {
            return null
        }
        if (html.isBlank()) return null

        val spanRegex = Regex("""<span[^>]*style="[^"]*top:(\d+)px[^"]*"[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
        val tagRegex = Regex("<[^>]+>")
        val lineMap = LinkedHashMap<Int, StringBuilder>()

        for (m in spanRegex.findAll(html)) {
            val top = m.groupValues[1].toIntOrNull() ?: 0
            val text = decodeHtml(m.groupValues[2].replace(tagRegex, " "))
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (text.isBlank()) continue
            if (text.equals("Machine Translated by Google", ignoreCase = true)) continue
            if (text == pageNum.toString()) continue
            val bucket = (top / 20) * 20
            val sb = lineMap.getOrPut(bucket) { StringBuilder() }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(text)
        }

        val paragraphs = lineMap.entries
            .sortedBy { it.key }
            .map { it.value.toString().trim() }
            .filter { it.isNotBlank() }

        val imgUrls = Regex("""<img[^>]+(?:orig|src)="(https?://[^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map {
                it.groupValues[1].trim()
                    .replace("http://html.scribd.com/", "https://html.scribdassets.com/")
                    .replace("https://html.scribd.com/", "https://html.scribdassets.com/")
                    .replace("http://", "https://")
            }
            .filter { it.contains("scribdassets.com/") && !it.endsWith(".svg") }
            .distinct()
            .filter { isIllustrationImage(it) }
            .toList()

        val sb = StringBuilder()
        if (paragraphs.isNotEmpty()) {
            sb.append(paragraphs.joinToString("\n\n"))
        }
        if (imgUrls.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            imgUrls.forEach { img -> sb.append("[[IMG:").append(img).append("]]\n\n") }
        }
        return sb.toString().trim().takeIf { it.isNotBlank() }
    }

    private fun isIllustrationImage(url: String): Boolean {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
        }
        return try {
            if (conn.responseCode !in 200..299) return false
            val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
            val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it, null, opts) } ?: return false
            try {
                val w = bmp.width
                val h = bmp.height
                if (w <= 0 || h <= 0) return false
                var nonWhite = 0
                val total = w * h
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val px = bmp.getPixel(x, y)
                        if (Color.red(px) < 235 || Color.green(px) < 235 || Color.blue(px) < 235) {
                            nonWhite++
                        }
                    }
                }
                nonWhite * 100 >= total * 2
            } finally {
                bmp.recycle()
            }
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeHtml(raw: String): String {
        return raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&rsquo;", "’")
            .replace("&lsquo;", "‘")
            .replace("&rdquo;", "”")
            .replace("&ldquo;", "“")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .trim()
    }
}
