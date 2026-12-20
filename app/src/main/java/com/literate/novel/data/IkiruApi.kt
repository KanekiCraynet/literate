package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Ikiru (v1.ikiru.ws), a Nuxt SSR site with no public JSON API found when
 * checked 2026-12-20, so catalog/search/detail/chapter pages are parsed
 * from server-rendered HTML:
 * - catalog/search: /advanced-search?sort=latest&page=N&type=MANHWA, q=...
 * - detail: /series/<slug> (genre pills, Tipe/Status, synopsis, chapter links)
 * - chapter: /series/<slug>/chapter/<num> (cdn.ikiru.app page images)
 */
object IkiruApi {
    private const val BASE = "https://v1.ikiru.ws"
    val ALLOWED_HOSTS = setOf("v1.ikiru.ws")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun typeParam(typeFilter: ComicType?): String = when (typeFilter) {
        ComicType.MANGA -> "&type=MANGA"
        ComicType.MANHWA -> "&type=MANHWA"
        ComicType.WEBTOON -> "&type=MANHUA"
        null -> ""
    }

    private suspend fun httpGet(url: String): String? {
        if (!isAllowedHost(url, ALLOWED_HOSTS)) return null
        // Blocking connect/read ignores coroutine cancellation, so a stalled
        // Ikiru would hold the caller's withTimeoutOrNull deadline until the
        // socket timeout. Run the fetch on its own thread and disconnect the
        // live connection on cancellation; configure runs per redirect hop,
        // so the ref always points at the hop in flight. Same pattern as
        // KiryuuApi (PR #69 review).
        val liveConn = AtomicReference<HttpURLConnection?>(null)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { liveConn.get()?.disconnect() }
            Thread {
                val result = blockingHttpGet(url, liveConn)
                if (cont.isActive) cont.resume(result)
            }.apply { isDaemon = true }.start()
        }
    }

    private fun blockingHttpGet(
        url: String,
        liveConn: AtomicReference<HttpURLConnection?>
    ): String? {
        // allowedHosts pins every redirect hop to v1.ikiru.ws, not just the
        // start URL, so Ikiru cannot redirect the fetch to another host.
        val conn = SafeHttps.openSafeHttpsConnection(
            url,
            configure = { c ->
                liveConn.set(c)
                c.requestMethod = "GET"
                c.connectTimeout = 9000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "text/html")
                c.setRequestProperty("Referer", "$BASE/")
            },
            allowedHosts = ALLOWED_HOSTS
        ) ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { it.readCappedText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * [marker] must appear in a genuine Ikiru page of this kind. A 2xx body
     * without it (markup change, interstitial) is not cached and does not
     * replace a usable stale entry; the stale entry is served instead. A
     * marker, not a non-empty parse, so genuine no-results search pages
     * still cache.
     */
    private suspend fun cachedText(cacheKey: String, url: String, marker: String): String? {
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let { return it }
        val fresh = httpGet(url)
        if (fresh != null && fresh.contains(marker)) {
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
        val url = "$BASE/advanced-search?sort=latest&page=$safePage${typeParam(typeFilter)}"
        val html = cachedText("ikiru_catalog_$url", url, "advanced-search")
            ?: return@withContext emptyList()
        parseCards(html, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$BASE/advanced-search?q=$enc${typeParam(typeFilter)}"
        val html = cachedText("ikiru_search_$url", url, "advanced-search")
            ?: return@withContext emptyList()
        parseCards(html, typeFilter)
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ik_")
        if (!isPathSafeToken(slug)) return@withContext comic
        val html = cachedText("ikiru_detail_$slug", "$BASE/series/$slug", "/series/$slug")
            ?: return@withContext comic
        val detail = parseDetail(html, slug)
        comic.copy(
            coverUrl = detail.coverUrl.ifBlank { comic.coverUrl },
            status = detail.status.ifBlank { comic.status },
            genres = detail.genres.takeIf { it.isNotEmpty() } ?: comic.genres,
            synopsis = detail.synopsis.ifBlank { comic.synopsis },
            chapters = detail.chapters.ifEmpty { comic.chapters },
            estimatedChapters = maxOf(comic.estimatedChapters, detail.chapters.size)
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> =
        withContext(Dispatchers.IO) {
            // ik_ch_<slug>/<num>
            val rest = chapterPath.removePrefix("ik_ch_")
            val slug = rest.substringBefore("/")
            val number = rest.substringAfter("/", "")
            if (!isPathSafeToken(slug) ||
                number.toDoubleOrNull() == null
            ) {
                return@withContext emptyList()
            }
            val html = cachedText(
                "ikiru_pages_${slug}_$number",
                "$BASE/series/$slug/chapter/$number",
                "cdn.ikiru.app"
            ) ?: return@withContext emptyList()
            parseChapterImages(html)
        }

    internal fun parseCards(html: String, fallbackType: ComicType?): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        for (block in html.split(Regex("<article class=\"card\"[^>]*>")).drop(1)) {
            val slug = Regex("""href="/series/([a-z0-9-]+)"""")
                .find(block)?.groupValues?.get(1) ?: continue
            if (!seen.add(slug)) continue
            val title = Regex("""<h3><a href="/series/[a-z0-9-]+">([^<]+)</a></h3>""")
                .find(block)?.groupValues?.get(1)?.let { decodeHtml(it).trim() }
                .orEmpty()
            if (title.isBlank()) continue
            val cover = Regex("""<img src="([^"]+)" alt="Cover """)
                .find(block)?.groupValues?.get(1)?.let { decodeHtml(it) }
                ?.takeIf { it.startsWith("https://") }.orEmpty()
            val type = when {
                block.contains("<title>Korea Selatan</title>") -> ComicType.MANHWA
                block.contains("<title>Jepang</title>") -> ComicType.MANGA
                block.contains("<title>China</title>") ||
                    block.contains("<title>Tiongkok</title>") -> ComicType.WEBTOON
                else -> fallbackType ?: ComicType.MANGA
            }
            val latestChapter = Regex(
                """href="/series/${Regex.escape(slug)}/chapter/([0-9]+(?:\.[0-9]+)?)""""
            ).findAll(block).mapNotNull { it.groupValues[1].toDoubleOrNull() }
                .maxOrNull() ?: 0.0
            result.add(
                ComicItem(
                    id = "ik_$slug",
                    title = ComicRepository.cleanComicTitle(title),
                    type = type,
                    path = "$BASE/series/$slug",
                    coverUrl = cover,
                    status = "Ongoing",
                    genres = listOf(type.label),
                    estimatedChapters = latestChapter.toInt()
                )
            )
        }
        return result
    }

    internal data class Detail(
        val coverUrl: String,
        val status: String,
        val genres: List<String>,
        val synopsis: String,
        val chapters: List<ComicChapter>
    )

    internal fun parseDetail(html: String, slug: String): Detail {
        val cover = Regex("""property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1)?.let { decodeHtml(it) }
            ?.takeIf { it.startsWith("https://") }.orEmpty()
        val status = Regex("""<dt[^>]*>Status</dt><dd[^>]*>([^<]+)</dd>""")
            .find(html)?.groupValues?.get(1)?.trim()
            ?.lowercase()?.replaceFirstChar { it.uppercase() }.orEmpty()
        val genres = Regex("""href="/advanced-search\?genre=([^"&]+)"""")
            .findAll(html)
            .map { decodeHtml(it.groupValues[1]).trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        val synopsis = Regex("""class="[^"]*synopsis-text[^"]*"[^>]*>([^<]+)<""")
            .find(html)?.groupValues?.get(1)?.let { decodeHtml(it).trim() }.orEmpty()
        val numbers = Regex(
            """href="/series/${Regex.escape(slug)}/chapter/([0-9]+(?:\.[0-9]+)?)""""
        ).findAll(html)
            .mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .distinct()
            .sorted()
            .toList()
        val chapters = numbers.mapIndexed { index, number ->
            ComicChapter(
                number = index + 1,
                title = "Chapter ${formatChapterNumber(number)}",
                path = "ik_ch_$slug/${formatChapterNumber(number)}"
            )
        }
        return Detail(cover, status, genres, synopsis, chapters)
    }

    internal fun parseChapterImages(html: String): List<String> =
        Regex("""<img[^>]+src="(https://cdn\.ikiru\.app/[^"]+)"""")
            .findAll(html)
            .map { decodeHtml(it.groupValues[1]).trim() }
            .distinct()
            .toList()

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
