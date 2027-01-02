package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * BacaKomik via the Sanka Vollerei REST API (JSON). Only the endpoints
 * the app needs are used: latest, type, search, detail, chapter.
 * Requests go straight from the user's device, so Sanka's per-IP rate
 * limit (45/min) applies per user; responses are cached locally to
 * stay well under it.
 *
 * Payload shapes differ from the KomikIndo endpoints on the same API
 * (verified live 21 Dec 2026): list items carry "cover", detail is a
 * top-level "detail" object (status/genres[].title/chapters/synopsis/
 * cover), and chapter "images" is an array of URL strings.
 */
object BacaKomikApi {
    private const val API_BASE = "https://www.sankavollerei.web.id/comic/bacakomik"
    private const val SITE_BASE = "https://bacakomik.my"

    // Chapter paths stay bacakomik.my URLs so existing routing in
    // KeiyoushiComicApi keeps recognising them; the slug is extracted
    // from the URL before calling Sanka.
    val ALLOWED_HOSTS = setOf("bacakomik.my", "www.bacakomik.my", "bacakomik.cx")

    private fun httpGetJson(url: String): JSONObject? {
        val body = ResilientHttp.getText(
            url, setOf("www.sankavollerei.web.id"), mapOf("Accept" to "application/json")
        ).body ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        return if (json.optBoolean("success")) json else null
    }

