package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.coroutines.resume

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
        // socket timeout. Run the fetch on its own thread and disconnect the
        // live connection on cancellation; configure runs per redirect hop,
        // so the ref always points at the hop in flight.
        return suspendCancellableCoroutine { cont ->
            val liveCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
            cont.invokeOnCancellation { liveCall.get()?.cancel() }
            Thread {
                val result = blockingHttpGet(url, liveCall)
                if (cont.isActive) cont.resume(result)
            }.apply { isDaemon = true }.start()
        }
    }

    private fun blockingHttpGet(
        url: String,
        liveCall: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>
    ): String? = ResilientHttp.getText(
        url, ALLOWED_HOSTS,
        mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json,text/html", "Referer" to "$BASE/"),
        liveCall
    ).body

    /**
     * Validated cache: [validate] is the shape the parser needs
     * (WP JSON array/object, chapter-link HTML). An error payload
     * with HTTP 200 is neither written nor served fresh/stale.
     */
    private suspend fun cachedText(
        cacheKey: String,
        url: String,
        validate: (String) -> Boolean
    ): String? = LiterateCache.cachedApiResponseSuspend(cacheKey, validate) {
        httpGet(url)
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val typeParam = typeTermId(typeFilter)?.let { "&manga-type=$it" }.orEmpty()
        val url = "$API/manga?orderby=modified&order=desc&per_page=24&page=$safePage" +
            "$typeParam&_embed=wp:featuredmedia,wp:term" +
            "&_fields=slug,title,_links,_embedded"
        val text = cachedText("kiryuu_catalog_$url", url, ProviderPayload::isJsonArray) ?: return@withContext providerFailure("Kiryuu", failOnError)
        parseMangaList(text, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val typeParam = typeTermId(typeFilter)?.let { "&manga-type=$it" }.orEmpty()
        val url = "$API/manga?search=$enc&per_page=24$typeParam" +
            "&_embed=wp:featuredmedia,wp:term&_fields=slug,title,_links,_embedded"
        val text = cachedText("kiryuu_search_$url", url, ProviderPayload::isJsonArray) ?: return@withContext providerFailure("Kiryuu", failOnError)
        parseMangaList(text, typeFilter)
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ky_")
        if (!isPathSafeToken(slug)) return@withContext comic
        val metaUrl = "$API/manga?slug=$slug&_embed=wp:featuredmedia,wp:term" +
            "&_fields=slug,title,content,_links,_embedded"
        val metaText = cachedText("kiryuu_detail_$slug", metaUrl, ProviderPayload::isJsonArray)
        val meta = metaText?.let { parseMangaList(it, comic.type).firstOrNull() }
        val synopsis = metaText?.let { parseSynopsis(it) }.orEmpty()
        val html = cachedText("kiryuu_chapters_$slug", "$BASE/manga/$slug/") { ProviderPayload.isHtml(it, "/manga/$slug/") }
        val chapters = html?.let { parseChapterLinks(it, slug) }.orEmpty()
        val resolvedGenres =
            meta?.genres?.takeIf { it.isNotEmpty() } ?: comic.genres
        comic.copy(
            title = meta?.title?.ifBlank { comic.title } ?: comic.title,
            coverUrl = meta?.coverUrl?.ifBlank { comic.coverUrl } ?: comic.coverUrl,
            // Unknown from a term-less refresh must not erase a
            // known status.
            status = meta?.status?.takeIf {
                it.isNotBlank() && !it.equals("Unknown", true)
            } ?: comic.status,
            genres = resolvedGenres,
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters },
            isAdult = comic.isAdult || comicAdultSignal(resolvedGenres),
            author = meta?.author?.ifBlank { comic.author } ?: comic.author,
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
            val text = cachedText("kiryuu_pages_$postId", url) { ProviderPayload.isJsonObjectField(it, "content") }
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
            var status = "Unknown"
            var type = fallbackType ?: ComicType.MANGA
            val genres = ArrayList<String>()
            val authors = ArrayList<String>()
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
                            "series-author", "author", "artist" ->
                                term.optString("name").trim()
                                    .takeIf { it.isNotBlank() && it !in authors }
                                    ?.let { authors.add(it) }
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
                    genres = genres,
                    isAdult = comicAdultSignal(genres),
                    author = authors.joinToString(", ")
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
