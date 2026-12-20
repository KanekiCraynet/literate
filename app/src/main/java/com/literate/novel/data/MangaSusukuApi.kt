package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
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

    private fun httpGetJson(url: String): JSONObject? {
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("Accept", "application/json")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                val json = JSONObject(conn.inputStream.use { it.readCappedText() })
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

    private fun slugify(title: String): String = title.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')

    suspend fun fetchCatalog(page: Int = 1): List<ComicItem> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/latest/${page.coerceAtLeast(1)}"
        val json = cachedJson("sanka_mangasusuku_$url", url) ?: return@withContext emptyList()
        parseList(json.optJSONArray("mangaList"))
    }

    suspend fun searchComics(query: String): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val url = "$API_BASE/search/$enc/1"
        val json = cachedJson("sanka_mangasusuku_search_$enc", url) ?: return@withContext emptyList()
        parseList(json.optJSONArray("results"))
    }

    private fun parseList(array: JSONArray?): List<ComicItem> {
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
                    status = "Ongoing",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = chapterNum
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val slug = comic.id.removePrefix("ms_").takeIf { it.isNotBlank() && it != comic.id }
            ?: return@withContext comic
        val url = "$API_BASE/detail/$slug"
        val json = cachedJson("sanka_mangasusuku_detail_$slug", url) ?: return@withContext comic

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

        comic.copy(
            coverUrl = json.optString("image").takeIf { it.startsWith("http") } ?: comic.coverUrl,
            genres = parsedGenres,
            synopsis = json.optString("synopsis").replace(Regex("\\s+"), " ").trim(),
            chapters = chapters.ifEmpty { comic.chapters }
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val slug = chapterPath.removePrefix("ms_ch_").trim().trim('/')
        if (slug.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/chapter/$slug"
        val json = cachedJson("sanka_mangasusuku_pages_$slug", url)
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
