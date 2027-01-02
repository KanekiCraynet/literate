package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import com.literate.novel.core.AppLog

object SearchAliasHelper {
    private val curatedAliasGroups: List<List<String>> = listOf(
        listOf("kaoru hana wa rin to saku", "the fragrant flower blooms with dignity", "fragrant flower"),
        listOf("detective conan", "meitantei conan", "detektif conan", "case closed"),
        listOf("kimetsu no yaiba", "demon slayer", "kny"),
        listOf("shingeki no kyojin", "attack on titan", "aot", "snk"),
        listOf("boku no hero academia", "my hero academia", "mha", "bnha"),
        listOf("ore dake level up na ken", "solo leveling", "na honjaman level up", "sl"),
        listOf("omniscient reader's viewpoint", "omniscient reader", "orv", "pembaca mahatahu"),
        listOf("sousou no frieren", "frieren beyond journey's end", "frieren"),
        listOf("kusuriya no hitorigoto", "the apothecary diaries", "apothecary diaries"),
        listOf("tensei shitara slime datta ken", "that time i got reincarnated as a slime", "tensura"),
        listOf("mushoku tensei", "jobless reincarnation", "mokuen"),
        listOf("the beginning after the end", "tbate"),
        listOf("tokidoki bosotto russia-go de dereru tonari no alya-san", "roshidere", "alya sometimes hides her feelings in russian", "roshi-dere"),
        listOf("otonari no tenshi-sama", "the angel next door spoils me rotten"),
        listOf("gimai seikatsu", "days with my stepsister"),
        listOf("keikenzumi", "our dating story", "kimizero"),
        listOf("lord of the mysteries", "lord of mysteries", "lotm"),
        listOf("trash of the count's family", "lout of count's family", "tcf"),
        listOf("kaiju no 8", "8kaijuu", "kaijuu 8-gou"),
        listOf("jujutsu kaisen", "sorcery fight", "jjk"),
        listOf("one punch man", "wanpanman", "opm"),
        listOf("wee!!!", "wee"),
        listOf("my resentful husband lost his memories", "my husband who hates me has lost his memories", "suamiku yang membenciku kehilangan ingatannya"),
        listOf("into the light", "into the light once again"),
        listOf("classroom of the elite", "cote", "youkoso jitsuryoku", "youjitsu"),
        listOf("re:zero", "re zero", "rezero", "re zero kara hajimeru isekai seikatsu", "rz"),
        listOf("umineko no naku koro ni", "umineko when they cry", "umineko"),
        listOf("reverend insanity", "reversed insanity", "gu zhen ren", "ri"),
        listOf("86 eighty six", "86", "eighty six"),
        listOf("no game no life", "ngnl"),
        listOf("shadow slave", "sunny", "ss"),
        listOf("akashic records of bastard magic instructor", "akashic records", "rokudenashi", "rokudenashi majutsu koushi"),
        listOf("higehiro", "i shaved then i brought a high school girl home"),
        listOf("konosuba", "god's blessing on this wonderful world"),
        listOf("knight's & magic", "knights and magic"),
        listOf("my food seems to be very cute", "my food looks very cute", "wo de shiwu kan qilai hen keai")
    )

    fun normalize(raw: String): String {
        return raw.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun canonicalKey(title: String): String {
        val norm = normalize(title)
        if (norm.isBlank()) return ""
        for (group in curatedAliasGroups) {
            if (group.any { normalize(it) == norm }) {
                return normalize(group.first())
            }
        }
        return norm
    }

    fun canonicalGroupKey(title: String): String {
        val norm = normalize(title)
        if (norm.isBlank()) return ""
        val epSuffix = Regex("""\bepisode\s*\d+\b""").find(norm)?.value
        val stemmed = norm
            .replace(Regex("""\b([a-z]{3,})s\b"""), "$1")
            .replace(Regex("""\s+s\b"""), "")
            .replace(Regex("""^(the|a|an)\s+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        for (group in curatedAliasGroups) {
            if (group.any { alias ->
                    val a = normalize(alias)
                    val aStem = a.replace(Regex("""\b([a-z]{3,})s\b"""), "$1").replace(Regex("""\s+s\b"""), "")
                    a.isNotBlank() && (
                        norm == a ||
                            stemmed == aStem ||
                            (a.length >= 6 && (norm.contains(a) || stemmed.contains(aStem)))
                        )
                }
            ) {
                val base = normalize(group.first())
                return if (epSuffix != null) "$base $epSuffix" else base
            }
        }
        return stemmed.ifBlank { norm }
    }

    fun getCuratedAliases(query: String): List<String> {
        val norm = normalize(query)
        if (norm.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (group in curatedAliasGroups) {
            if (group.any { alias ->
                    val a = normalize(alias)
                    a == norm ||
                        (a.length >= 5 && norm.length >= 4 && a.contains(norm)) ||
                        (a.length >= 6 && Regex("""\b${Regex.escape(a)}\b""").containsMatchIn(norm))
                }
            ) {

                group.forEach { out.add(it) }
            }
        }
        out.add(query.trim())
        return out.toList()
    }

    fun matchesAcronym(title: String, query: String): Boolean {
        val normQ = normalize(query).replace(" ", "")
        if (normQ.length < 2 || normQ.length > 10) return false
        val words = normalize(title).split(" ").filter { it.isNotBlank() }
        if (words.size < 2) return false
        val fullInitials = words.joinToString("") { it.take(1) }
        if (fullInitials == normQ || fullInitials.startsWith(normQ)) return true
        val stopWords = setOf("of", "the", "and", "in", "to", "a", "an", "on", "no", "wa", "ni", "kara")
        val sigInitials = words.filterNot { it in stopWords }.joinToString("") { it.take(1) }
        return sigInitials.length >= 2 && (sigInitials == normQ || sigInitials.startsWith(normQ))
    }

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

    fun scoreTitleMatch(title: String, variants: List<String>): Int {
        val normTitle = normalize(title)
        if (normTitle.isBlank()) return 0
        val titleWords = normTitle.split(" ").filter { it.isNotBlank() }.toSet()

        var best = 0
        variants.forEachIndexed { idx, variant ->
            val normVar = normalize(variant)
            if (normVar.isBlank()) return@forEachIndexed
            val varWords = normVar.split(" ").filter { it.length >= 2 }
            val primaryBonus = if (idx == 0) 40 else 0

            val score = when {
                normTitle == normVar -> 1000 + primaryBonus
                normTitle.startsWith(normVar) -> 820 + primaryBonus
                matchesAcronym(title, variant) -> 720 + primaryBonus
                normTitle.contains(normVar) -> 660 + primaryBonus
                varWords.isNotEmpty() && varWords.all { w ->
                    titleWords.any { tw -> tw == w || tw.startsWith(w) }
                } -> 480 + varWords.size * 25 + primaryBonus
                else -> {
                    val matched = varWords.count { w ->
                        titleWords.any { tw -> tw == w || (w.length >= 3 && tw.contains(w)) }
                    }
                    if (matched == 0) 0
                    else (matched * 120) / varWords.size.coerceAtLeast(1)
                }
            }
            if (score > best) best = score
        }
        return best
    }
}
