package com.literate.novel.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import com.literate.novel.core.AppLog
import com.literate.novel.core.network.SafeHttps
import com.literate.novel.data.InFlightDedupe
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.readCappedText
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Cover/avatar image resolution and bitmap cache, extracted
 * from CommonComponents (1,107 LOC). Same package and API;
 * cache keys, caps, and network policy unchanged.
 */
object ImageCache {
    private val resolveSemaphore by lazy { Semaphore(if (LiterateCache.isLowRamDeviceTier) 4 else 8) }
    val imageDownloadSemaphore by lazy { Semaphore(if (LiterateCache.isLowRamDeviceTier) 4 else 10) }
    private val coverDedupe = InFlightDedupe<String>()
    private val missingCoverKeys = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun getRam(key: String): Bitmap? = LiterateCache.getBitmapFromRam(key)
    fun getDisk(key: String): Bitmap? = LiterateCache.getBitmapFromDisk(key)
    fun put(key: String, bitmap: Bitmap) = LiterateCache.putBitmap(key, bitmap)
    fun putRamOnly(key: String, bitmap: Bitmap) = LiterateCache.putRamOnly(key, bitmap)


    suspend fun resolveCoverUrl(title: String): String {
        val normalized = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC)
        val cleanTitle = normalized
            .replace("’", "'")
            .replace("‘", "'")
            .replace("「", "")
            .replace("」", "")
            .replace(Regex("【.*?】|（.*?）|\\[.*?]|\\s*\\((LN|WN|Novel)\\)\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[～〜].*$"), "")
            .trim()
        val cleanKey = "v7_" + cleanTitle.lowercase()
        if (cleanTitle.isBlank()) return ""

        LiterateCache.getCachedCoverUrl(cleanKey)?.let { return it }
        if (missingCoverKeys.contains(cleanKey)) return ""

