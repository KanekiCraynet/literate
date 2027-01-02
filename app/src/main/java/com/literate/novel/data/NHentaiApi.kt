package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * nhentai.net (18+) via its official REST API v2
 * (https://nhentai.net/api/v2/docs). The old /api endpoints are retired
 * and answer "Use new API". Read endpoints work without an API key;
 * a descriptive User-Agent is sent as the docs request. Only the
 * endpoints the app needs: galleries, search, gallery detail.
 * A gallery is a single chapter whose pages come from the detail call.
 */
object NHentaiApi {
    private const val API_BASE = "https://nhentai.net/api/v2"
    // CDN shards verified live 21 Dec 2026: i1-i4 / t1-t4 answer,
    // i5/t5 do not resolve. Spreading pages and covers across shards
    // avoids the per-host connection queue that made reader pages load
    // one slow lane at a time.
    internal val IMAGE_HOSTS = listOf("i1", "i2", "i3", "i4")
    internal val THUMB_HOSTS = listOf("t1", "t2", "t3", "t4")
    private val apiHosts = setOf("nhentai.net")

    internal fun imageUrl(path: String, index: Int): String =
        "https://${IMAGE_HOSTS[Math.floorMod(index, IMAGE_HOSTS.size)]}.nhentai.net/${path.trimStart('/')}"

    internal fun thumbUrl(path: String, seed: String): String =
        "https://${THUMB_HOSTS[Math.floorMod(seed.hashCode(), THUMB_HOSTS.size)]}.nhentai.net/${path.trimStart('/')}"

    // ResilientHttp: system DNS first, DoH fallback when the ISP blocks
    // nhentai.net resolution, bounded retry on transient failures.
    // The old SafeHttps path had neither, so a blocked/slow resolver
    // stalled detail for the full 9s+14s timeouts with no fallback.
    private fun httpGetJson(url: String): JSONObject? {
        val result = ResilientHttp.getText(url, apiHosts)
        val body = result.body ?: return null
        return runCatching { JSONObject(body) }.getOrNull()
    }

    /**
     * Validated cache: only payloads passing [validate] are written
     * or served. Any JSONObject used to be cached for 24h, including
     * error bodies and partial gallery details.
     */
    private fun cachedJson(
        cacheKey: String,
        url: String,
        validate: (String) -> Boolean
    ): JSONObject? {
        val raw = LiterateCache.cachedApiResponse(cacheKey, validate) {
            httpGetJson(url)?.toString()
        } ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    /**
     * A gallery detail is complete only when it is the requested
     * gallery and its page list is whole: every page carries a path
     * and, when the API states num_pages, the list matches it. A
     * partial list used to be returned (and cached) as the complete
     * chapter, so the reader/download certified missing pages as
     * finished. Partial now fails validation: not cached, not
     * served, next open retries the network.
     */
    internal fun isCompleteGalleryDetail(raw: String, expectedId: String): Boolean {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (json.optString("id").trim() != expectedId) return false
        val pages = json.optJSONArray("pages") ?: return false
        if (pages.length() == 0) return false
        val numPages = json.optInt("num_pages", 0)
        if (numPages > 0 && pages.length() != numPages) return false
        for (i in 0 until pages.length()) {
            val path = pages.optJSONObject(i)?.optString("path")?.trim().orEmpty()
            if (path.isBlank()) return false
        }
        return true
    }

    suspend fun fetchCatalog(
        page: Int = 1,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/galleries?page=${page.coerceAtLeast(1)}"
        val json = cachedJson("nhentai_$url", url) { ProviderPayload.isJsonArrayField(it, "result") } ?: return@withContext providerFailure("NHentai", failOnError)
        parseList(json.optJSONArray("result"))
    }

    suspend fun searchComics(
        query: String,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$API_BASE/search?query=$enc&page=1"
        val json = cachedJson("nhentai_search_$enc", url) { ProviderPayload.isJsonArrayField(it, "result") } ?: return@withContext providerFailure("NHentai", failOnError)
        parseList(json.optJSONArray("result"))
    }

    internal fun parseList(array: JSONArray?): List<ComicItem> {
        if (array == null) return emptyList()
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isBlank() || !seen.add(id)) continue
            val title = ComicRepository.cleanComicTitle(
                item.optString("english_title").ifBlank { item.optString("japanese_title") }
            )
            if (title.isBlank()) continue
            val thumb = item.optString("thumbnail").trim()
            result.add(
                ComicItem(
                    id = "nh_$id",
                    title = title,
                    type = ComicType.MANGA,
                    path = "https://nhentai.net/g/$id/",
                    coverUrl = if (thumb.startsWith("http")) thumb else thumbUrl(thumb, id),
                    status = "Completed",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = 1,
                    isAdult = true
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val id = comic.id.removePrefix("nh_").takeIf { it.isNotBlank() && it != comic.id }
            ?: return@withContext comic
        val url = "$API_BASE/galleries/$id"
        val json = cachedJson("nhentai_detail_$id", url) { isCompleteGalleryDetail(it, id) } ?: return@withContext comic

        val tagsArray = json.optJSONArray("tags")
        val parsedGenres = ArrayList<String>()
        parsedGenres.add("18+")
        val artists = ArrayList<String>()
        if (tagsArray != null) {
            for (i in 0 until tagsArray.length()) {
                val tag = tagsArray.optJSONObject(i) ?: continue
                val name = tag.optString("name").trim()
                if (name.isBlank()) continue
                when (tag.optString("type")) {
                    "artist" -> if (name !in artists) artists.add(name)
                    "tag" -> if (name !in parsedGenres && parsedGenres.size < 9) {
                        parsedGenres.add(name)
                    }
                }
            }
        }

        val coverPath = json.optJSONObject("cover")?.optString("path").orEmpty()
        comic.copy(
            coverUrl = if (coverPath.isNotBlank()) thumbUrl(coverPath, id) else comic.coverUrl,
            genres = if (parsedGenres.size > 1 || comic.genres.isEmpty()) {
                parsedGenres
            } else comic.genres,
            isAdult = true,
            author = artists.joinToString(", ").ifBlank { comic.author },
            chapters = listOf(
                ComicChapter(number = 1, title = "Chapter 1", path = "nh_ch_$id")
            )
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val id = chapterPath.removePrefix("nh_ch_").trim()
        if (id.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/galleries/$id"
        val json = cachedJson("nhentai_detail_$id", url) { isCompleteGalleryDetail(it, id) } ?: return@withContext emptyList()
        val pages = json.optJSONArray("pages") ?: return@withContext emptyList()
        val result = ArrayList<String>()
        for (i in 0 until pages.length()) {
            val path = pages.optJSONObject(i)?.optString("path")?.trim().orEmpty()
            if (path.isNotBlank()) result.add(imageUrl(path, i))
        }
        result
    }
}
