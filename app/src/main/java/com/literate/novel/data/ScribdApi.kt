package com.literate.novel.data

import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray

object ScribdApi {
    private val DOC_URLS = mapOf(
        "890791524" to "https://id.scribd.com/document/890791524/Book-All-Tomorrows-1",
        "825597091" to "https://id.scribd.com/document/825597091/Metamorfosis-Franz-Kafka-Ahmad-Agil-Z-Library",
        "785805928" to "https://id.scribd.com/document/785805928/karamazov-bersaudara-buku-I-bagian-1-testes",
        "21279296" to "https://id.scribd.com/document/21279296/The-Chronicles-of-Narnia-Keponakan-Penyihir-Tamat",
        "10026457" to "https://id.scribd.com/doc/10026457/The-Chronicles-of-Narnia-the-Lion-the-Witch-and-the-Wardrobe-Indonesia-Bag-01",
        "888585392" to "https://id.scribd.com/document/888585392/1540157347-HarlanEllison-IHaveNoMouthandIMustScream-1",
        "888726161" to "https://id.scribd.com/document/888726161/Harry-Potter-Dan-Orde-Phoenix-05-J-K-Rowling-1"
    )
    private const val PAGES_PER_CHAPTER = 5

    fun buildAllTomorrowsChapters(): List<ChapterItem> = buildChapters("890791524", 122)

    fun buildMetamorfosisChapters(): List<ChapterItem> = buildChapters("825597091", 113)

    fun buildKaramazovChapters(): List<ChapterItem> = buildChapters("785805928", 24)

    fun buildNarniaKeponakanChapters(): List<ChapterItem> = buildChapters("21279296", 276)

    fun buildNarniaLionChapters(): List<ChapterItem> = buildChapters("10026457", 42)

    fun buildIHaveNoMouthChapters(): List<ChapterItem> = buildChapters("888585392", 11)

    fun buildHarryPotter5Chapters(): List<ChapterItem> = buildChapters("888726161", 819)

    private fun buildChapters(docId: String, totalPages: Int): List<ChapterItem> {
        val list = ArrayList<ChapterItem>()
        var num = 1
        var start = 1
        while (start <= totalPages) {
            val end = (start + PAGES_PER_CHAPTER - 1).coerceAtMost(totalPages)
            list.add(
                ChapterItem(
                    number = num,
                    title = "Bagian $num (Hal. $start–$end)",
                    reads = "—",
                    readTime = "6 min read",
                    externalUrl = "scribd://$docId/$start-$end"
                )
            )
            num++
            start = end + 1
        }
        return list
    }

