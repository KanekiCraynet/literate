package com.literate.novel.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object YouTubeMusicApi {
    private const val YT_MUSIC_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    private const val YT_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"

    private var cachedForYou: List<ProfileMusicTrack>? = null
    private var cachedTrending: List<ProfileMusicTrack>? = null

    suspend fun getForYouSongs(): List<ProfileMusicTrack> = withContext(Dispatchers.IO) {
        cachedForYou?.let { if (it.isNotEmpty()) return@withContext it }
        val queries = listOf("Harvey Hers", "Mitski My Love Mine All Mine", "Lana Del Rey")
        val results = mutableListOf<ProfileMusicTrack>()
        for (q in queries) {
            results.addAll(searchSongsInternal(q, limit = 5))
        }
        val distinct = results.distinctBy { it.videoId }
        if (distinct.isNotEmpty()) cachedForYou = distinct
        distinct
    }

    suspend fun getTrendingSongs(): List<ProfileMusicTrack> = withContext(Dispatchers.IO) {
        cachedTrending?.let { if (it.isNotEmpty()) return@withContext it }
        val results = searchSongsInternal("top hits global 2025", limit = 15)
        if (results.isNotEmpty()) cachedTrending = results
        results
    }

    suspend fun searchSongs(query: String): List<ProfileMusicTrack> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()
        searchSongsInternal(clean, limit = 20)
    }

    private fun searchSongsInternal(query: String, limit: Int): List<ProfileMusicTrack> {
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20241120.01.00")
                        put("hl", "en")
                        put("gl", "ID")
                    })
                })
                put("query", query)
                put("params", "EgWKAQIIAWoKEAMQBBAJEAoQBQ==")
            }
            // Fixed host; the safe connection re-validates every redirect hop.
            val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(
                YT_MUSIC_SEARCH_URL,
                configure = { c ->
                    c.requestMethod = "POST"
                    c.connectTimeout = 10000
                    c.readTimeout = 10000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty("Origin", "https://music.youtube.com")
                    c.setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    )
                },
                writeBody = { c -> c.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) } }
            ) ?: return emptyList()
            if (conn.responseCode !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            parseSearchResponse(body, limit)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseSearchResponse(jsonStr: String, limit: Int): List<ProfileMusicTrack> {
        val out = mutableListOf<ProfileMusicTrack>()
        try {
            val root = JSONObject(jsonStr)
            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("tabbedSearchResultsRenderer")
                ?.optJSONArray("tabs") ?: return emptyList()
            val sectionContents = tabs.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return emptyList()

            for (i in 0 until sectionContents.length()) {
                val shelf = sectionContents.optJSONObject(i)?.optJSONObject("musicShelfRenderer") ?: continue
                val items = shelf.optJSONArray("contents") ?: continue
                for (j in 0 until items.length()) {
                    if (out.size >= limit) break
                    val renderer = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.isNotBlank() }
                        ?: continue

                    val flexCols = renderer.optJSONArray("flexColumns") ?: continue
                    val title = extractRunsText(
                        flexCols.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")?.optJSONArray("runs")
                    )
                    if (title.isBlank()) continue

                    val subtitleFull = extractRunsText(
                        flexCols.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")?.optJSONArray("runs")
                    )
                    val parts = subtitleFull.split("•").map { it.trim() }.filter { it.isNotBlank() }
                    val artist = parts.firstOrNull() ?: "Artis"
                    val durationText = parts.lastOrNull { it.contains(":") } ?: "3:00"
                    val durationSeconds = parseDurationToSeconds(durationText).coerceAtLeast(30)

                    val thumbs = renderer.optJSONObject("thumbnail")
                        ?.optJSONObject("musicThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
                    val thumbUrl = if (thumbs != null && thumbs.length() > 0) {
                        thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
                    } else ""

                    out.add(
                        ProfileMusicTrack(
                            videoId = videoId,
                            title = title,
                            artist = artist,
                            thumbnailUrl = thumbUrl,
                            durationText = durationText,
                            durationSeconds = durationSeconds,
                            startSeconds = 0
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun extractRunsText(runs: JSONArray?): String {
        if (runs == null) return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text") ?: "")
        }
        return sb.toString().trim()
    }

    private fun parseDurationToSeconds(text: String): Int {
        val parts = text.split(":").mapNotNull { it.trim().toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 180
        }
    }

    suspend fun resolvePlayableAudioUrl(track: ProfileMusicTrack): Pair<String, Boolean>? = withContext(Dispatchers.IO) {

        try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "ANDROID_VR")
                        put("clientVersion", "1.56.21")
                        put("androidSdkVersion", 32)
                        put("hl", "en")
                        put("gl", "ID")
                    })
                })
                put("videoId", track.videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            // Fixed host; the safe connection re-validates every redirect hop.
            val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(
                YT_PLAYER_URL,
                configure = { c ->
                    c.requestMethod = "POST"
                    c.connectTimeout = 8000
                    c.readTimeout = 8000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty(
                        "User-Agent",
                        "com.google.android.apps.youtube.vr.oculus/1.56.21 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
                    )
                },
                writeBody = { c -> c.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) } }
            )
            // A null connection only skips the player lookup; the iTunes
            // fallback below still runs.
            if (conn != null && conn.responseCode in 200..299) {
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                if (root.optJSONObject("playabilityStatus")?.optString("status") == "OK") {
                    val adaptive = root.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
                    if (adaptive != null) {
                        for (i in 0 until adaptive.length()) {
                            val fmt = adaptive.optJSONObject(i) ?: continue
                            val mime = fmt.optString("mimeType")
                            val url = fmt.optString("url")
                            if (mime.startsWith("audio/") && url.isNotBlank()) {
                                return@withContext url to true
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val query = URLEncoder.encode("${track.title} ${track.artist}", "UTF-8")
            val url = "https://itunes.apple.com/search?term=$query&media=music&entity=song&limit=1"
            // Fixed host; the safe connection re-validates every redirect hop.
            val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
                c.connectTimeout = 8000
                c.readTimeout = 8000
            } ?: return@withContext null
            if (conn.responseCode in 200..299) {
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val results = root.optJSONArray("results")
                val preview = results?.optJSONObject(0)?.optString("previewUrl")
                if (!preview.isNullOrBlank()) {
                    return@withContext preview to false
                }
            }
        } catch (_: Exception) {
        }

        null
    }
}
