package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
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
    private const val THUMB_BASE = "https://t1.nhentai.net"
    private const val IMAGE_BASE = "https://i1.nhentai.net"
    private const val USER_AGENT = "Literate/1.3 (github.com/KanekiCraynet/literate)"

    private fun httpGetJson(url: String): JSONObject? {
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 9000
            c.readTimeout = 14000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", USER_AGENT)
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                JSONObject(conn.inputStream.use { it.readCappedText() })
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

    suspend fun fetchCatalog(page: Int = 1): List<ComicItem> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/galleries?page=${page.coerceAtLeast(1)}"
        val json = cachedJson("nhentai_$url", url) ?: return@withContext emptyList()
        parseList(json.optJSONArray("result"))
    }

    suspend fun searchComics(query: String): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val url = "$API_BASE/search?query=$enc&page=1"
        val json = cachedJson("nhentai_search_$enc", url) ?: return@withContext emptyList()
        parseList(json.optJSONArray("result"))
    }

    private fun parseList(array: JSONArray?): List<ComicItem> {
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
                    coverUrl = if (thumb.startsWith("http")) thumb else "$THUMB_BASE/$thumb",
                    status = "Completed",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = 1
                )
            )
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val id = comic.id.removePrefix("nh_").takeIf { it.isNotBlank() && it != comic.id }
            ?: return@withContext comic
        val url = "$API_BASE/galleries/$id"
        val json = cachedJson("nhentai_detail_$id", url) ?: return@withContext comic

        val tagsArray = json.optJSONArray("tags")
        val parsedGenres = ArrayList<String>()
        parsedGenres.add("18+")
        if (tagsArray != null) {
            for (i in 0 until tagsArray.length()) {
                val tag = tagsArray.optJSONObject(i) ?: continue
                if (tag.optString("type") != "tag") continue
                val name = tag.optString("name").trim()
                if (name.isNotBlank() && name !in parsedGenres) parsedGenres.add(name)
                if (parsedGenres.size >= 9) break
            }
        }

        val coverPath = json.optJSONObject("cover")?.optString("path").orEmpty()
        comic.copy(
            coverUrl = if (coverPath.isNotBlank()) "$THUMB_BASE/$coverPath" else comic.coverUrl,
            genres = parsedGenres,
            chapters = listOf(
                ComicChapter(number = 1, title = "Chapter 1", path = "nh_ch_$id")
            )
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val id = chapterPath.removePrefix("nh_ch_").trim()
        if (id.isBlank()) return@withContext emptyList()
        val url = "$API_BASE/galleries/$id"
        val json = cachedJson("nhentai_detail_$id", url) ?: return@withContext emptyList()
        val pages = json.optJSONArray("pages") ?: return@withContext emptyList()
        val result = ArrayList<String>()
        for (i in 0 until pages.length()) {
            val path = pages.optJSONObject(i)?.optString("path")?.trim().orEmpty()
            if (path.isNotBlank()) result.add("$IMAGE_BASE/$path")
        }
        result
    }
}
