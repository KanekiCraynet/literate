package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * KomikIndo via the Sanka Vollerei REST API (JSON), replacing direct HTML
 * scraping of komikindo.ch. Only the endpoints the app needs are used:
 * latest, type, search, detail, chapter. Requests go straight from the
 * user's device, so Sanka's per-IP rate limit (45/min) applies per user;
 * responses are cached locally to stay well under it.
 */
object KomikIndoApi {
    private const val API_BASE = "https://www.sankavollerei.web.id/comic/komikindo"
    private const val SITE_BASE = "https://komikindo.ch"

    // Chapter paths stay komikindo.ch URLs so existing routing in
    // KeiyoushiComicApi keeps recognising them; the slug is extracted
    // from the URL before calling Sanka.
    val ALLOWED_HOSTS = setOf("komikindo.ch", "www.komikindo.ch", "komikindo.sh")

    private fun httpGetJson(url: String): JSONObject? {
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("Accept", "application/json")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val json = JSONObject(text)
                if (json.optBoolean("success")) json else null
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun cachedJson(cacheKey: String, url: String): JSONObject? {
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let {
            runCatching { return JSONObject(it) }
        }
        val fresh = httpGetJson(url)
        if (fresh != null) {
            LiterateCache.putCachedApiResponse(cacheKey, fresh.toString())
            return fresh
        }
        return LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType?,
        page: Int = 1,
        genre: String = "Semua",
        status: String = "Semua"
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val url = when (typeFilter) {
            ComicType.MANGA -> "$API_BASE/type/Manga/$safePage"
            ComicType.MANHWA -> "$API_BASE/type/Manhwa/$safePage"
            ComicType.WEBTOON -> "$API_BASE/type/Manhua/$safePage"
            null -> "$API_BASE/latest/$safePage"
        }
        val json = cachedJson("sanka_komikindo_$url", url) ?: return@withContext emptyList()
        parseList(json, typeFilter, status, genre)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val url = "$API_BASE/search/$enc/1"
        val json = cachedJson("sanka_komikindo_search_$enc", url) ?: return@withContext emptyList()
        val parsed = parseList(json, typeFilter)
        if (typeFilter == null) parsed else parsed.filter { it.type == typeFilter }
    }

    private fun parseList(
        json: JSONObject,
        fallbackType: ComicType?,
        statusHint: String = "Semua",
        genreHint: String = "Semua"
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
                    id = "ki_$slug",
                    title = title,
                    type = comicType,
                    path = "$SITE_BASE/komik/$slug/",
                    coverUrl = item.optString("image").ifBlank { item.optString("img") },
                    status = when (statusHint) {
                        "Tamat", "Completed" -> "Completed"
                        else -> "Ongoing"
                    },
                    genres = if (genreHint != "Semua" && genreHint.isNotBlank()) {
                        listOf(genreHint)
                    } else {
                        emptyList()
                    },
                    synopsis = ""
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ki_").takeIf { it.isNotBlank() && it != comic.id }
            ?: comic.path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: return@withContext comic
        val url = "$API_BASE/detail/$slug"
        val json = cachedJson("sanka_komikindo_detail_$slug", url) ?: return@withContext comic
        val data = json.optJSONObject("data") ?: return@withContext comic

        val detail = data.optJSONObject("detail")
        val rawStatus = detail?.optString("status").orEmpty()
        val resolvedStatus = when {
            rawStatus.contains("Berjalan", ignoreCase = true) ||
                rawStatus.contains("Ongoing", ignoreCase = true) -> "Ongoing"
            rawStatus.contains("Tamat", ignoreCase = true) ||
                rawStatus.contains("Completed", ignoreCase = true) -> "Completed"
            else -> comic.status
        }

        val genresArray = data.optJSONArray("genres")
        val parsedGenres = ArrayList<String>()
        if (genresArray != null) {
            for (i in 0 until genresArray.length()) {
                val name = genresArray.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                if (name.isNotBlank() && name !in parsedGenres) parsedGenres.add(name)
            }
        }

        val numRegex = Regex("""(\d+(?:\.\d+)?)""")
        val chaptersArray = data.optJSONArray("chapters")
        val rawChapters = ArrayList<Triple<String, String, Double>>()
        if (chaptersArray != null) {
            val seenSlugs = HashSet<String>()
            for (i in 0 until chaptersArray.length()) {
                val ch = chaptersArray.optJSONObject(i) ?: continue
                val chSlug = ch.optString("slug").trim()
                if (chSlug.isBlank() || !seenSlugs.add(chSlug)) continue
                val chTitle = ch.optString("title").replace(Regex("\\s+"), " ").trim()
                val num = (numRegex.find(chTitle) ?: numRegex.find(chSlug.substringAfterLast("-chapter-")))
                    ?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.MAX_VALUE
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

        comic.copy(
            coverUrl = data.optString("image").takeIf { it.startsWith("http") } ?: comic.coverUrl,
            status = resolvedStatus,
            genres = parsedGenres.ifEmpty { comic.genres },
            synopsis = data.optString("description").replace(Regex("\\s+"), " ").trim(),
            chapters = chapters.ifEmpty { comic.chapters }
        )
    }

    suspend fun fetchChapterPages(chapterUrl: String): List<String> = withContext(Dispatchers.IO) {
        // Accept a full komikindo URL (existing callers) or a bare slug.
        val slug = chapterUrl.trim().trimEnd('/').substringAfterLast('/')
        if (slug.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/chapter/$slug"
        val json = cachedJson("sanka_komikindo_pages_$slug", url)
            ?: return@withContext emptyList()
        val images = json.optJSONObject("data")?.optJSONArray("images")
            ?: return@withContext emptyList()
        val result = ArrayList<String>()
        for (i in 0 until images.length()) {
            val imgUrl = images.optJSONObject(i)?.optString("url")?.trim().orEmpty()
            if (imgUrl.startsWith("http") && imgUrl !in result) result.add(imgUrl)
        }
        result
    }
}
