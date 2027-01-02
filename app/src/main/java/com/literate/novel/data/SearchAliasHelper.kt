package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import com.literate.novel.core.AppLog

object SearchAliasHelper {
    // Pure ranking/dedupe lives in Rust (RustSearch); only the
    // AniList network code stays here. No Kotlin fallback.
    private val rust = RustSearch()

    fun normalize(raw: String): String = rust.normalize(raw)

    fun canonicalKey(title: String): String = rust.canonicalKey(title)

    fun canonicalGroupKey(title: String): String = rust.canonicalGroupKey(title)

    fun getCuratedAliases(query: String): List<String> = rust.curatedAliases(query)

    fun matchesAcronym(title: String, query: String): Boolean =
        rust.matchesAcronym(title, query)

    fun scoreTitleMatch(title: String, variants: List<String>): Int =
        rust.scoreTitleMatch(title, variants)

    /** Alias variants plus whether the AniList fetch answered;
     * a failed fetch (e.g. 503, uncached) is partial, while a
     * successful fetch with no aliases stays complete. */
    data class AliasResolution(
        val variants: List<String>,
        val complete: Boolean
    )

    internal fun aliasResolutionFrom(
        query: String,
        jsonRaw: String?,
        fetchAttempted: Boolean
    ): AliasResolution {
        val variants = LinkedHashSet<String>()
        variants.addAll(getCuratedAliases(query.trim()))
        if (!jsonRaw.isNullOrBlank()) {
            parseAniListTitles(jsonRaw).forEach { variants.add(it) }
        }
        // cachedApiResponse only returns validated payloads
        // (fresh or stale), so a non-null body means the fetch
        // answered; null after an attempt is the failure case.
        val complete = !fetchAttempted || !jsonRaw.isNullOrBlank()
        return AliasResolution(variants.take(4), complete)
    }

    suspend fun resolveComicAliasesOutcome(
        query: String
    ): AliasResolution = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext AliasResolution(emptyList(), true)
        }
        if (trimmed.length < 3) {
            return@withContext aliasResolutionFrom(
                trimmed, null, fetchAttempted = false
            )
        }
        val cacheKey = "anilist_manga_alias_${normalize(trimmed)}"
        val jsonRaw = LiterateCache.cachedApiResponse(
            cacheKey, { ProviderPayload.isJsonObjectField(it, "data") }
        ) { fetchAniListMangaTitles(trimmed) }
        aliasResolutionFrom(trimmed, jsonRaw, fetchAttempted = true)
    }

    suspend fun resolveComicAliases(query: String): List<String> =
        resolveComicAliasesOutcome(query).variants

    suspend fun fetchAniListSynopsis(title: String): String? = withContext(Dispatchers.IO) {
        val trimmed = title.trim()
        if (trimmed.length < 2) return@withContext null
        val cacheKey = "anilist_syn_${normalize(trimmed)}"
        LiterateCache.getValidatedApiResponse(cacheKey, allowExpired = false) {
            ProviderPayload.isText(it)
        }?.let {
            return@withContext it
        }
        val gql = """
            query (${"$"}search: String) {
              Media(search: ${"$"}search, type: MANGA) {
                description(asHtml: false)
              }
            }
        """.trimIndent()
        val body = JSONObject().apply {
            put("query", gql)
            put("variables", JSONObject().put("search", trimmed))
        }.toString()
        // Fixed host; the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection(
            "https://graphql.anilist.co",
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 2000
                c.readTimeout = 2500
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json")
            },
            writeBody = { c -> OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body) } }
        ) ?: return@withContext null
        try {
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.use { it.readCappedText() }
                val desc = JSONObject(raw)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?.optString("description")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                    ?.replace(Regex("<[^>]+>"), "")
                    ?.replace("&quot;", "\"")
                    ?.replace("&amp;", "&")
                    ?.replace("&#39;", "'")
                    ?.replace("&lt;", "<")
                    ?.replace("&gt;", ">")
                    ?.trim()
                if (!desc.isNullOrBlank()) {
                    LiterateCache.putValidatedApiResponse(cacheKey, desc) {
                        ProviderPayload.isText(it)
                    }
                    return@withContext desc
                }
            }
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("SearchAliasHelper", e)
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAniListMangaTitles(query: String): String? {
        val gql = """
            query (${"$"}search: String) {
              Page(page: 1, perPage: 3) {
                media(search: ${"$"}search, type: MANGA) {
                  title { romaji english }
                  synonyms
                }
              }
            }
        """.trimIndent()
        val body = JSONObject().apply {
            put("query", gql)
            put("variables", JSONObject().put("search", query))
        }.toString()

        // Fixed host; the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection(
            "https://graphql.anilist.co",
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 1500
                c.readTimeout = 1500
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json")
            },
            writeBody = { c -> OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body) } }
        ) ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { it.readCappedText() }
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("SearchAliasHelper", e)
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun parseAniListTitles(jsonRaw: String): List<String> {
        val out = LinkedHashSet<String>()
        try {
            val mediaArr = JSONObject(jsonRaw)
                .optJSONObject("data")
                ?.optJSONObject("Page")
                ?.optJSONArray("media") ?: return emptyList()
            for (i in 0 until mediaArr.length()) {
                val m = mediaArr.optJSONObject(i) ?: continue
                val t = m.optJSONObject("title")
                val romaji = t?.optString("romaji").orEmpty().trim()
                val english = t?.optString("english").orEmpty().trim()
                if (romaji.isNotBlank() && romaji != "null") out.add(romaji)
                if (english.isNotBlank() && english != "null") out.add(english)
            }
        } catch (e: Exception) {
            AppLog.swallowed("SearchAliasHelper", e)
        }
        return out.toList()
    }
}
