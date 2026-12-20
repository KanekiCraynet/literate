package com.literate.novel.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.literate.novel.data.LiterateCache
import com.literate.novel.data.readCappedBytes
import com.literate.novel.data.readCappedText
import com.literate.novel.data.sanitizeUrlForLog
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

@Composable
fun SystemBarsFullscreenEffect(isFullscreen: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view, isFullscreen) {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            val w = (view.context as? android.app.Activity)?.window
            if (w != null) {
                WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

object ImageCache {
    private val resolveSemaphore by lazy { Semaphore(if (LiterateCache.isLowRamDeviceTier) 4 else 8) }
    val imageDownloadSemaphore by lazy { Semaphore(if (LiterateCache.isLowRamDeviceTier) 4 else 10) }
    private val missingCoverKeys = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun getRam(key: String): Bitmap? = LiterateCache.getBitmapFromRam(key)
    fun getDisk(key: String): Bitmap? = LiterateCache.getBitmapFromDisk(key)
    fun put(key: String, bitmap: Bitmap) = LiterateCache.putBitmap(key, bitmap)
    fun putRamOnly(key: String, bitmap: Bitmap) = LiterateCache.putRamOnly(key, bitmap)

    fun isSafeExternalHttpsUrl(rawUrl: String): Boolean {
        return try {
            val u = URL(rawUrl)
            if (!u.protocol.equals("https", ignoreCase = true)) return false
            val rawHost = u.host?.takeIf { it.isNotBlank() } ?: return false
            // URL.getHost() returns IPv6 literals wrapped in brackets ("[::1]");
            // InetAddress.getByName expects the bare literal.
            val host = rawHost.removePrefix("[").removeSuffix("]")
            // Canonicalize before deciding: getByName resolves non-canonical
            // IPv4 forms (0x7f.0.0.1, 2130706433, 0177.0.0.1, 127.1, 10.1,
            // "0") and IPv6-mapped forms ([::ffff:127.0.0.1]) to their real
            // address, so string comparisons can no longer be bypassed.
            val addr = java.net.InetAddress.getByName(host)
            !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isSiteLocalAddress &&
                !addr.isAnyLocalAddress &&
                !addr.isMulticastAddress
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens an HTTPS connection, following redirects manually (max 5 hops) and
     * re-validating every hop with [isSafeExternalHttpsUrl]. Returns null when
     * any hop is unsafe, the redirect chain is too long, or a hop has no Location.
     * The returned connection is already connected; the caller must disconnect it.
     *
     * [writeBody], when given, is invoked on the first hop only, before
     * connect() reads the status line — this is how POST/PUT bodies are sent.
     * Redirect hops are followed without a body, matching the standard
     * 301/302/303 behaviour. A body failure fails the whole fetch (null).
     *
     * A failed connect / status read (ConnectException, SocketTimeoutException,
     * UnknownHostException, ...) also fails the fetch (null) — it must never
     * escape to the caller as a fatal exception.
     */
    fun openSafeHttpsConnection(
        startUrl: String,
        configure: (HttpURLConnection) -> Unit = {},
        writeBody: ((HttpURLConnection) -> Unit)? = null
    ): HttpURLConnection? {
        var current = startUrl
        var firstHop = true
        repeat(6) {
            if (!isSafeExternalHttpsUrl(current)) return null
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 9000
                readTimeout = 14000
                configure(this)
            }
            if (firstHop) {
                firstHop = false
                try {
                    writeBody?.invoke(conn)
                } catch (_: Exception) {
                    conn.disconnect()
                    return null
                }
            }
            // connect() / responseCode are I/O: a failed connect (e.g. host
            // unreachable) must fail this fetch (null), never throw to the
            // caller. IOException covers ConnectException,
            // SocketTimeoutException, UnknownHostException, SSLException.
            // CancellationException is not an IOException, so coroutine
            // cancellation still propagates.
            val code = try {
                conn.connect()
                conn.responseCode
            } catch (_: java.io.IOException) {
                conn.disconnect()
                return null
            }
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                conn.disconnect()
                if (location == null) return null
                current = try {
                    URL(URL(current), location).toString()
                } catch (_: Exception) {
                    return null
                }
            } else {
                return conn
            }
        }
        return null
    }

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

        return resolveSemaphore.withPermit {
            LiterateCache.getCachedCoverUrl(cleanKey)?.let { return@withPermit it }
            if (missingCoverKeys.contains(cleanKey)) return@withPermit ""

            var found = fetchAniListCover(cleanTitle)
                .ifBlank { fetchNovelFireCover(cleanTitle) }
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
                        .ifBlank { fetchNovelFireCover(enTitle) }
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

    private fun fetchMangaUpdatesCover(title: String): String {
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val payload = JSONObject().apply {
            put("search", title)
            put("perpage", 3)
        }.toString()
        val conn = openSafeHttpsConnection(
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
        } catch (_: Exception) {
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
        val conn = openSafeHttpsConnection(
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
        } catch (_: Exception) {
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
        val conn = openSafeHttpsConnection(url) { c ->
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
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchKitsuCover(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = openSafeHttpsConnection("https://kitsu.io/api/edge/manga?filter[text]=$encoded&page[limit]=3") { c ->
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
        } catch (_: Exception) {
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
        val conn = openSafeHttpsConnection(url) { c ->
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
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBingImageCover(title: String): String {
        val encoded = URLEncoder.encode("$title light novel", "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = openSafeHttpsConnection("https://www.bing.com/images/search?q=$encoded&first=1") { c ->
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
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchNovelFireCover(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = openSafeHttpsConnection("https://novelfire.net/search?keyword=$encoded") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 5000
            c.readTimeout = 5000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36")
        } ?: return ""
        return try {
            if (conn.responseCode in 200..299) {
                val html = conn.inputStream.use { it.readCappedText() }
                val blocks = html.split("""<li class="novel-item">""")
                val queryTokens = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
                for (i in 1 until blocks.size.coerceAtMost(5)) {
                    val block = blocks[i]
                    val cardTitle = (Regex("""<h4[^>]*class="[^"]*novel-title[^"]*"[^>]*>\s*([^<]+?)\s*</h4>""").find(block)?.groupValues?.get(1)
                        ?: Regex("""title="([^"]+)"""").find(block)?.groupValues?.get(1)).orEmpty().lowercase()
                    val matched = queryTokens.isEmpty() ||
                        queryTokens.count { cardTitle.contains(it) } >= ((queryTokens.size + 1) / 2).coerceAtLeast(1)
                    if (!matched) continue
                    val raw = Regex("""(?:data-src|src)="([^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""").find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    val cover = when {
                        raw.startsWith("http") -> raw
                        raw.startsWith("/") -> "https://novelfire.net$raw"
                        else -> ""
                    }
                    if (cover.isNotBlank()) return cover
                }
                ""
            } else ""
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun translateTitleToEn(title: String): String {
        val encoded = URLEncoder.encode(title, "UTF-8")
        // Fixed host; routed through the safe connection so redirects are
        // re-validated per hop instead of followed blindly.
        val conn = openSafeHttpsConnection("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=t&q=$encoded") { c ->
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
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }
}

private fun decodeDownsampledBitmap(
    bytes: ByteArray,
    reqMaxPx: Int = 800,
    highRes: Boolean = false
): Bitmap? {
    if (highRes) {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        var sampleSize = 1

        while (boundsOpts.outWidth / sampleSize > 1600) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = if (boundsOpts.outHeight > 4000) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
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

private fun decodeDownsampledFile(
    filePath: String,
    reqMaxPx: Int = 800,
    highRes: Boolean = false
): Bitmap? {
    val file = java.io.File(filePath)
    if (!file.exists()) return null
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(filePath, boundsOpts)
    var sampleSize = 1
    if (highRes) {
        while (boundsOpts.outWidth / sampleSize > 1600) sampleSize *= 2
    } else {
        val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        while (maxDim / sampleSize > reqMaxPx) sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = if (highRes && boundsOpts.outHeight <= 4000) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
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

private val bookCoverPalettes = listOf(
    listOf(Color(0xFF1E293B), Color(0xFF0F172A)),
    listOf(Color(0xFF2E1065), Color(0xFF0F0A1E)),
    listOf(Color(0xFF134E4A), Color(0xFF081C1B)),
    listOf(Color(0xFF3B1D2E), Color(0xFF140A10)),
    listOf(Color(0xFF1E1B4B), Color(0xFF0B0A1D)),
    listOf(Color(0xFF27272A), Color(0xFF09090B))
)

@Composable
fun NetworkImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showPlaceholderText: Boolean = true,
    fallbackTitle: String? = contentDescription,
    highRes: Boolean = false
) {
    val cacheKey = remember(url, fallbackTitle, highRes) {
        val base = if (url.isNotBlank()) url else "title:${fallbackTitle?.trim()?.lowercase().orEmpty()}"
        if (highRes) "hd_$base" else base
    }
    var bitmap by remember(cacheKey) {
        mutableStateOf(ImageCache.getRam(cacheKey))
    }
    var isLoading by remember(cacheKey) {
        mutableStateOf(bitmap == null && (url.isNotBlank() || !fallbackTitle.isNullOrBlank()))
    }

    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            isLoading = true
            try {
                val loaded = withContext(Dispatchers.IO) {
                try {
                    if (url.startsWith("asset://")) {
                        LiterateCache.getBitmapFromAssets(url.removePrefix("asset://"))?.let {
                            return@withContext it
                        }
                    }
                    if (url.startsWith("file://")) {
                        val filePath = url.removePrefix("file://")
                        val localFile = java.io.File(filePath)
                        if (!LiterateCache.isSafeLocalMediaFile(localFile)) return@withContext null
                        return@withContext decodeDownsampledFile(
                            filePath,
                            reqMaxPx = if (LiterateCache.isLowRamDeviceTier) 600 else 900,
                            highRes = highRes
                        )?.also {
                            ImageCache.putRamOnly(cacheKey, it)
                        }
                    }
                    ImageCache.getDisk(cacheKey)?.let { return@withContext it }

                    val targetUrl = if (url.isNotBlank() && !url.startsWith("asset://")) {
                        url
                    } else if (!fallbackTitle.isNullOrBlank()) {
                        ImageCache.resolveCoverUrl(fallbackTitle)
                    } else ""

                    if (targetUrl.isBlank() || !ImageCache.isSafeExternalHttpsUrl(targetUrl)) return@withContext null

                    val targetCacheKey = if (highRes) "hd_$targetUrl" else targetUrl
                    ImageCache.getDisk(targetCacheKey)?.let {
                        ImageCache.putRamOnly(cacheKey, it)
                        return@withContext it
                    }

                    val bytes = ImageCache.imageDownloadSemaphore.withPermit {
                        var downloaded: ByteArray? = null
                        for (attempt in 0..1) {
                            val conn = ImageCache.openSafeHttpsConnection(targetUrl, configure = { c ->
                                c.connectTimeout = 9000
                                c.readTimeout = 14000
                                c.setRequestProperty(
                                    "User-Agent",
                                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                                )
                                c.setRequestProperty("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                                if (targetUrl.contains("nhentai.net")) {
                                    c.setRequestProperty("Referer", "https://nhentai.net/")
                                } else if (targetUrl.contains("mangasusuku")) {
                                    c.setRequestProperty("Referer", "https://mangasusuku.com/")
                                } else if (targetUrl.contains("shinigami")) {
                                    c.setRequestProperty("Referer", "https://s1.shinigami.mx/")
                                } else if (targetUrl.contains("readdetectiveconan.com") || targetUrl.contains("mangapill")) {
                                    c.setRequestProperty("Referer", "https://mangapill.com/")
                                } else if (targetUrl.contains("komiku")) {
                                    c.setRequestProperty("Referer", "https://komiku.org/")
                                } else if (targetUrl.contains("pstatic.net") || targetUrl.contains("webtoons.com")) {
                                    c.setRequestProperty("Referer", "https://www.webtoons.com/")
                                } else if (targetUrl.contains("weebcentral.com") || targetUrl.contains("compsci88.com") || targetUrl.contains("lastation.us")) {
                                    c.setRequestProperty("Referer", "https://weebcentral.com/")
                                } else if (targetUrl.contains("komikindo") || targetUrl.contains(".lol/") || targetUrl.contains(".asia/")) {
                                    c.setRequestProperty("Referer", "https://komikindo.ch/")
                                } else if (targetUrl.contains("wurmz.net") || targetUrl.contains("klikcdn.com") || targetUrl.contains("uqni.net")) {
                                    c.setRequestProperty("Referer", "https://wurmz.net/")
                                } else if (targetUrl.contains("sakuranovel.id")) {
                                    c.setRequestProperty("Referer", "https://sakuranovel.id/")
                                } else if (targetUrl.contains("wikia.nocookie.net") || targetUrl.contains("fandom.com")) {
                                    c.setRequestProperty("Referer", "https://www.fandom.com/")
                                } else {
                                    // Generic fallback: many CDNs (e.g. komiktap)
                                    // reject hotlinks without a same-site Referer.
                                    runCatching {
                                        val host = java.net.URL(targetUrl).host
                                        if (!host.isNullOrBlank()) {
                                            c.setRequestProperty("Referer", "https://$host/")
                                        }
                                    }
                                }
                                c.doInput = true
                            }) ?: continue
                            try {
                                // Already connected by openSafeHttpsConnection;
                                // a second connect() is a no-op.
                                val code = conn.responseCode
                                if (code in 200..299) {
                                    downloaded = conn.inputStream.use { it.readCappedBytes() }
                                    break
                                } else {
                                    android.util.Log.d("LITERATE_NET", "IMG HTTP $code: ${sanitizeUrlForLog(targetUrl)}")
                                }
                            } catch (e: Exception) {
                                android.util.Log.d("LITERATE_NET", "IMG ERR ${e.javaClass.simpleName}: ${e.message} | ${sanitizeUrlForLog(targetUrl)}")
                            } finally {
                                conn.disconnect()
                            }
                            if (attempt == 0) kotlinx.coroutines.delay(350)
                        }
                        downloaded
                    } ?: return@withContext null
                    decodeDownsampledBitmap(
                        bytes,
                        reqMaxPx = if (LiterateCache.isLowRamDeviceTier) 600 else 900,
                        highRes = highRes
                    )?.also {
                        ImageCache.put(cacheKey, it)
                        if (targetCacheKey != cacheKey) ImageCache.putRamOnly(targetCacheKey, it)
                    }
                } catch (_: Exception) {
                    null
                }
            }
                if (loaded != null) {
                    bitmap = loaded
                }
            } finally {
                isLoading = false
            }
        }
    }

    val currentBmp = bitmap
    if (currentBmp != null) {
        if (highRes && contentScale != ContentScale.Crop && currentBmp.height > 2048 && currentBmp.width > 0) {
            val sliceBitmaps = remember(currentBmp) {
                val maxSliceH = 2048
                val list = ArrayList<androidx.compose.ui.graphics.ImageBitmap>()
                var y = 0
                while (y < currentBmp.height) {
                    val h = (currentBmp.height - y).coerceAtMost(maxSliceH)
                    list.add(Bitmap.createBitmap(currentBmp, 0, y, currentBmp.width, h).asImageBitmap())
                    y += h
                }
                list
            }
            Column(modifier = modifier) {
                sliceBitmaps.forEachIndexed { idx, sliceBmp ->
                    Image(
                        bitmap = sliceBmp,
                        contentDescription = if (idx == 0) contentDescription else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(sliceBmp.width.toFloat() / sliceBmp.height.toFloat()),
                        contentScale = ContentScale.FillBounds
                    )
                }
            }
        } else {
            val imgBitmap = remember(currentBmp) { currentBmp.asImageBitmap() }
            val imgModifier = if (highRes && contentScale != ContentScale.Crop && currentBmp.height > 0) {
                modifier.aspectRatio(currentBmp.width.toFloat() / currentBmp.height.toFloat())
            } else {
                modifier.clipToBounds()
            }
            Image(
                bitmap = imgBitmap,
                contentDescription = contentDescription,
                modifier = imgModifier,
                contentScale = if (highRes && contentScale != ContentScale.Crop) ContentScale.FillBounds else contentScale
            )
        }
    } else {
        val placeholderModifier = if (highRes && contentScale != ContentScale.Crop) modifier.height(320.dp) else modifier
        Box(
            modifier = placeholderModifier.background(Color(0xFF141820)),
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (highRes) 26.dp else 18.dp),
                    color = MintPrimary,
                    strokeWidth = 2.dp
                )
            } else if (showPlaceholderText && !fallbackTitle.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Text(
                        text = fallbackTitle,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun LiterateTopBar(
    isLoggedIn: Boolean = false,
    userAvatarText: String = "G",
    userName: String = "Tamu",
    userAvatarImagePath: String = "",
    userAvatarColor: Long = 0xFF1F1E2E,
    onMenuClick: () -> Unit = {},
    onSearchClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onSignInClick: () -> Unit = {},
    onSignUpClick: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BgDark)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onMenuClick,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Menu,
                contentDescription = "Menu",
                tint = TextPrimary,
                modifier = Modifier.size(24.dp)
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
            color = MintPrimary,
            shape = RoundedCornerShape(4.dp)
        ) {
            Text(
                text = "LITERATE",
                color = Color.Black,
                fontWeight = FontWeight.Black,
                fontSize = 14.sp,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        IconButton(
            onClick = onSearchClick,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search",
                tint = TextPrimary,
                modifier = Modifier.size(21.dp)
            )
        }

        if (isLoggedIn) {
            Spacer(modifier = Modifier.width(8.dp))
            val avatarBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, userAvatarImagePath) {
                value = if (userAvatarImagePath.isNotBlank()) {
                    withContext(Dispatchers.IO) { decodeLocalImageDownsampled(userAvatarImagePath, 128) }
                } else null
            }.value
            Surface(
                modifier = Modifier
                    .size(34.dp)
                    .clickable(onClick = onProfileClick),
                color = Color(userAvatarColor),
                shape = CircleShape
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap,
                            contentDescription = "Foto Profil",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = userAvatarText,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        } else {
            TextButton(
                onClick = onSignInClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Sign in",
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            Surface(
                modifier = Modifier.clickable(onClick = onSignUpClick),
                color = MintPrimary,
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = "Sign up",
                    color = Color.Black,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                )
            }
        }
    }
}

enum class NavigationTab {
    BERANDA, CARI, KOMIK, PERPUSTAKAAN, PROFIL
}

@Composable
fun LiterateBottomBar(
    currentTab: NavigationTab,
    pagerPosition: Float = currentTab.ordinal.toFloat(),
    isSwiping: Boolean = false,
    onTabSelected: (NavigationTab) -> Unit
) {
    val tabItems = listOf(
        Triple(NavigationTab.BERANDA, "Beranda", Icons.Filled.Home to Icons.Outlined.Home),
        Triple(NavigationTab.CARI, "Novel", LiterateIcons.MenuBook to LiterateIcons.MenuBook),
        Triple(NavigationTab.KOMIK, "Komik", LiterateIcons.ComicPanels to LiterateIcons.ComicPanels),
        Triple(NavigationTab.PERPUSTAKAAN, "Pustaka", LiterateIcons.Bookmark to LiterateIcons.BookmarkBorder),
        Triple(NavigationTab.PROFIL, "Profil", Icons.Filled.Person to Icons.Outlined.Person)
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceDark)
            .navigationBarsPadding()
    ) {
        HorizontalDivider(color = DividerDark, thickness = 0.5.dp)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val slotWidth = maxWidth / tabItems.size
            val clampedTarget = pagerPosition.coerceIn(0f, (tabItems.size - 1).toFloat())
            val indicatorAnim = remember { androidx.compose.animation.core.Animatable(clampedTarget) }
            LaunchedEffect(clampedTarget, isSwiping) {
                if (isSwiping) {
                    indicatorAnim.snapTo(clampedTarget)
                } else {
                    indicatorAnim.animateTo(
                        targetValue = clampedTarget,
                        animationSpec = androidx.compose.animation.core.tween(
                            durationMillis = 180,
                            easing = androidx.compose.animation.core.FastOutSlowInEasing
                        )
                    )
                }
            }
            val effectivePos = indicatorAnim.value
            val indicatorWidth = 36.dp
            val indicatorOffset = (slotWidth * effectivePos) + (slotWidth - indicatorWidth) / 2f

            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .padding(top = 4.dp)
                    .width(indicatorWidth)
                    .height(3.dp)
                    .background(
                        Brush.horizontalGradient(listOf(CyanAccent, MintPrimary)),
                        RoundedCornerShape(50)
                    )
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabItems.forEachIndexed { idx, (tab, label, icons) ->
                    val fraction = (1f - abs(effectivePos - idx)).coerceIn(0f, 1f)
                    BottomNavItem(
                        label = label,
                        selectionFraction = fraction,
                        selectedIcon = icons.first,
                        unselectedIcon = icons.second,
                        modifier = Modifier.weight(1f),
                        onClick = { onTabSelected(tab) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    label: String,
    selectionFraction: Float,
    selectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    unselectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val activeColor = androidx.compose.ui.graphics.lerp(TextMuted, CyanAccent, selectionFraction)
    val isSelected = selectionFraction >= 0.5f
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (isSelected) selectedIcon else unselectedIcon,
            contentDescription = label,
            tint = activeColor,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = activeColor,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    onTrailingClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        if (trailingText != null && onTrailingClick != null) {
            Text(
                text = trailingText,
                color = MintSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.clickable(onClick = onTrailingClick)
            )
        }
    }
}

@Composable
fun StarDisplay(
    rating: Double,
    maxStars: Int = 5,
    starSize: Dp = 13.dp
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 1..maxStars) {
            val filled = rating >= i
            Icon(
                imageVector = if (filled) LiterateIcons.StarRounded else LiterateIcons.StarBorder,
                contentDescription = null,
                tint = if (filled) GoldStar else Color(0xFF3F3F4E),
                modifier = Modifier.size(starSize)
            )
        }
    }
}

@Composable
fun RatingPill(
    rating: Double,
    starSize: Dp = 12.dp,
    fontSize: Int = 11
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = LiterateIcons.StarRounded,
            contentDescription = null,
            tint = if (rating > 0.0) GoldStar else TextMuted,
            modifier = Modifier.size(starSize)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = if (rating > 0.0) "$rating" else "Baru",
            color = if (rating > 0.0) TextPrimary else TextMuted,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
