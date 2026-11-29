package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

object ShinigamiApi {
    private const val API_BASE = "https://api.shinigami.io/v1"
    private const val ORIGIN = "https://s1.shinigami.mx"
    val ALLOWED_HOSTS = setOf("api.shinigami.io")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 14000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Origin", ORIGIN)
            c.setRequestProperty("Referer", "$ORIGIN/")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType? = null,
        page: Int = 1,
        query: String = ""
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val sb = StringBuilder("$API_BASE/manga/list?page=${page.coerceAtLeast(1)}&page_size=24&sort=latest")
        if (query.isNotBlank()) {
            sb.append("&q=").append(URLEncoder.encode(query.trim(), "UTF-8"))
        }
        when (typeFilter) {
            ComicType.MANGA -> sb.append("&format=manga")
            ComicType.MANHWA -> sb.append("&format=manhwa")
            ComicType.WEBTOON -> sb.append("&format=manhua")
            null -> {}
        }

        val url = sb.toString()
        val cacheKey = "shinigami_list_$url"
        val json = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseMangaList(json, typeFilter)
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null,
        page: Int = 1
    ): List<ComicItem> = fetchCatalog(typeFilter = typeFilter, page = page, query = query)

    private fun parseMangaList(json: String, fallbackType: ComicType?): List<ComicItem> {
        return try {
            val root = JSONObject(json)
            val data = root.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<ComicItem>(data.length())
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val mangaId = obj.optString("manga_id").takeIf { it.isNotBlank() } ?: continue
                val title = obj.optString("title").trim().takeIf { it.isNotBlank() } ?: continue

                val cover = obj.optString("cover_portrait_url").trim()
                    .ifBlank { obj.optString("cover_image_url").trim() }
                val desc = obj.optString("description").trim()
                    .replace("\\[", "[")
                    .replace("\\]", "]")
                val latestCh = obj.optInt("latest_chapter_number", 0)
                val statusInt = obj.optInt("status", 1)
                val status = when (statusInt) {
                    2 -> "Completed"
                    else -> "Ongoing"
                }

                val tax = obj.optJSONObject("taxonomy")
                val formatName = tax?.optJSONArray("Format")?.optJSONObject(0)?.optString("name").orEmpty()
                val countryId = obj.optString("country_id")
                val comicType = when {
                    formatName.equals("Manhwa", ignoreCase = true) || countryId == "KR" -> ComicType.MANHWA
                    formatName.equals("Manhua", ignoreCase = true) || countryId == "CN" -> ComicType.WEBTOON
                    formatName.equals("Manga", ignoreCase = true) || countryId == "JP" -> ComicType.MANGA
                    else -> fallbackType ?: ComicType.MANHWA
                }

                val genres = ArrayList<String>()
                val genreArr = tax?.optJSONArray("Genre")
                if (genreArr != null) {
                    for (g in 0 until genreArr.length()) {
                        val name = genreArr.optJSONObject(g)?.optString("name")?.trim().orEmpty()
                        if (name.isNotBlank()) genres.add(name)
                    }
                }

                out.add(
                    ComicItem(
                        id = "sg_$mangaId",
                        title = title,
                        type = comicType,
                        path = mangaId,
                        coverUrl = cover,
                        status = status,
                        genres = genres.take(6),
                        synopsis = desc,
                        estimatedChapters = latestCh
                    )
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun fetchMetaById(mangaId: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val cleanId = mangaId.removePrefix("sg_").trim()
        if (cleanId.isBlank() || !isPathSafeToken(cleanId)) return@withContext null
        val detailUrl = "$API_BASE/manga/detail/$cleanId"
        val detailKey = "shinigami_detail_$cleanId"
        val detailJson = LiterateCache.getCachedApiResponse(detailKey, allowExpired = false)
            ?: httpGet(detailUrl)?.also { LiterateCache.putCachedApiResponse(detailKey, it) }
            ?: LiterateCache.getCachedApiResponse(detailKey, allowExpired = true)
            ?: return@withContext null
        try {
            val d = JSONObject(detailJson).optJSONObject("data") ?: return@withContext null
            val title = d.optString("title").trim()
            if (title.isBlank()) return@withContext null
            val cover = d.optString("cover_portrait_url").trim()
                .ifBlank { d.optString("cover_image_url").trim() }
            title to cover
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val mangaId = comic.id.removePrefix("sg_")
        // mangaId is interpolated into API paths: only a safe id token.
        if (!isPathSafeToken(mangaId)) return@withContext comic
        var updatedComic = comic

        if (updatedComic.synopsis.isBlank() || updatedComic.genres.isEmpty()) {
            val detailUrl = "$API_BASE/manga/detail/$mangaId"
            val detailKey = "shinigami_detail_$mangaId"
            val detailJson = LiterateCache.getCachedApiResponse(detailKey, allowExpired = false)
                ?: httpGet(detailUrl)?.also { LiterateCache.putCachedApiResponse(detailKey, it) }
                ?: LiterateCache.getCachedApiResponse(detailKey, allowExpired = true)
            if (!detailJson.isNullOrBlank()) {
                runCatching {
                    val d = JSONObject(detailJson).optJSONObject("data")
                    if (d != null) {
                        val desc = d.optString("description").trim()
                            .replace("\\[", "[")
                            .replace("\\]", "]")
                        if (desc.isNotBlank()) {
                            updatedComic = updatedComic.copy(synopsis = desc)
                        }
                    }
                }
            }
        }

        val allChapters = ArrayList<Pair<Double, ComicChapter>>()
        val seenIds = HashSet<String>()
        var cursor: String? = null
        var page = 1
        for (iter in 0 until 80) {
            val chUrl = buildString {
                append("$API_BASE/chapter/$mangaId/list?page=$page&page_size=100&sort_by=chapter_number&sort_order=asc")
                if (!cursor.isNullOrBlank()) {
                    append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
                }
            }
            val chKey = "shinigami_ch_${mangaId}_${page}_${cursor.orEmpty()}"
            val chJson = LiterateCache.getCachedApiResponse(chKey, allowExpired = false)
                ?: httpGet(chUrl)?.also { LiterateCache.putCachedApiResponse(chKey, it) }
                ?: LiterateCache.getCachedApiResponse(chKey, allowExpired = true)
                ?: break

            val root = try { JSONObject(chJson) } catch (_: Throwable) { break }
            val arr = root.optJSONArray("data") ?: break
            if (arr.length() == 0) break

            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val chId = c.optString("chapter_id").takeIf { it.isNotBlank() } ?: continue
                if (!seenIds.add(chId)) continue
                val chNum = c.optDouble("chapter_number", (allChapters.size + 1).toDouble())
                val chNumLabel = if (chNum % 1.0 == 0.0) chNum.toInt().toString() else chNum.toString()
                val chTitleRaw = c.optString("chapter_title").trim()
                val title = if (chTitleRaw.isNotBlank()) {
                    "Chapter $chNumLabel: $chTitleRaw"
                } else {
                    "Chapter $chNumLabel"
                }
                allChapters.add(
                    chNum to ComicChapter(
                        number = allChapters.size + 1,
                        title = title,
                        path = "sg_ch_$chId"
                    )
                )
            }

            val meta = root.optJSONObject("meta")
            val hasNext = meta?.optBoolean("has_next", false) == true
            if (!hasNext) break
            val nextCursor = meta?.optString("next_cursor")?.takeIf { it.isNotBlank() && it != "null" }
            cursor = nextCursor
            page++
        }

        val sorted = allChapters
            .sortedBy { it.first }
            .mapIndexed { idx, (_, ch) -> ch.copy(number = idx + 1) }

        updatedComic.copy(
            chapters = sorted,
            estimatedChapters = maxOf(updatedComic.estimatedChapters, sorted.size)
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val chId = chapterPath.removePrefix("sg_ch_")
        if (chId.isBlank() || !isPathSafeToken(chId)) return@withContext emptyList()

        val url = "$API_BASE/chapter/detail/$chId"
        val cacheKey = "shinigami_pages_$chId"
        val json = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        try {
            val data = JSONObject(json).optJSONObject("data") ?: return@withContext emptyList()
            val baseUrl = data.optString("base_url").trimEnd('/')
            val chObj = data.optJSONObject("chapter") ?: return@withContext emptyList()
            val path = chObj.optString("path").trim()
            val files = chObj.optJSONArray("data") ?: return@withContext emptyList()
            if (baseUrl.isBlank() || path.isBlank()) return@withContext emptyList()

            val normPath = if (path.startsWith("/")) path else "/$path"
            val normPathEnd = if (normPath.endsWith("/")) normPath else "$normPath/"

            val pages = ArrayList<String>(files.length())
            for (i in 0 until files.length()) {
                val file = files.optString(i).trim()
                if (file.isNotBlank()) {
                    pages.add("$baseUrl$normPathEnd$file")
                }
            }
            pages
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
