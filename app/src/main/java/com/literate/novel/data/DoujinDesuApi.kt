package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * doujin.desu.xxx (18+, Indonesian doujinshi/manga/manhwa) via
 * the site's own JSON API under /api. Responses arrive as
 * {"_enc_resp_": hex} XOR-obfuscated with an hourly rotating
 * key derived in the web bundle; [decryptResponse] mirrors the
 * bundle's decoder (salt + hour bucket -> LCG keystream seed,
 * chained XOR). Verified live 1 Jan 2027: catalog, search,
 * detail, and chapter content_urls (signed CDN page URLs).
 */
object DoujinDesuApi {
    private const val API_BASE = "https://doujin.desu.xxx/api"
    val ALLOWED_HOSTS = setOf("doujin.desu.xxx")
    private const val SALT =
        "doujindesu-scrapers-cannot-read-this-super-secret-salt-2026-v2"
    // Public client identifier shipped in the web bundle; the
    // API answers 403 without it.
    private const val APP_SECRET = "dfdf72051dbfdc7d76889ebd31324e74"
    private val headers = mapOf(
        "X-App-Secret" to APP_SECRET,
        "x-app-secret" to APP_SECRET,
        "x-device-id" to "dev_literate",
        "Accept" to "application/json",
        "Referer" to "https://doujin.desu.xxx/"
    )

    /** JSON null reads as the text "null" via optString; treat
     * it as missing so ifBlank fallbacks and detail merges work. */
    private fun JSONObject.stringOrEmpty(key: String): String =
        if (isNull(key)) "" else optString(key)

    internal fun hourlyKey(hourBucket: Long): String {
        val seedText = SALT + "_" + hourBucket
        var hash = 0
        for (ch in seedText) hash = (hash shl 5) - hash + ch.code
        var state = (kotlin.math.abs(hash.toLong())).takeIf { it != 0L }
            ?: 123456789L
        val out = StringBuilder(32)
        repeat(32) {
            state = (state * 1664525L + 1013904223L) % 4294967296L
            out.append((33 + (state % 93)).toInt().toChar())
        }
        return out.toString()
    }

    /** Mirror of the bundle decoder; null when undecodable. */
    internal fun decryptResponse(hex: String, nowMs: Long): String? {
        val bucket = nowMs / 3600000L
        for (candidate in listOf(bucket, bucket - 1, bucket + 1)) {
            val key = hourlyKey(candidate)
            val decoded = runCatching {
                val bytes = ByteArray(hex.length / 2)
                var chain = 42
                for (i in bytes.indices) {
                    val cipher = hex.substring(i * 2, i * 2 + 2).toInt(16)
                    val plain = cipher xor key[i % key.length].code xor
                        ((i * 13) and 0xFF) xor chain
                    bytes[i] = (plain and 0xFF).toByte()
                    chain = (chain + cipher) % 256
                }
                URLDecoder.decode(String(bytes, Charsets.ISO_8859_1), "UTF-8")
            }.getOrNull() ?: continue
            if (decoded.startsWith("[") || decoded.startsWith("{")) {
                return decoded
            }
        }
        return null
    }

    private fun httpGetDecoded(url: String): String? {
        val body = ResilientHttp.getText(url, ALLOWED_HOSTS, headers).body
            ?: return null
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return trimmed
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return null
        val enc = json.stringOrEmpty("_enc_resp_")
        if (enc.isBlank()) return trimmed
        return decryptResponse(enc, System.currentTimeMillis())
    }

    private fun cachedArray(cacheKey: String, url: String): JSONArray? {
        val raw = LiterateCache.cachedApiResponse(cacheKey, { text ->
            runCatching { JSONArray(text) }.isSuccess
        }) { httpGetDecoded(url) } ?: return null
        return runCatching { JSONArray(raw) }.getOrNull()
    }

