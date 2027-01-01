package com.literate.novel.data

import com.literate.novel.core.network.FetchResult
import com.literate.novel.core.network.ResilientHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * MangaSusuku (18+) via the Sanka Vollerei REST API. Only the endpoints
 * the app needs: latest, search, detail, chapter. Sanka's list items
 * carry no slug, so the slug is derived from the title (verified against
 * the detail endpoint). Requests go from the user's device; responses
 * are cached locally under Sanka's per-IP rate limit.
 */
object MangaSusukuApi {
    private const val API_BASE = "https://www.sankavollerei.web.id/comic/mangasusuku"
    val ALLOWED_HOSTS = setOf("mangasusuku.com", "www.mangasusuku.com")

    @Volatile
    var lastDetailError: String? = null
        private set

    private val apiHosts = setOf("www.sankavollerei.web.id")
    private val siteHosts = setOf("mangasusuku.com", "www.mangasusuku.com")

    private fun fetchJson(url: String): Pair<JSONObject?, FetchResult> {
        val result = ResilientHttp.getText(url, apiHosts)
        val body = result.body ?: return null to result
        val json = runCatching { JSONObject(body) }.getOrNull()
        return if (json != null && json.optBoolean("success")) json to result
        else null to result.copy(body = null, failure = com.literate.novel.core.network.FetchFailure.HTTP,
            httpCode = if (result.httpCode in 200..299) 500 else result.httpCode)
    }

    private fun httpGetJson(url: String): JSONObject? = fetchJson(url).first

    /**
     * Sanka list items carry no slug; the title-derived slug is wrong
     * whenever the site slug differs (e.g. "Agensi Perselingkuhan" is
     * affair-agency). The site redirects /komik/<derived>/ to the real
     * slug, so resolve it there and retry detail with the real slug.
     */
    internal fun slugFromFinalUrl(finalUrl: String): String? {
        val path = runCatching { java.net.URL(finalUrl).path }.getOrNull() ?: return null
        val parts = path.trim('/').split('/').filter { it.isNotBlank() }
        return if (parts.size >= 2 && parts[0] == "komik") parts[1] else null
    }

    private fun resolveRealSlug(derivedSlug: String): String? {
        val result = ResilientHttp.getText(
            "https://mangasusuku.com/komik/$derivedSlug/", siteHosts
        )
        return slugFromFinalUrl(result.finalUrl)?.takeIf { it != derivedSlug }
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

    private fun slugify(title: String): String = title.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')

    suspend fun fetchCatalog(page: Int = 1): List<ComicItem> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/latest/${page.coerceAtLeast(1)}"
        val json = cachedJson("sanka_mangasusuku_$url", url, { ProviderPayload.isSankaArray(it, "mangaList") }) ?: return@withContext emptyList()
        parseList(json.optJSONArray("mangaList"))
    }