    /**
     * Validated cache: only a Sanka success envelope carrying the shape
     * [validate] accepts is written or served (fresh or stale). An error
     * payload with HTTP 200 used to lock the provider for 24h.
     */
    private fun cachedJson(
        cacheKey: String,
        url: String,
        validate: (String) -> Boolean
    ): JSONObject? {
        val raw = LiterateCache.cachedApiResponse(
            cacheKey,
            validate
        ) { httpGetJson(url)?.toString() } ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1,
        genre: String = "Semua",
        status: String = "Semua",
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val url = when (typeFilter) {
            ComicType.MANGA -> "$API_BASE/type/Manga/$safePage"
            ComicType.MANHWA -> "$API_BASE/type/Manhwa/$safePage"
            ComicType.WEBTOON -> "$API_BASE/type/Manhua/$safePage"
            null -> "$API_BASE/latest/$safePage"
        }
        val json = cachedJson("sanka_bacakomik_$url", url, { ProviderPayload.isSankaArray(it, "komikList", "data") }) ?: return@withContext providerFailure("BacaKomik", failOnError)
        // genre/status are not echoed onto items (list states
        // neither); ComicRepository filters on real fields.
        parseList(json, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val url = "$API_BASE/search/$enc/1"
        val json = cachedJson("sanka_bacakomik_search_$enc", url, { ProviderPayload.isSankaArray(it, "komikList", "data") }) ?: return@withContext providerFailure("BacaKomik", failOnError)
        val parsed = parseList(json, typeFilter)
        if (typeFilter == null) parsed else parsed.filter { it.type == typeFilter }
    }

    internal fun parseList(
        json: JSONObject,
        fallbackType: ComicType?
    ): List<ComicItem> {
        // latest/search return "komikList", type returns "data".
        val array: JSONArray = json.optJSONArray("komikList")
            ?: json.optJSONArray("data")
            ?: return emptyList()
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val slug = item.optString("slug").trim()
            if (slug.isBlank() || !seen.add(slug)) continue
            val title = ComicRepository.cleanComicTitle(item.optString("title"))
            if (title.isBlank()) continue
            val comicType = when (item.optString("type").trim().lowercase()) {
                "manhwa" -> ComicType.MANHWA
                "manhua" -> ComicType.WEBTOON
                "manga" -> ComicType.MANGA
                else -> fallbackType ?: ComicType.MANGA
            }
            result.add(
                ComicItem(
                    id = "bk_$slug",
                    title = title,
                    type = comicType,
                    path = "$SITE_BASE/komik/$slug/",
                    coverUrl = item.optString("cover").ifBlank { item.optString("image") }
                        .ifBlank { item.optString("img") },
                    status = "Unknown",
                    genres = emptyList(),
                    synopsis = ""
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("bk_").takeIf { it.isNotBlank() && it != comic.id }
            ?: comic.path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: return@withContext comic
        val url = "$API_BASE/detail/$slug"
        val json = cachedJson("sanka_bacakomik_detail_$slug", url, { ProviderPayload.isSankaObject(it, "detail") }) ?: return@withContext comic
        parseDetail(json, comic)
    }

    internal fun parseDetail(json: JSONObject, comic: ComicItem): ComicItem {
        // Actual shape: top-level "detail" object, not "data".
        val detail = json.optJSONObject("detail") ?: return comic

        val rawStatus = detail.optString("status")
        val resolvedStatus = when {
            rawStatus.contains("Berjalan", ignoreCase = true) ||
                rawStatus.contains("Ongoing", ignoreCase = true) -> "Ongoing"
            rawStatus.contains("Tamat", ignoreCase = true) ||
                rawStatus.contains("Completed", ignoreCase = true) -> "Completed"
            else -> comic.status
        }

        val genresArray = detail.optJSONArray("genres")
        val parsedGenres = ArrayList<String>()
        if (genresArray != null) {
            for (i in 0 until genresArray.length()) {
                val genre = genresArray.optJSONObject(i)
                val name = genre?.optString("title")?.trim()
                    ?.ifBlank { genre.optString("name").trim() }.orEmpty()
                if (name.isNotBlank() && name !in parsedGenres) parsedGenres.add(name)
            }
        }

        // Chapter "slug" is a malformed URL ("https:/bacakomik.cx/<slug>/")
        // and "title" is often empty, so derive both from the last segment.
        val chapterNumRegex = Regex("""-chapter-(\d+(?:\.\d+)?)""")
        val numRegex = Regex("""(\d+(?:\.\d+)?)""")
        val chaptersArray = detail.optJSONArray("chapters")
        val rawChapters = ArrayList<Triple<String, String, Double>>()
        if (chaptersArray != null) {
            val seenSlugs = HashSet<String>()
            for (i in 0 until chaptersArray.length()) {
                val ch = chaptersArray.optJSONObject(i) ?: continue
                val chSlug = ch.optString("slug").trim().trimEnd('/')
                    .substringAfterLast('/')
                if (chSlug.isBlank() || !seenSlugs.add(chSlug)) continue
                val num = (chapterNumRegex.find(chSlug)
                    ?: numRegex.find(ch.optString("title")))
                    ?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
                val rawTitle = ch.optString("title").replace(Regex("\\s+"), " ").trim()
                val chTitle = rawTitle.ifBlank {
                    if (num == Double.MAX_VALUE) chSlug
                    else "Chapter ${formatChapterNumber(num)}"
                }
                rawChapters.add(Triple(chSlug, chTitle, num))
            }
        }
        rawChapters.sortBy { it.third }
        val chapters = rawChapters.mapIndexed { idx, (chSlug, chTitle, _) ->
            ComicChapter(
                number = idx + 1,
                title = chTitle,
                path = "$SITE_BASE/$chSlug/"
            )
        }

        val synopsis = detail.optString("synopsis")
            .ifBlank { detail.optString("description") }
            .replace(Regex("\\s+"), " ").trim()
        val resolvedGenres = parsedGenres.ifEmpty { comic.genres }
        return comic.copy(
            coverUrl = detail.optString("cover").takeIf { it.startsWith("http") }
                ?: detail.optString("image").takeIf { it.startsWith("http") }
                ?: comic.coverUrl,
            status = resolvedStatus,
            genres = resolvedGenres,
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters },
            isAdult = comic.isAdult || comicAdultSignal(resolvedGenres),
            author = detail.optString("author").trim().ifBlank { comic.author }
        )
    }

    private fun formatChapterNumber(num: Double): String =
        if (num % 1.0 == 0.0) num.toLong().toString() else num.toString()

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        // Accept a full bacakomik URL (existing callers) or a bare slug.
        val slug = chapterUrl.trim().trimEnd('/').substringAfterLast('/')
        if (slug.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/chapter/$slug"
        val json = cachedJson("sanka_bacakomik_pages_$slug", url, { ProviderPayload.isSankaArray(it, "images") })
            ?: return@withContext emptyList()
        parseChapterPages(json)
    }

    internal fun parseChapterPages(json: JSONObject): List<String> {
        // Actual shape: top-level "images" array of URL strings.
        val images = json.optJSONArray("images") ?: return emptyList()
        val result = ArrayList<String>()
        for (i in 0 until images.length()) {
            // Check the entry type first: optString() on an object
            // returns its JSON text, never blank, so an ifBlank
            // fallback to "url" could never run.
            val imgUrl = when (val entry = images.opt(i)) {
                is String -> entry.trim()
                is JSONObject -> entry.optString("url").trim()
                else -> ""
            }
            // A dropped entry would make this a partial page list
            // that DownloadManager could certify as complete, so an
            // unusable entry fails the whole list instead.
            if (!imgUrl.startsWith("http")) return emptyList()
            if (imgUrl !in result) result.add(imgUrl)
        }
        return result
    }
}
