package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * MangaDex API v5 client for searching manga, fetching Indonesian + English
 * chapter feeds, and resolving At-Home chapter page image URLs.
 */
object MangaDexApi {
    private const val API_BASE = "https://api.mangadex.org"
    private const val USER_AGENT = "LITERATE-Android/1.0"

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 9000
            readTimeout = 14000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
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

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null,
        page: Int = 1
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val limit = 20
        val offset = ((page - 1).coerceAtLeast(0)) * limit
        val sb = StringBuilder("$API_BASE/manga?limit=$limit&offset=$offset&includes[]=cover_art&availableTranslatedLanguage[]=id&contentRating[]=safe&contentRating[]=suggestive")
        if (query.isNotBlank()) {
            sb.append("&title=").append(URLEncoder.encode(query.trim(), "UTF-8"))
            sb.append("&order[relevance]=desc")
        } else {
            sb.append("&order[followedCount]=desc")
        }
        when (typeFilter) {
            ComicType.MANGA -> sb.append("&originalLanguage[]=ja")
            ComicType.MANHWA -> sb.append("&originalLanguage[]=ko")
            ComicType.WEBTOON -> sb.append("&originalLanguage[]=zh&originalLanguage[]=zh-hk")
            null -> {}
        }

        val url = sb.toString()
        val cacheKey = "mangadex_search_$url"
        val json = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet(url)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext emptyList()

        parseMangaList(json)
    }

    private fun parseMangaList(json: String): List<ComicItem> {
        return try {
            val root = JSONObject(json)
            val data = root.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<ComicItem>(data.length())
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue

                val titleObj = attrs.optJSONObject("title")
                val title = pickLocalizedText(titleObj, listOf("en", "ja-ro", "id", "ja"))
                    ?: continue

                val descObj = attrs.optJSONObject("description")
                val synopsis = pickLocalizedText(descObj, listOf("id", "en")) ?: ""

                val origLang = attrs.optString("originalLanguage")
                val comicType = when (origLang) {
                    "ko" -> ComicType.MANHWA
                    "zh", "zh-hk" -> ComicType.WEBTOON
                    else -> ComicType.MANGA
                }

                val status = when (attrs.optString("status")) {
                    "completed" -> "Tamat"
                    "ongoing" -> "Ongoing"
                    "hiatus" -> "Hiatus"
                    else -> "Tersedia"
                }

                val genres = ArrayList<String>()
                val tags = attrs.optJSONArray("tags")
                if (tags != null) {
                    for (t in 0 until tags.length()) {
                        val tagName = tags.optJSONObject(t)
                            ?.optJSONObject("attributes")
                            ?.optJSONObject("name")
                            ?.optString("en")
                        if (!tagName.isNullOrBlank()) genres.add(tagName)
                    }
                }

                var coverFile = ""
                val rels = item.optJSONArray("relationships")
                if (rels != null) {
                    for (r in 0 until rels.length()) {
                        val rel = rels.optJSONObject(r) ?: continue
                        if (rel.optString("type") == "cover_art") {
                            coverFile = rel.optJSONObject("attributes")?.optString("fileName").orEmpty()
                            if (coverFile.isNotBlank()) break
                        }
                    }
                }
                val coverUrl = if (coverFile.isNotBlank()) {
                    "https://uploads.mangadex.org/covers/$id/$coverFile.512.jpg"
                } else ""

                val lastCh = attrs.optString("lastChapter").toDoubleOrNull()?.toInt() ?: 0

                out.add(
                    ComicItem(
                        id = "md_$id",
                        title = title,
                        type = comicType,
                        path = id,
                        coverUrl = coverUrl,
                        status = status,
                        genres = genres.take(6),
                        synopsis = synopsis,
                        estimatedChapters = lastCh
                    )
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        val mangaId = comic.id.removePrefix("md_")
        val allChapters = LinkedHashMap<String, Triple<Double, String, String>>() // key -> (num, title, path)

        var offset = 0
        val limit = 500
        for (page in 0 until 4) {
            val feedUrl = "$API_BASE/manga/$mangaId/feed?limit=$limit&offset=$offset" +
                "&translatedLanguage[]=id" +
                "&order[chapter]=asc&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica"
            val cacheKey = "mangadex_feed_${mangaId}_$offset"
            val json = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
                ?: httpGet(feedUrl)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
                ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
                ?: break

            val root = try { JSONObject(json) } catch (_: Throwable) { break }
            val data = root.optJSONArray("data") ?: break
            if (data.length() == 0) break

            for (i in 0 until data.length()) {
                val ch = data.optJSONObject(i) ?: continue
                val chId = ch.optString("id").takeIf { it.isNotBlank() } ?: continue
                val attrs = ch.optJSONObject("attributes") ?: continue
                val pagesCount = attrs.optInt("pages", 0)
                if (pagesCount <= 0) continue

                val lang = attrs.optString("translatedLanguage", "en")
                val chNumStr = attrs.optString("chapter").takeIf { it.isNotBlank() && it != "null" } ?: "0"
                val chNum = chNumStr.toDoubleOrNull() ?: 0.0
                val chTitleRaw = attrs.optString("title").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                val displayTitle = if (chTitleRaw.isNotBlank()) {
                    "Chapter $chNumStr: $chTitleRaw"
                } else {
                    "Chapter $chNumStr"
                }
                val chPath = if (lang == "id") "md_ch_id_$chId" else "md_ch_en_$chId"

                val existing = allChapters[chNumStr]
                // Prefer Indonesian ('id') over English ('en') for the same chapter number
                if (existing == null || (lang == "id" && existing.third.startsWith("md_ch_en_"))) {
                    allChapters[chNumStr] = Triple(chNum, displayTitle, chPath)
                }
            }

            val total = root.optInt("total", 0)
            offset += limit
            if (offset >= total) break
        }

        val sorted = allChapters.values
            .sortedBy { it.first }
            .mapIndexed { idx, (_, title, path) ->
                ComicChapter(number = idx + 1, title = title, path = path)
            }

        comic.copy(
            chapters = sorted,
            estimatedChapters = maxOf(comic.estimatedChapters, sorted.size)
        )
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val chId = chapterPath
            .removePrefix("md_ch_id_")
            .removePrefix("md_ch_en_")
            .removePrefix("md_ch_")
        if (chId.isBlank()) return@withContext emptyList()

        val url = "$API_BASE/at-home/server/$chId"
        val json = httpGet(url) ?: return@withContext emptyList()
        try {
            val root = JSONObject(json)
            val baseUrl = root.optString("baseUrl").trimEnd('/')
            val chapter = root.optJSONObject("chapter") ?: return@withContext emptyList()
            val hash = chapter.optString("hash")
            val data = chapter.optJSONArray("data") ?: return@withContext emptyList()
            if (baseUrl.isBlank() || hash.isBlank()) return@withContext emptyList()

            val pages = ArrayList<String>(data.length())
            for (i in 0 until data.length()) {
                val file = data.optString(i)
                if (file.isNotBlank()) {
                    pages.add("$baseUrl/data/$hash/$file")
                }
            }
            pages
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun pickLocalizedText(obj: JSONObject?, langs: List<String>): String? {
        if (obj == null) return null
        for (l in langs) {
            val v = obj.optString(l).trim()
            if (v.isNotBlank() && v != "null") return v
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k).trim()
            if (v.isNotBlank() && v != "null") return v
        }
        return null
    }
}
