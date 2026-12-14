package com.literate.novel.data

import com.literate.novel.ui.components.ImageCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

object MusicCatalogApi {
    private const val DEEZER_SEARCH_URL = "https://api.deezer.com/search"
    private const val DEEZER_CHART_URL = "https://api.deezer.com/chart/0/tracks?limit=15"
    private const val DEEZER_TRACK_URL = "https://api.deezer.com/track"
    private const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"

    private var cachedForYou: List<ProfileMusicTrack>? = null
    private var cachedTrending: List<ProfileMusicTrack>? = null

    suspend fun getForYouSongs(): List<ProfileMusicTrack> = withContext(Dispatchers.IO) {
        cachedForYou?.let { if (it.isNotEmpty()) return@withContext it }
        val queries = listOf("Mitski My Love Mine All Mine", "Lana Del Rey Brooklyn Baby", "Her's Harvey")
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
        val deezerChart = fetchDeezerTracks(DEEZER_CHART_URL, limit = 15)
        val results = deezerChart.ifEmpty { searchItunesInternal("top hits 2025", limit = 15) }
        if (results.isNotEmpty()) cachedTrending = results
        results
    }

    suspend fun searchSongs(query: String): List<ProfileMusicTrack> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()
        searchSongsInternal(clean, limit = 15)
    }

    suspend fun resolvePlayablePreviewUrl(track: ProfileMusicTrack): String? = withContext(Dispatchers.IO) {
        val inferredProvider = when {
            track.provider.isNotBlank() -> track.provider.lowercase(Locale.US)
            track.videoId.startsWith("dz_") -> "deezer"
            track.videoId.startsWith("it_") -> "itunes"
            else -> ""
        }
        val inferredId = track.trackId.ifBlank {
            track.videoId.removePrefix("dz_").removePrefix("it_")
        }

        if (inferredProvider == "deezer") {
            val cachedUrl = track.previewUrl.trim()
            if (cachedUrl.isNotBlank() && !isDeezerPreviewExpired(cachedUrl)) {
                return@withContext cachedUrl
            }
            if (inferredId.isNotBlank()) {
                val refreshed = fetchDeezerPreviewById(inferredId)
                if (!refreshed.isNullOrBlank()) return@withContext refreshed
            }
            val itunesFallback = searchItunesInternal("${track.title} ${track.artist}".trim(), limit = 3)
                .firstOrNull { it.previewUrl.isNotBlank() }?.previewUrl
            if (!itunesFallback.isNullOrBlank()) return@withContext itunesFallback
        }

        if (inferredProvider == "itunes") {
            if (track.previewUrl.isNotBlank()) return@withContext track.previewUrl
            val itunesMatch = searchItunesInternal("${track.title} ${track.artist}".trim(), limit = 3)
                .firstOrNull { it.previewUrl.isNotBlank() }?.previewUrl
            if (!itunesMatch.isNullOrBlank()) return@withContext itunesMatch
        }

        // Legacy track or missing provider: resolve by title + artist via Deezer then iTunes
        val q = "${track.title} ${track.artist}".trim()
        if (q.isNotBlank()) {
            val dz = searchDeezerInternal(q, limit = 3).firstOrNull { it.previewUrl.isNotBlank() }?.previewUrl
            if (!dz.isNullOrBlank()) return@withContext dz
            val it = searchItunesInternal(q, limit = 3).firstOrNull { it.previewUrl.isNotBlank() }?.previewUrl
            if (!it.isNullOrBlank()) return@withContext it
        }
        track.previewUrl.takeIf { it.isNotBlank() }
    }

    private fun searchSongsInternal(query: String, limit: Int): List<ProfileMusicTrack> {
        val deezer = searchDeezerInternal(query, limit)
        if (deezer.isNotEmpty()) return deezer
        return searchItunesInternal(query, limit)
    }

    private fun searchDeezerInternal(query: String, limit: Int): List<ProfileMusicTrack> {
        val enc = URLEncoder.encode(query, "UTF-8")
        return fetchDeezerTracks("$DEEZER_SEARCH_URL?q=$enc&limit=$limit", limit)
    }

    private fun fetchDeezerTracks(url: String, limit: Int): List<ProfileMusicTrack> {
        val body = httpGet(url) ?: return emptyList()
        val out = mutableListOf<ProfileMusicTrack>()
        try {
            val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
            for (i in 0 until arr.length()) {
                if (out.size >= limit) break
                val item = arr.optJSONObject(i) ?: continue
                val idNum = item.optLong("id", 0L)
                if (idNum <= 0L) continue
                val preview = item.optString("preview", "").trim()
                if (preview.isBlank()) continue
                val title = item.optString("title", "").trim()
                if (title.isBlank()) continue
                val artist = item.optJSONObject("artist")?.optString("name", "")?.trim().orEmpty()
                    .ifBlank { "Artis" }
                val durSec = item.optInt("duration", 180).coerceAtLeast(30)
                val album = item.optJSONObject("album")
                val cover = album?.optString("cover_xl", "").orEmpty()
                    .ifBlank { album?.optString("cover_big", "").orEmpty() }
                    .ifBlank { album?.optString("cover_medium", "").orEmpty() }

                out.add(
                    ProfileMusicTrack(
                        videoId = "dz_$idNum",
                        title = title,
                        artist = artist,
                        thumbnailUrl = cover,
                        durationText = formatDuration(durSec),
                        durationSeconds = durSec,
                        startSeconds = 0,
                        provider = "deezer",
                        trackId = idNum.toString(),
                        previewUrl = preview,
                        lyricOffsetMs = 0L
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun fetchDeezerPreviewById(trackId: String): String? {
        val body = httpGet("$DEEZER_TRACK_URL/$trackId") ?: return null
        return try {
            JSONObject(body).optString("preview", "").trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun searchItunesInternal(query: String, limit: Int): List<ProfileMusicTrack> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = "$ITUNES_SEARCH_URL?term=$enc&media=music&entity=song&limit=$limit"
        val body = httpGet(url) ?: return emptyList()
        val out = mutableListOf<ProfileMusicTrack>()
        try {
            val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
            for (i in 0 until arr.length()) {
                if (out.size >= limit) break
                val item = arr.optJSONObject(i) ?: continue
                val idNum = item.optLong("trackId", 0L)
                if (idNum <= 0L) continue
                val preview = item.optString("previewUrl", "").trim()
                if (preview.isBlank()) continue
                val title = item.optString("trackName", "").trim()
                if (title.isBlank()) continue
                val artist = item.optString("artistName", "").trim().ifBlank { "Artis" }
                val durMs = item.optLong("trackTimeMillis", 180_000L)
                val durSec = (durMs / 1000L).toInt().coerceAtLeast(30)
                val cover = item.optString("artworkUrl100", "").trim()
                    .replace("100x100bb", "600x600bb")

                out.add(
                    ProfileMusicTrack(
                        videoId = "it_$idNum",
                        title = title,
                        artist = artist,
                        thumbnailUrl = cover,
                        durationText = formatDuration(durSec),
                        durationSeconds = durSec,
                        startSeconds = 0,
                        provider = "itunes",
                        trackId = idNum.toString(),
                        previewUrl = preview,
                        lyricOffsetMs = 0L
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun isDeezerPreviewExpired(url: String): Boolean {
        val expMatch = Regex("""exp=(\d+)""").find(url) ?: return false
        val expSec = expMatch.groupValues[1].toLongOrNull() ?: return false
        val nowSec = System.currentTimeMillis() / 1000L
        return nowSec >= (expSec - 30L)
    }

    private fun httpGet(url: String): String? {
        return try {
            val conn = ImageCache.openSafeHttpsConnection(
                url,
                configure = { c ->
                    c.requestMethod = "GET"
                    c.connectTimeout = 8000
                    c.readTimeout = 8000
                    c.setRequestProperty("Accept", "application/json")
                }
            ) ?: return null
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            conn.inputStream.use { it.readCappedText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun formatDuration(totalSec: Int): String {
        val m = totalSec / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }
}