    // Only the Scribd document host and its asset CDN may be fetched.
    // The JSONP page URLs are extracted from Scribd HTML with a regex that
    // already pins html.scribdassets.com; the host check here is the
    // enforcement point.
    val ALLOWED_HOSTS = setOf("id.scribd.com", "html.scribdassets.com")
    private val ASSET_HOSTS = setOf("html.scribdassets.com")

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            c.setRequestProperty("Accept", "*/*")
        } ?: return null
        return try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun getPageJsonpUrls(docId: String): Map<Int, String> {
        val docUrl = DOC_URLS[docId] ?: return emptyMap()
        val cacheKey = "scribd_pages_v1_$docId"
        val rawUrls = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: run {
                val html = httpGet(docUrl) ?: return emptyMap()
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
        val cacheKey = "scribd_ch_v6_$externalUrl"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.takeIf { it.isNotBlank() }?.let {
            return@withContext it
        }

        val withoutScheme = externalUrl.removePrefix("scribd://")
        val docId = withoutScheme.substringBefore("/", "").takeIf { it.isNotBlank() } ?: return@withContext null
        val rangePart = withoutScheme.substringAfter("/", "")
        val parts = rangePart.split("-")
        val startPage = parts.getOrNull(0)?.toIntOrNull() ?: return@withContext null
        val endPage = parts.getOrNull(1)?.toIntOrNull() ?: startPage

        val urlMap = getPageJsonpUrls(docId)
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

        val topRegex = Regex("""top:(\d+)px""", RegexOption.IGNORE_CASE)
        val leftRegex = Regex("""left:(\d+)px""", RegexOption.IGNORE_CASE)
        val wordSpanRegex = Regex("""<span\b[^>]*class="?w\d*"?[^>]*>\s*</span>""", RegexOption.IGNORE_CASE)
        val tagRegex = Regex("<[^>]+>")
        val lineSpans = LinkedHashMap<Int, MutableList<Pair<Int, String>>>()

        val textLayerStart = html.indexOf("text_layer")
        val imageLayerStart = html.indexOf("image_layer")
        val textHtml = if (textLayerStart >= 0 && imageLayerStart > textLayerStart) {
            html.substring(textLayerStart, imageLayerStart)
        } else html

        val chunks = textHtml.split(Regex("""<span\s+class="?a\b""", RegexOption.IGNORE_CASE))
        for (i in 1 until chunks.size) {
            val chunk = chunks[i]
            val styleMatch = Regex("""style="([^"]*)"""", RegexOption.IGNORE_CASE).find(chunk) ?: continue
            val style = styleMatch.groupValues[1]
            val top = topRegex.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val left = leftRegex.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val gtIdx = chunk.indexOf('>')
            if (gtIdx < 0) continue
            val divEnd = chunk.indexOf("<div", gtIdx)
            val innerHtml = if (divEnd > gtIdx) chunk.substring(gtIdx + 1, divEnd) else chunk.substring(gtIdx + 1)
            val withWordSpaces = wordSpanRegex.replace(innerHtml, " ")
            val text = decodeHtml(withWordSpaces.replace(tagRegex, ""))
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (text.isBlank()) continue
            if (text.equals("Machine Translated by Google", ignoreCase = true)) continue
            if (text == pageNum.toString()) continue
            if (text.contains("http://", ignoreCase = true) || text.contains("https://", ignoreCase = true)) continue
            if (Regex("""^\d{1,2}/\d{1,2}/\d{2,4}\b""").containsMatchIn(text)) continue
            if (Regex("""^\d{1,3}/\d{1,3}$""").matches(text)) continue
            val bucket = (top / 20) * 20
            lineSpans.getOrPut(bucket) { ArrayList() }.add(left to text)
        }

        val rawLines = lineSpans.entries
            .sortedBy { it.key }
            .map { (top, spans) ->
                val lineText = spans.sortedBy { it.first }.joinToString(" ") { it.second }
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                top to lineText
            }
            .filter { (_, lineText) ->
                lineText.isNotBlank() &&
                    !lineText.contains("http://", ignoreCase = true) &&
                    !lineText.contains("https://", ignoreCase = true) &&
                    !Regex("""^\d{1,2}/\d{1,2}/\d{2,4}\b""").containsMatchIn(lineText) &&
                    !Regex("""^\d{1,3}/\d{1,3}$""").matches(lineText)
            }

        val mergedDropCaps = ArrayList<Pair<Int, String>>(rawLines.size)
        var pendingDropCap: String? = null
        for ((top, lineText) in rawLines) {
            if (pendingDropCap != null) {
                mergedDropCaps.add(top to (pendingDropCap + lineText))
                pendingDropCap = null
            } else if (lineText.length == 1 && lineText[0].isUpperCase()) {
                pendingDropCap = lineText
            } else {
                mergedDropCaps.add(top to lineText)
            }
        }
        if (pendingDropCap != null) {
            mergedDropCaps.add(0 to pendingDropCap)
        }

        val gaps = mergedDropCaps.zipWithNext { a, b -> b.first - a.first }.filter { it in 35..260 }.sorted()
        val typicalStep = if (gaps.isNotEmpty()) gaps[gaps.size / 2] else 110

        val paragraphs = ArrayList<String>()
        val curPara = StringBuilder()
        var prevTop = -1
        var prevText = ""

        for ((top, lineText) in mergedDropCaps) {
            val isHeading = (prevText.length <= 45 && prevText.all { !it.isLowerCase() } && prevText.any { it.isLetter() }) ||
                Regex("""^\d+\.\s""").containsMatchIn(lineText) ||
                Regex("""^\d+\.\s""").containsMatchIn(prevText)
            val endsSentence = prevText.endsWith('.') || prevText.endsWith('!') ||
                prevText.endsWith('?') || prevText.endsWith('”') || prevText.endsWith('"')
            val largeGap = prevTop >= 0 && (top - prevTop) > (typicalStep * 1.38)
            val startsNewPara = curPara.isEmpty() || largeGap || isHeading ||
                (endsSentence && (prevText.length < 48 || lineText.startsWith("“") || lineText.startsWith("\"") || lineText.startsWith("—")))

            if (startsNewPara) {
                if (curPara.isNotEmpty()) {
                    paragraphs.add(curPara.toString().trim())
                    curPara.setLength(0)
                }
                curPara.append(lineText)
            } else {
                if (curPara.endsWith("-")) {
                    curPara.setLength(curPara.length - 1)
                    curPara.append(lineText)
                } else {
                    curPara.append(' ').append(lineText)
                }
            }
            prevTop = top
            prevText = lineText
        }
        if (curPara.isNotEmpty()) {
            paragraphs.add(curPara.toString().trim())
        }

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
        // The URL comes from Scribd page HTML: only the asset CDN is
        // accepted (the caller also filters on "scribdassets.com/", which
        // is a substring match and must not be trusted on its own).
        if (!isAllowedHost(url, ASSET_HOSTS)) return false
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
        } ?: return false
        return try {
            if (conn.responseCode !in 200..299) return false
            val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
            val bytes = conn.inputStream.use { it.readCappedBytes() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return false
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