    suspend fun searchComics(query: String): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val url = "$API_BASE/search/$enc/1"
        val json = cachedJson("sanka_mangasusuku_search_$enc", url, { ProviderPayload.isSankaArray(it, "results") }) ?: return@withContext emptyList()
        parseList(json.optJSONArray("results"))
    }

    internal fun parseList(array: JSONArray?): List<ComicItem> {
        if (array == null) return emptyList()
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val title = ComicRepository.cleanComicTitle(item.optString("title"))
            if (title.isBlank()) continue
            val slug = slugify(title)
            if (slug.isBlank() || !seen.add(slug)) continue
            val chapterNum = Regex("""(\d+)""").find(item.optString("chapter"))
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            result.add(
                ComicItem(
                    id = "ms_$slug",
                    title = title,
                    type = ComicType.MANGA,
                    path = "https://mangasusuku.com/manga/$slug/",
                    coverUrl = item.optString("image"),
                    status = "Unknown",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = chapterNum,
                    isAdult = true
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ms_").takeIf { it.isNotBlank() && it != comic.id }
            ?: return@withContext comic
        var url = "$API_BASE/detail/$slug"
        var json = cachedJson("sanka_mangasusuku_detail_$slug", url, { ProviderPayload.isSankaArray(it, "chapters") })
        if (json == null) {
            val realSlug = resolveRealSlug(slug)
            if (realSlug != null) {
                url = "$API_BASE/detail/$realSlug"
                json = cachedJson("sanka_mangasusuku_detail_$realSlug", url, { ProviderPayload.isSankaArray(it, "chapters") })
            }
        }
        if (json == null) {
            val (_, failure) = fetchJson(url)
            lastDetailError = failure.describe("MangaSusuku")
            return@withContext comic
        }
        // Identity: detail title or alternative titles must be this work.
        val detailTitle = json.optString("title")
        val altTitles = json.optString("alternativeTitle")
            .split("/").map { it.trim() }.filter { it.isNotBlank() }
        // Trusted aliases come only from the requested comic. The
        // returned detail's own alternative titles are candidates to
        // check, never trusted aliases, or any wrong detail could
        // match itself.
        val trusted = listOf(comic.title) +
            SearchAliasHelper.getCuratedAliases(comic.title)
        val returnedTitles = listOf(detailTitle) + altTitles
        val identityOk = returnedTitles.any { returned ->
            ComicRepository.pickChapterSourceMatch(
                comic.title, trusted, listOf(comic.copy(title = returned))
            ) != null
        }
        if (!identityOk) {
            lastDetailError = "Detail MangaSusuku tidak cocok dengan judul ini."
            return@withContext comic
        }
        lastDetailError = null

        val genresArray = json.optJSONArray("genres")
        val parsedGenres = ArrayList<String>()
        parsedGenres.add("18+")
        if (genresArray != null) {
            for (i in 0 until genresArray.length()) {
                val name = genresArray.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                if (name.isNotBlank() && name !in parsedGenres) parsedGenres.add(name)
            }
        }

        val numRegex = Regex("""(\d+(?:\.\d+)?)""")
        val chaptersArray = json.optJSONArray("chapters")
        val rawChapters = ArrayList<Triple<String, String, Double>>()
        if (chaptersArray != null) {
            val seenSlugs = HashSet<String>()
            for (i in 0 until chaptersArray.length()) {
                val ch = chaptersArray.optJSONObject(i) ?: continue
                val chSlug = ch.optString("slug").trim().trim('/')
                if (chSlug.isBlank() || !seenSlugs.add(chSlug)) continue
                val chTitle = ch.optString("title").replace(Regex("\\s+"), " ").trim()
                val num = numRegex.find(chTitle)?.groupValues?.get(1)?.toDoubleOrNull()
                    ?: Double.MAX_VALUE
                rawChapters.add(Triple(chSlug, chTitle, num))
            }
        }
        rawChapters.sortBy { it.third }
        val chapters = rawChapters.mapIndexed { idx, (chSlug, chTitle, _) ->
            ComicChapter(number = idx + 1, title = chTitle, path = "ms_ch_$chSlug")
        }

        val rawStatus = json.optString("status").trim()
            .ifBlank { json.optJSONObject("detail")?.optString("status")?.trim().orEmpty() }
        val resolvedStatus = when {
            rawStatus.contains("Tamat", true) ||
                rawStatus.contains("Completed", true) ||
                rawStatus.contains("Complete", true) -> "Completed"
            rawStatus.contains("Berjalan", true) ||
                rawStatus.contains("Ongoing", true) -> "Ongoing"
            else -> comic.status
        }
        // parsedGenres always carries "18+"; only replace the
        // known genres when the detail stated real ones.
        val resolvedGenres =
            if (parsedGenres.size > 1 || comic.genres.isEmpty()) parsedGenres
            else comic.genres
        comic.copy(
            coverUrl = json.optString("image").takeIf { it.startsWith("http") } ?: comic.coverUrl,
            status = resolvedStatus,
            genres = resolvedGenres,
            synopsis = json.optString("synopsis").replace(Regex("\\s+"), " ").trim()
                .ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters },
            isAdult = true,
            author = json.optString("author").trim().ifBlank { comic.author }
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val slug = chapterPath.removePrefix("ms_ch_").trim().trim('/')
        if (slug.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/chapter/$slug"
        val json = cachedJson("sanka_mangasusuku_pages_$slug", url, { ProviderPayload.isSankaArray(it, "images") })
            ?: return@withContext emptyList()
        val images = json.optJSONArray("images") ?: return@withContext emptyList()
        val result = ArrayList<String>()
        for (i in 0 until images.length()) {
            val imgUrl = images.optString(i).trim()
            if (imgUrl.startsWith("http") && imgUrl !in result) result.add(imgUrl)
        }
        result
    }
}