    private fun cachedObject(cacheKey: String, url: String): JSONObject? {
        val raw = LiterateCache.cachedApiResponse(cacheKey, { text ->
            runCatching { JSONObject(text) }.isSuccess &&
                !JSONObject(text).has("_enc_resp_")
        }) { httpGetDecoded(url) } ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun typeParam(typeFilter: ComicType?): String? = when (typeFilter) {
        ComicType.MANGA -> "doujinshi,manga"
        ComicType.MANHWA, ComicType.WEBTOON -> "manhwa"
        null -> null
    }

    suspend fun fetchCatalog(
        typeFilter: ComicType? = null,
        page: Int = 1
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val limit = 24
        val offset = (page.coerceAtLeast(1) - 1) * limit
        val type = typeParam(typeFilter)?.let { "&type=$it" }.orEmpty()
        val url = "$API_BASE/manga?limit=$limit&offset=$offset" +
            "&sort=latest_chapter$type"
        parseList(cachedArray("doujindesu_catalog_$url", url))
    }

    suspend fun searchComics(
        query: String,
        typeFilter: ComicType? = null
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8")
        val type = typeParam(typeFilter)?.let { "&type=$it" }.orEmpty()
        val url = "$API_BASE/manga?limit=24&search=$enc$type"
        filterByType(
            parseList(cachedArray("doujindesu_search_$url", url)),
            typeFilter
        )
    }

    /**
     * The API type parameter is a hint, not a guarantee:
     * re-check parsed rows so a Manga-filtered catalog/search
     * never surfaces manhwa rows. Null filter keeps all.
     */
    internal fun filterByType(
        rows: List<ComicItem>,
        typeFilter: ComicType?
    ): List<ComicItem> = if (typeFilter == null) rows
        else rows.filter { it.type == typeFilter }

    internal fun parseGenres(item: JSONObject): List<String> {
        val genres = ArrayList<String>()
        genres.add("18+")
        val arr = item.optJSONArray("manga_genres")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)
                    ?.optJSONObject("genres")
                    ?.stringOrEmpty("name")?.trim().orEmpty()
                if (name.isNotBlank() && name !in genres && genres.size < 12) {
                    genres.add(name)
                }
            }
        }
        return genres
    }

    internal fun parseChapters(item: JSONObject): List<ComicChapter> {
        val arr = item.optJSONArray("chapters") ?: return emptyList()
        val rows = ArrayList<Pair<Double, ComicChapter>>()
        for (i in 0 until arr.length()) {
            val ch = arr.optJSONObject(i) ?: continue
            val id = ch.stringOrEmpty("id").trim()
            if (id.isBlank()) continue
            val number = ch.optDouble("chapter_number", 0.0)
            val label = if (number == number.toInt().toDouble()) {
                number.toInt().toString()
            } else {
                number.toString().trimEnd('0').trimEnd('.')
            }
            rows.add(
                number to ComicChapter(
                    number = number.toInt(),
                    title = ch.stringOrEmpty("title").trim()
                        .ifBlank { "Chapter $label" },
                    path = "dd_ch_$id"
                )
            )
        }
        return orderChapters(rows)
    }

    internal fun orderChapters(
        rows: List<Pair<Double, ComicChapter>>
    ): List<ComicChapter> {
        val sorted = rows.sortedBy { it.first }
        // Decimal/missing numbers truncate to duplicate Int
        // identities (1 and 1.5 both 1), so the reader opened
        // the first match. Keep real numbers only when they
        // are unique integers; otherwise positional identity
        // in full-value order, like sanitizeChapters.
        val usable = sorted.all {
            it.first == it.first.toInt().toDouble() && it.first > 0
        } && sorted.map { it.first }.distinct().size == sorted.size
        return sorted.mapIndexed { idx, (_, chapter) ->
            if (usable) chapter else chapter.copy(number = idx + 1)
        }
    }

    internal fun parseItem(item: JSONObject): ComicItem? {
        val slug = item.stringOrEmpty("slug").trim()
        val title = ComicRepository.cleanComicTitle(
            item.stringOrEmpty("title")
        )
        if (slug.isBlank() || title.isBlank()) return null
        val type = when (item.stringOrEmpty("type").lowercase()) {
            "manhwa", "webtoon" -> ComicType.MANHWA
            else -> ComicType.MANGA
        }
        val status = when (item.stringOrEmpty("status").lowercase()) {
            "completed", "complete" -> "Completed"
            "publishing", "ongoing" -> "Ongoing"
            else -> "Unknown"
        }
        return ComicItem(
            id = "dd_$slug",
            title = title,
            type = type,
            path = "https://doujin.desu.xxx/manga/$slug",
            coverUrl = item.stringOrEmpty("cover_url").trim(),
            status = status,
            genres = parseGenres(item),
            synopsis = item.stringOrEmpty("description")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ").trim(),
            chapters = parseChapters(item),
            estimatedChapters = item.optInt("chapter_count", 0),
            isAdult = true,
            author = item.stringOrEmpty("author").trim()
                .ifBlank { item.stringOrEmpty("artist").trim() }
        )
    }

    internal fun parseList(array: JSONArray?): List<ComicItem> {
        if (array == null) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<ComicItem>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)?.let { parseItem(it) }
                ?: continue
            if (seen.add(item.id)) result.add(item)
        }
        return result
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem =
        withContext(Dispatchers.IO) {
            val slug = comic.id.removePrefix("dd_")
                .takeIf { it.isNotBlank() && it != comic.id }
                ?: return@withContext comic
            val url = "$API_BASE/manga/$slug"
            val json = cachedObject("doujindesu_detail_$slug", url)
                ?: return@withContext comic
            val parsed = parseItem(json) ?: return@withContext comic
            comic.copy(
                coverUrl = parsed.coverUrl.ifBlank { comic.coverUrl },
                status = parsed.status,
                genres = parsed.genres,
                synopsis = parsed.synopsis.ifBlank { comic.synopsis },
                chapters = parsed.chapters.ifEmpty { comic.chapters },
                estimatedChapters = maxOf(
                    parsed.estimatedChapters, parsed.chapters.size
                ),
                isAdult = true,
                author = parsed.author.ifBlank { comic.author }
            )
        }

    suspend fun fetchChapterPages(chapterPath: String): List<String> =
        withContext(Dispatchers.IO) {
            val id = chapterPath.removePrefix("dd_ch_").trim()
            if (id.isBlank()) return@withContext emptyList()
            val url = "$API_BASE/chapters/$id"
            // Signed page URLs expire (24h), so chapter payloads
            // are never cached.
            val raw = httpGetDecoded(url) ?: return@withContext emptyList()
            val json = runCatching { JSONObject(raw) }.getOrNull()
                ?: return@withContext emptyList()
            val urls = json.optJSONArray("content_urls")
                ?: return@withContext emptyList()
            val pages = ArrayList<String>()
            for (i in 0 until urls.length()) {
                val page = if (urls.isNull(i)) "" else urls.optString(i).trim()
                if (page.startsWith("https://")) pages.add(page)
            }
            pages
        }
}
