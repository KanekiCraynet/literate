package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference

/**
 * Kiryuu (v8.kiryuu.to) via its public WordPress REST API: `manga` posts
 * for catalog/search/detail metadata, `chapter` posts for page images.
 * The chapter list itself is parsed from the detail page HTML, because
 * REST chapter search misses entries on long series (549 of 951 chapters
 * for Magic Emperor when checked 2026-12-20) while the detail page links
 * every chapter as /manga/<slug>/chapter-<num>.<postId>/.
 */
object KiryuuApi {
    private const val BASE = "https://v8.kiryuu.to"
    private const val API = "$BASE/wp-json/wp/v2"
    val ALLOWED_HOSTS = setOf("v8.kiryuu.to")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    // manga-type taxonomy term ids, verified live 2026-12-20.
    private fun typeTermId(typeFilter: ComicType?): Int? = when (typeFilter) {
        ComicType.MANGA -> 8683
        ComicType.MANHWA -> 8679
        ComicType.WEBTOON -> 8687 // manhua, same mapping as other sources
        null -> null
    }

    private suspend fun httpGet(url: String): String? {
        if (!isAllowedHost(url, ALLOWED_HOSTS)) return null
        // Blocking connect/read ignores coroutine cancellation, so a stalled
        // Kiryuu would hold the caller's withTimeoutOrNull deadline until the
        // socket timeout. Disconnecting the live connection from the
        // cancellation handler unblocks it; configure runs per redirect hop,
        // so the ref always points at the hop in flight.
        val liveConn = AtomicReference<HttpURLConnection?>(null)
        val cancelHandle = currentCoroutineContext()
            .let { it[Job] }
            ?.invokeOnCompletion(onCancelling = true) { cause ->
                if (cause is CancellationException) liveConn.get()?.disconnect()
            }
        try {
            val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
                liveConn.set(c)
                c.requestMethod = "GET"
                c.connectTimeout = 9000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "application/json,text/html")
                c.setRequestProperty("Referer", "$BASE/")
            } ?: run {
                currentCoroutineContext().ensureActive()
                return null
            }
            return try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { it.readCappedText() }
                } else null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            } finally {
                conn.disconnect()
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun cachedText(cacheKey: String, url: String): String? {
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let { return it }
        val fresh = httpGet(url)
        if (fresh != null) {
            LiterateCache.putCachedApiResponse(cacheKey, fresh)
            return fresh
        }
        return LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val typeParam = typeTermId(typeFilter)?.let { "&manga-type=$it" }.orEmpty()
        val url = "$API/manga?orderby=modified&order=desc&per_page=24&page=$safePage" +
            "$typeParam&_embed=wp:featuredmedia,wp:term" +
            "&_fields=slug,title,_links,_embedded"
        val text = cachedText("kiryuu_catalog_$url", url) ?: return@withContext emptyList()
        parseMangaList(text, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val typeParam = typeTermId(typeFilter)?.let { "&manga-type=$it" }.orEmpty()
        val url = "$API/manga?search=$enc&per_page=24$typeParam" +
            "&_embed=wp:featuredmedia,wp:term&_fields=slug,title,_links,_embedded"
        val text = cachedText("kiryuu_search_$url", url) ?: return@withContext emptyList()
        parseMangaList(text, typeFilter)
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ky_")
        if (!isPathSafeToken(slug)) return@withContext comic
        val metaUrl = "$API/manga?slug=$slug&_embed=wp:featuredmedia,wp:term" +
            "&_fields=slug,title,content,_links,_embedded"
        val metaText = cachedText("kiryuu_detail_$slug", metaUrl)
        val meta = metaText?.let { parseMangaList(it, comic.type).firstOrNull() }
        val synopsis = metaText?.let { parseSynopsis(it) }.orEmpty()
        val html = cachedText("kiryuu_chapters_$slug", "$BASE/manga/$slug/")
        val chapters = html?.let { parseChapterLinks(it, slug) }.orEmpty()
        comic.copy(
            title = meta?.title?.ifBlank { comic.title } ?: comic.title,
            coverUrl = meta?.coverUrl?.ifBlank { comic.coverUrl } ?: comic.coverUrl,
            status = meta?.status?.ifBlank { comic.status } ?: comic.status,
            genres = meta?.genres?.takeIf { it.isNotEmpty() } ?: comic.genres,
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters },
            estimatedChapters = maxOf(comic.estimatedChapters, chapters.size)
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> =
        withContext(Dispatchers.IO) {
            val postId = chapterPath.removePrefix("ky_ch_")
            if (postId.isBlank() || !postId.all { it.isDigit() }) {
                return@withContext emptyList()
            }
            val url = "$API/chapter/$postId?_fields=content"
            val text = cachedText("kiryuu_pages_$postId", url)
                ?: return@withContext emptyList()
            parseChapterImages(text)
        }

    internal fun parseMangaList(jsonText: String, fallbackType: ComicType?): List<ComicItem> {
        val array = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        val result = ArrayList<ComicItem>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val slug = item.optString("slug").trim()
            if (slug.isBlank() || !isPathSafeToken(slug)) continue
            val title = decodeHtml(
                item.optJSONObject("title")?.optString("rendered").orEmpty()
            ).trim()
            if (title.isBlank()) continue
            val embedded = item.optJSONObject("_embedded")
            val cover = embedded?.optJSONArray("wp:featuredmedia")
                ?.optJSONObject(0)?.optString("source_url").orEmpty()
            var status = "Ongoing"
            var type = fallbackType ?: ComicType.MANGA
            val genres = ArrayList<String>()
            val termGroups = embedded?.optJSONArray("wp:term")
            if (termGroups != null) {
                for (g in 0 until termGroups.length()) {
                    val group = termGroups.optJSONArray(g) ?: continue
                    for (t in 0 until group.length()) {
                        val term = group.optJSONObject(t) ?: continue
                        when (term.optString("taxonomy")) {
                            "status" -> status =
                                term.optString("name").ifBlank { status }
                            "type" -> type = when (term.optString("slug")) {
                                "manhwa" -> ComicType.MANHWA
                                "manhua", "mangatoon" -> ComicType.WEBTOON
                                else -> ComicType.MANGA
                            }
                            "genre" -> term.optString("name")
                                .takeIf { it.isNotBlank() }?.let { genres.add(it) }
                        }
                    }
                }
            }
            result.add(
                ComicItem(
                    id = "ky_$slug",
                    title = ComicRepository.cleanComicTitle(title),
                    type = type,
                    path = "$BASE/manga/$slug/",
                    coverUrl = cover,
                    status = status,
                    genres = listOf(type.label) + genres
                )
            )
        }
        return result
    }

    internal fun parseSynopsis(jsonText: String): String {
        val array = runCatching { JSONArray(jsonText) }.getOrNull() ?: return ""
        val content = array.optJSONObject(0)
            ?.optJSONObject("content")?.optString("rendered").orEmpty()
        return decodeHtml(content.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ").trim()
    }

    internal fun parseChapterLinks(html: String, slug: String): List<ComicChapter> {
        val pattern = Regex(
            """href="https://v8\.kiryuu\.to/manga/${Regex.escape(slug)}/chapter-([0-9]+(?:\.[0-9]+)?)\.(\d+)/""""
        )
        val byPostId = LinkedHashMap<String, Double>()
        for (match in pattern.findAll(html)) {
            val number = match.groupValues[1].toDoubleOrNull() ?: continue
            byPostId.putIfAbsent(match.groupValues[2], number)
        }
        return byPostId.entries
            .sortedBy { it.value }
            .mapIndexed { index, (postId, number) ->
                ComicChapter(
                    number = index + 1,
                    title = "Chapter ${formatChapterNumber(number)}",
                    path = "ky_ch_$postId"
                )
            }
    }

    internal fun parseChapterImages(jsonText: String): List<String> {
        val content = runCatching { JSONObject(jsonText) }.getOrNull()
            ?.optJSONObject("content")?.optString("rendered").orEmpty()
        // Chapter content mixes double- and single-quoted src attributes
        // (e.g. post 153249 is all single-quoted), so accept both.
        return Regex("""<img[^>]+src=(?:"([^"]+)"|'([^']+)')""")
            .findAll(content)
            .map { decodeHtml(it.groupValues[1].ifEmpty { it.groupValues[2] }).trim() }
            .filter { it.startsWith("https://") }
            .distinct()
            .toList()
    }

    private fun formatChapterNumber(number: Double): String =
        if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()

    private fun decodeHtml(raw: String): String = raw
        .replace("&#8217;", "'")
        .replace("&#8216;", "'")
        .replace("&#8220;", "\"")
        .replace("&#8221;", "\"")
        .replace("&#8230;", "...")
        .replace("&#038;", "&")
        .replace("&hellip;", "...")
        .replace("&nbsp;", " ")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}