        // Concurrent rows for the same title share one resolution
        // instead of each walking the provider chain (review
        // 23 Dec 2026: no in-flight dedupe on the cover resolver).
        return coverDedupe.run(cleanKey) {
            resolveSemaphore.withPermit {
                LiterateCache.getCachedCoverUrl(cleanKey)?.let { return@withPermit it }
                if (missingCoverKeys.contains(cleanKey)) return@withPermit ""

                var found = fetchAniListCover(cleanTitle)
                    .ifBlank { fetchMangaUpdatesCover(cleanTitle) }
                    .ifBlank { fetchKitsuCover(cleanTitle) }
                    .ifBlank { fetchMangaDexCover(cleanTitle) }
                    .ifBlank { fetchGoogleBooksCover(cleanTitle) }

                val needsEnTranslation = cleanTitle.any { it.code > 127 } ||
                    Regex("""\b(yang|dan|adalah|menjadi|di|ke|dari|untuk|dengan|aku|saya|istriku|dewa|dunia)\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleanTitle)
                if (found.isBlank() && needsEnTranslation) {
                    val enTitle = translateTitleToEn(cleanTitle)
                    if (enTitle.isNotBlank() && !enTitle.equals(cleanTitle, ignoreCase = true)) {
                        found = fetchAniListCover(enTitle)
                            .ifBlank { fetchMangaUpdatesCover(enTitle) }
                            .ifBlank { fetchKitsuCover(enTitle) }
                            .ifBlank { fetchGoogleBooksCover(enTitle) }
                    }
                }

                if (found.isBlank()) {
                    found = fetchBingImageCover(cleanTitle)
                }

                if (found.isNotBlank()) {
                    LiterateCache.putCachedCoverUrl(cleanKey, found)
                } else {
                    if (missingCoverKeys.size > 1000) missingCoverKeys.clear()
                    missingCoverKeys.add(cleanKey)
                }
                found
            }
        }
    }

    private fun fetchMangaUpdatesCover(title: String): String {
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val payload = JSONObject().apply {
            put("search", title)
            put("perpage", 3)
        }.toString()
        val conn = SafeHttps.openSafeHttpsConnection(
            "https://api.mangaupdates.com/v1/series/search",
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 5000
                c.readTimeout = 5000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
            },
            writeBody = { c -> c.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) } }
        ) ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val results = JSONObject(text).optJSONArray("results") ?: return ""
                val queryTokens = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
                for (i in 0 until results.length()) {
                    val rec = results.optJSONObject(i)?.optJSONObject("record") ?: continue
                    val recTitle = rec.optString("title", "").lowercase()
                    val matched = queryTokens.isEmpty() ||
                        queryTokens.count { recTitle.contains(it) } >= ((queryTokens.size + 1) / 2).coerceAtLeast(1)
                    if (!matched) continue
                    val img = rec.optJSONObject("image")
                        ?.optJSONObject("url")
                        ?.optString("original", "")
                        ?.takeIf { it.startsWith("http") }
                    if (!img.isNullOrBlank()) return img
                }
                ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAniListCover(title: String): String {
        val novelFirst = queryAniListCover(title, """query (${'$'}s: String) { Media(search: ${'$'}s, type: MANGA, format: NOVEL) { coverImage { large } } }""")
        if (novelFirst.isNotBlank()) return novelFirst
        val shortTitle = title.substringBefore(":").substringBefore(" - ").substringBefore("　-").trim()
        if (shortTitle.length >= 3 && !shortTitle.equals(title, ignoreCase = true)) {
            val shortNovel = queryAniListCover(shortTitle, """query (${'$'}s: String) { Media(search: ${'$'}s, type: MANGA, format: NOVEL) { coverImage { large } } }""")
            if (shortNovel.isNotBlank()) return shortNovel
        }
        val mangaMatch = queryAniListCover(title, """query (${'$'}s: String) { Media(search: ${'$'}s, type: MANGA) { coverImage { large } } }""")
        if (mangaMatch.isNotBlank()) return mangaMatch
        if (shortTitle.length >= 3 && !shortTitle.equals(title, ignoreCase = true)) {
            return queryAniListCover(shortTitle, """query (${'$'}s: String) { Media(search: ${'$'}s, type: MANGA) { coverImage { large } } }""")
        }
        return ""
    }

    private fun queryAniListCover(title: String, query: String): String {
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val payload = JSONObject().apply {
            put("query", query)
            put("variables", JSONObject().put("s", title))
        }.toString()
        val conn = SafeHttps.openSafeHttpsConnection(
            "https://graphql.anilist.co",
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 4500
                c.readTimeout = 4500
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
            },
            writeBody = { c -> c.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) } }
        ) ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                JSONObject(text)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?.optJSONObject("coverImage")
                    ?.optString("large", "")
                    ?.takeIf { it.startsWith("http") } ?: ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchMangaDexCover(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        val url = "https://api.mangadex.org/manga?title=$encoded&limit=1&includes[]=cover_art"
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "LiterateReader/1.0")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val data = JSONObject(text).optJSONArray("data")?.optJSONObject(0) ?: return ""
                val mangaId = data.optString("id", "")
                val rels = data.optJSONArray("relationships") ?: return ""
                var fileName = ""
                for (i in 0 until rels.length()) {
                    val r = rels.optJSONObject(i) ?: continue
                    if (r.optString("type") == "cover_art") {
                        fileName = r.optJSONObject("attributes")?.optString("fileName", "") ?: ""
                        if (fileName.isNotBlank()) break
                    }
                }
                if (mangaId.isNotBlank() && fileName.isNotBlank()) {
                    "https://uploads.mangadex.org/covers/$mangaId/$fileName.512.jpg"
                } else ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchKitsuCover(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = SafeHttps.openSafeHttpsConnection("https://kitsu.io/api/edge/manga?filter[text]=$encoded&page[limit]=3") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.setRequestProperty("Accept", "application/vnd.api+json")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val data = JSONObject(text).optJSONArray("data") ?: return ""
                val queryTokens = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
                for (i in 0 until data.length()) {
                    val attrs = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
                    val candTitle = (attrs.optString("canonicalTitle", "") + " " +
                        (attrs.optJSONObject("titles")?.optString("en", "").orEmpty()) + " " +
                        (attrs.optJSONObject("titles")?.optString("en_jp", "").orEmpty())).lowercase()
                    val matched = queryTokens.isEmpty() ||
                        queryTokens.count { candTitle.contains(it) } >= ((queryTokens.size + 1) / 2).coerceAtLeast(1)
                    if (!matched) continue
                    val poster = attrs.optJSONObject("posterImage") ?: continue
                    val img = poster.optString("large", "")
                        .ifBlank { poster.optString("medium", "") }
                        .ifBlank { poster.optString("original", "") }
                    if (img.startsWith("http")) return img
                }
                ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchGoogleBooksCover(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        val url = "https://www.googleapis.com/books/v1/volumes?q=$encoded&maxResults=5"
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val items = JSONObject(text).optJSONArray("items") ?: return ""
                for (i in 0 until items.length()) {
                    val thumb = items.optJSONObject(i)
                        ?.optJSONObject("volumeInfo")
                        ?.optJSONObject("imageLinks")
                        ?.optString("thumbnail", "") ?: ""
                    val clean = thumb.replace("http://", "https://")
                    if (clean.startsWith("https://")) return clean
                }
                ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBingImageCover(title: String): String {
        val encoded = URLEncoder.encode("$title light novel", "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = SafeHttps.openSafeHttpsConnection("https://www.bing.com/images/search?q=$encoded&first=1") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val html = conn.inputStream.use { it.readCappedText() }
                val matches = Regex("""(?:murl&quot;:&quot;|"murl":")(https?://[^&"]+?)["&]""").findAll(html)
                for (m in matches) {
                    val candidate = m.groupValues[1].trim()
                    val lower = candidate.lowercase()
                    if (lower.contains("susercontent") || lower.contains("shopee") ||
                        lower.contains("tokopedia") || lower.contains("lazada") ||
                        lower.contains("wixstatic") || lower.contains("alibaba") ||
                        lower.contains("made-in-china") || lower.contains("shutterstock") ||
                        lower.contains("istockphoto") || lower.contains("dreamstime") ||
                        lower.contains("123rf") || lower.contains("depositphotos")) {
                        continue
                    }
                    if (candidate.startsWith("http")) return candidate
                }
                ""
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun translateTitleToEn(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = SafeHttps.openSafeHttpsConnection("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=t&q=$encoded") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 3500
            c.readTimeout = 3500
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.use { it.readCappedText() }
                val outer = org.json.JSONArray(text).optJSONArray(0) ?: return ""
                val sb = StringBuilder()
                for (i in 0 until outer.length()) {
                    sb.append(outer.optJSONArray(i)?.optString(0).orEmpty())
                }
                sb.toString().trim()
            } else ""
        } catch (e: Exception) {
            AppLog.swallowed("CommonComponents", e)
            ""
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Reader pixel budget. Width alone was capped at 1600, so a tall
 * webtoon page (1600x30000) decoded to ~192 MB ARGB and OOM-killed
 * low-RAM phones; the slice rendering then copied it again. The
 * sample size now also brings total pixels under [maxPixels]
 * (RGB_565: ~2 bytes/px, so 8 MP ~= 16 MB per page bitmap).
 */
internal fun readerSampleSize(
    width: Int,
    height: Int,
    maxWidth: Int,
    maxPixels: Long
): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while (width / sample > maxWidth ||
        (width / sample).toLong() * (height / sample) > maxPixels
    ) {
        sample *= 2
    }
    return sample
}

internal fun readerMaxPixels(): Long =
    if (LiterateCache.isLowRamDeviceTier) 4L * 1024 * 1024 else 8L * 1024 * 1024

internal fun decodeDownsampledBitmap(
    bytes: ByteArray,
    reqMaxPx: Int = 800,
    highRes: Boolean = false
): Bitmap? {
    if (highRes) {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
        val sampleSize = readerSampleSize(
            boundsOpts.outWidth, boundsOpts.outHeight,
            maxWidth = 1600, maxPixels = readerMaxPixels()
        )
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            // Tall pages always RGB_565: half the bytes of ARGB_8888
            // at no visible loss for comic art.
            inPreferredConfig = if (boundsOpts.outHeight / sampleSize > 4000 ||
                sampleSize > 1
            ) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: OutOfMemoryError) {
            decodeOpts.inSampleSize = sampleSize * 2
            decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565
            try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
    if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
    var sampleSize = 1
    val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
    while (maxDim / sampleSize > reqMaxPx) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    } catch (_: OutOfMemoryError) {
        decodeOpts.inSampleSize = sampleSize * 2
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

fun decodeLocalImageDownsampled(filePath: String, maxPx: Int = 256): androidx.compose.ui.graphics.ImageBitmap? {
    if (filePath.isBlank()) return null
    return decodeDownsampledFile(filePath, reqMaxPx = maxPx, highRes = false)?.asImageBitmap()
}

internal fun decodeDownsampledFile(
    filePath: String,
    reqMaxPx: Int = 800,
    highRes: Boolean = false
): Bitmap? {
    val file = java.io.File(filePath)
    if (!file.exists()) return null
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(filePath, boundsOpts)
    if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null
    var sampleSize = 1
    if (highRes) {
        sampleSize = readerSampleSize(
            boundsOpts.outWidth, boundsOpts.outHeight,
            maxWidth = 1600, maxPixels = readerMaxPixels()
        )
    } else {
        val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        while (maxDim / sampleSize > reqMaxPx) sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = if (highRes && boundsOpts.outHeight / sampleSize <= 4000 &&
            sampleSize == 1
        ) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
    }
    return try {
        BitmapFactory.decodeFile(filePath, decodeOpts)
    } catch (_: OutOfMemoryError) {
        decodeOpts.inSampleSize = sampleSize * 2
        decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565
        try {
            BitmapFactory.decodeFile(filePath, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
