package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class LyricLine(
    val timeSec: Float,
    val text: String
)

object LyricsApi {
    // Both lyrics providers are fixed hosts; queries are URL-encoded.
    val ALLOWED_HOSTS = setOf("api.deezer.com", "lrclib.net")
    private val cache = mutableMapOf<String, List<LyricLine>>()
    private val bpmCache = mutableMapOf<String, Float>()
    private val lrcRegex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")

    suspend fun getTrackBpm(
        title: String,
        artist: String,
        lyrics: List<LyricLine> = emptyList()
    ): Float = withContext(Dispatchers.IO) {
        val cleanTitle = cleanQueryPart(title)
        val cleanArtist = cleanQueryPart(artist)
        if (cleanTitle.isBlank()) return@withContext 95f

        val key = "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}"
        val cached = bpmCache[key]
        if (cached != null) return@withContext cached

        val deezerBpm = fetchDeezerBpm("$cleanTitle $cleanArtist".trim())
            ?: fetchDeezerBpm(cleanTitle)

        val resolved = when {
            deezerBpm != null -> deezerBpm
            lyrics.size >= 4 -> estimateBpmFromLyrics(lyrics)
            else -> estimateBpmFromTitle("$title $artist")
        }
        val safeBpm = resolved.coerceIn(55f, 185f)
        if (deezerBpm != null || lyrics.size >= 4) {
            bpmCache[key] = safeBpm
        }
        safeBpm
    }

    private fun estimateBpmFromLyrics(lyrics: List<LyricLine>): Float {
        val span = (lyrics.last().timeSec - lyrics.first().timeSec).coerceAtLeast(1f)
        val avgGap = span / (lyrics.size - 1).coerceAtLeast(1)

        val t = ((5.0f - avgGap) / (5.0f - 1.8f)).coerceIn(0f, 1f)
        return 68f + t * (145f - 68f)
    }

    private fun estimateBpmFromTitle(raw: String): Float {
        val lower = raw.lowercase()
        return when {
            lower.contains("sped up") || lower.contains("nightcore") || lower.contains("phonk") -> 150f
            lower.contains("remix") || lower.contains("dance") || lower.contains("disco") -> 128f
            lower.contains("slowed") || lower.contains("lofi") || lower.contains("acoustic") || lower.contains("ballad") -> 68f
            else -> 95f
        }
    }

    private fun fetchDeezerBpm(query: String): Float? {
        return try {
            val encQ = URLEncoder.encode(query, "UTF-8")
            val searchBody = httpGet("https://api.deezer.com/search?q=$encQ&limit=1") ?: return null
            val data = JSONObject(searchBody).optJSONArray("data") ?: return null
            if (data.length() == 0) return null
            val id = data.optJSONObject(0)?.optLong("id", 0L) ?: 0L
            if (id <= 0L) return null
            val trackBody = httpGet("https://api.deezer.com/track/$id") ?: return null
            val bpm = JSONObject(trackBody).optDouble("bpm", 0.0).toFloat()
            if (bpm > 0f) bpm else null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getLyrics(
        title: String,
        artist: String,
        durationSeconds: Int = 0
    ): List<LyricLine> = withContext(Dispatchers.IO) {
        val cleanTitle = cleanQueryPart(title)
        val cleanArtist = cleanQueryPart(artist)
        if (cleanTitle.isBlank()) return@withContext emptyList()

        val key = "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}"
        cache[key]?.let { return@withContext it }

        val parsed = fetchFromGet(cleanTitle, cleanArtist, durationSeconds)
            ?: fetchFromSearch("$cleanTitle $cleanArtist".trim(), durationSeconds)
            ?: emptyList()

        if (parsed.isNotEmpty()) {
            cache[key] = parsed
        }
        parsed
    }

    private fun cleanQueryPart(raw: String): String {
        return raw
            .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[\(\[](?:official|audio|video|lyrics?|mv|hd|4k|remaster(?:ed)?|live)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun fetchFromGet(title: String, artist: String, durationSeconds: Int): List<LyricLine>? {
        return try {
            val encTitle = URLEncoder.encode(title, "UTF-8")
            val encArtist = URLEncoder.encode(artist, "UTF-8")
            val url = "https://lrclib.net/api/get?track_name=$encTitle&artist_name=$encArtist"
            val body = httpGet(url) ?: return null
            parseLyricsJson(JSONObject(body), durationSeconds)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromSearch(query: String, durationSeconds: Int): List<LyricLine>? {
        return try {
            val encQ = URLEncoder.encode(query, "UTF-8")
            val url = "https://lrclib.net/api/search?q=$encQ"
            val body = httpGet(url) ?: return null
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val lines = parseLyricsJson(obj, durationSeconds)
                if (!lines.isNullOrEmpty()) return lines
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun parseLyricsJson(obj: JSONObject, durationSeconds: Int): List<LyricLine>? {
        val synced = obj.optString("syncedLyrics", "").trim()
        if (synced.isNotBlank() && synced != "null") {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return lines
        }
        val plain = obj.optString("plainLyrics", "").trim()
        if (plain.isNotBlank() && plain != "null") {
            val rawLines = plain.lines().map { it.trim() }.filter { it.isNotBlank() }
            if (rawLines.isNotEmpty()) {
                val totalSec = durationSeconds.coerceAtLeast(rawLines.size * 3).toFloat()
                val step = totalSec / rawLines.size.toFloat()
                return rawLines.mapIndexed { idx, line ->
                    LyricLine(timeSec = idx * step, text = line)
                }
            }
        }
        return null
    }

    private fun parseLrc(lrc: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()
        for (rawLine in lrc.lines()) {
            val matches = lrcRegex.findAll(rawLine).toList()
            if (matches.isEmpty()) continue
            val text = lrcRegex.replace(rawLine, "").trim()
            if (text.isBlank()) continue
            for (m in matches) {
                val min = m.groupValues[1].toIntOrNull() ?: 0
                val sec = m.groupValues[2].toIntOrNull() ?: 0
                val fracRaw = m.groupValues[3]
                val frac = when (fracRaw.length) {
                    1 -> (fracRaw.toFloatOrNull() ?: 0f) / 10f
                    2 -> (fracRaw.toFloatOrNull() ?: 0f) / 100f
                    3 -> (fracRaw.toFloatOrNull() ?: 0f) / 1000f
                    else -> 0f
                }
                result.add(LyricLine(timeSec = min * 60f + sec + frac, text = text))
            }
        }
        return result.sortedBy { it.timeSec }
    }

    private fun httpGet(urlStr: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(urlStr, allowedHosts)) return null
        val conn = SafeHttps.openSafeHttpsConnection(urlStr) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "LiterateAndroid/1.0")
            c.setRequestProperty("Accept", "application/json")
        } ?: return null
        return try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { it.readCappedText() }
        } finally {
            conn.disconnect()
        }
    }
}
