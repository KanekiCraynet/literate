package com.literate.novel.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

object FlipHtml5Api {

    private val NGNL_VOLUMES = listOf(
        9 to "xgemm/jmtm",
        10 to "xgemm/ofzd",
        11 to "xgemm/rnyc",
        12 to "raipm/tkgv"
    )

    val ALLOWED_HOSTS = setOf("online.fliphtml5.com")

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
            c.setRequestProperty("Referer", "https://online.fliphtml5.com/")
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

    private fun fetchPagesArray(bookPath: String): List<String> {
        // bookPath is interpolated into a fixed-host URL; it must be exactly
        // two safe segments (e.g. "xgemm/jmtm") so a crafted fliphtml5://
        // chapter URL cannot traverse to another path on the host.
        val segments = bookPath.split("/")
        if (segments.size != 2 || segments.any { !isPathSafeToken(it) }) return emptyList()
        val cacheKey = "fh5_pages_v1_${bookPath.replace("/", "_")}"
        val raw = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet("https://online.fliphtml5.com/$bookPath/files/search/search_config.js")?.also {
                if (it.contains("textForPages")) LiterateCache.putCachedApiResponse(cacheKey, it)
            }
            ?: return emptyList()

        val eqIdx = raw.indexOf('[')
        val endIdx = raw.lastIndexOf(']')
        if (eqIdx < 0 || endIdx <= eqIdx) return emptyList()
        return try {
            val arr = JSONArray(raw.substring(eqIdx, endIdx + 1))
            List(arr.length()) { i -> arr.optString(i, "") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseVolumeChapters(volNum: Int, bookPath: String): List<ChapterItem> {
        val pages = fetchPagesArray(bookPath)
        if (pages.isEmpty()) return emptyList()

        val tocIndex = pages.indexOfFirst { it.contains("Contents", ignoreCase = true) }
        if (tocIndex < 0) return emptyList()

        val skipEntries = setOf("contents", "cover", "insert", "title page", "copyright", "yen newsletter")
        val tocLines = pages[tocIndex]
            .split(Regex("""\r?\n"""))
            .map { it.trim() }
            .filter { line ->
                line.isNotBlank() && line.lowercase() !in skipEntries &&
                    !line.startsWith("Stay up to date", ignoreCase = true)
            }
        if (tocLines.isEmpty()) return emptyList()

        val searchStart = (tocIndex + 1).coerceAtMost(pages.size)
        val matchedStarts = ArrayList<Pair<String, Int>>()
        var cursor = searchStart
        for (title in tocLines) {
            val shortKey = title.substringBefore(":").trim()
            var foundIdx = -1
            for (p in cursor until pages.size) {
                val firstLines = pages[p]
                    .split(Regex("""\r?\n"""))
                    .take(4)
                    .joinToString(" ")
                    .replace('\t', ' ')
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (firstLines.contains(title, ignoreCase = true) ||
                    (shortKey.length >= 5 && firstLines.startsWith(shortKey, ignoreCase = true))
                ) {
                    foundIdx = p
                    break
                }
            }
            if (foundIdx >= 0) {
                matchedStarts.add(title to foundIdx)
                cursor = foundIdx + 1
            }
        }
        if (matchedStarts.isEmpty()) return emptyList()

        val out = ArrayList<ChapterItem>(matchedStarts.size)
        for (i in matchedStarts.indices) {
            val (chTitle, startPage) = matchedStarts[i]
            val endPage = if (i + 1 < matchedStarts.size) matchedStarts[i + 1].second else pages.size
            out.add(
                ChapterItem(
                    number = i + 1,
                    title = "Vol. $volNum · $chTitle",
                    reads = "",
                    readTime = "LN",
                    externalUrl = "fliphtml5://$bookPath/$startPage/$endPage"
                )
            )
        }
        return out
    }

    suspend fun fetchNgnlVol9To12(startNumber: Int): List<ChapterItem> = withContext(Dispatchers.IO) {
        val all = ArrayList<ChapterItem>()
        var num = startNumber
        for ((vol, path) in NGNL_VOLUMES) {
            val chs = parseVolumeChapters(vol, path)
            for (ch in chs) {
                all.add(ch.copy(number = num++))
            }
        }
        all
    }

    suspend fun fetchChapterText(flipUrl: String): String? = withContext(Dispatchers.IO) {
        val raw = flipUrl.removePrefix("fliphtml5://")
        val parts = raw.split("/")
        if (parts.size < 4) return@withContext null
        val bookPath = "${parts[0]}/${parts[1]}"
        val startIdx = parts[2].toIntOrNull() ?: return@withContext null
        val endIdx = parts[3].toIntOrNull() ?: return@withContext null

        val pages = fetchPagesArray(bookPath)
        if (pages.isEmpty() || startIdx !in pages.indices) return@withContext null
        val safeEnd = endIdx.coerceIn(startIdx + 1, pages.size)

        val paragraphs = ArrayList<String>()
        for (p in startIdx until safeEnd) {
            val pageText = pages[p]
            if (pageText.isBlank()) continue
            if (pageText.contains("Yen Newsletter", ignoreCase = true) ||
                pageText.contains("Zerobooks Universal", ignoreCase = true)
            ) continue

            val lines = pageText.split(Regex("""\r?\n"""))
            val sb = StringBuilder()
            for (rawLine in lines) {
                val clean = rawLine.replace('\t', ' ').replace(Regex("""\s+"""), " ").trim()
                if (clean.isBlank()) {
                    if (sb.isNotEmpty()) {
                        paragraphs.add(sb.toString().trim())
                        sb.clear()
                    }
                    continue
                }
                if (sb.isEmpty()) {
                    sb.append(clean)
                } else {
                    val prev = sb.toString()
                    val endsSentence = prev.endsWith(".") || prev.endsWith("!") || prev.endsWith("?") ||
                        prev.endsWith("\"") || prev.endsWith("”") || prev.endsWith("…")
                    if (endsSentence && clean.firstOrNull()?.isUpperCase() == true) {
                        paragraphs.add(prev)
                        sb.clear()
                        sb.append(clean)
                    } else {
                        sb.append(' ').append(clean)
                    }
                }
            }
            if (sb.isNotEmpty()) {
                paragraphs.add(sb.toString().trim())
            }
        }
        paragraphs.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }
}
