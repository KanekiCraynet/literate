package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

object AkashicRecordsApi {
    private const val WP_API = "https://public-api.wordpress.com/rest/v1.1/sites"
    // Chapter content is only ever served by the WordPress.com public API;
    // direct blog URLs are rejected in fetchChapterContent (they cannot
    // return the WP-API JSON this parser expects anyway).
    val WP_API_HOSTS = setOf("public-api.wordpress.com")
    val DARKTRANSLATION_HOSTS = setOf("darktranslation.com", "www.darktranslation.com")
    // Hosts the chapter dispatcher may route to AkashicRecordsApi: exact
    // public-api.wordpress.com only, the same host the fetch accepts
    // (WP_API_HOSTS). Direct blog URLs (*.wordpress.com, crimsonmagic.me)
    // were routed here before and then refused by fetchChapterContent,
    // which only parses WP-API JSON; routing them just burned the
    // dispatch timeout before the same fallthrough.
    val WP_DISPATCH_HOSTS = setOf("public-api.wordpress.com")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    // Payload validators: a response is only cached (and a cached
    // entry only served) when it parses as what the caller expects.
    // Error pages / truncated JSON used to be stored raw and then
    // served forever through the allowExpired fallback.
    internal fun isWpPostJson(raw: String): Boolean =
        runCatching {
            val obj = JSONObject(raw)
            !ProviderPayload.hasErrorEnvelope(obj) &&
                obj.optString("content", "").isNotBlank()
        }.getOrDefault(false)

    internal fun isWpListJson(raw: String): Boolean =
        ProviderPayload.isJsonArrayField(raw, "posts")

    internal fun isDarkTranslationHtml(raw: String): Boolean =
        raw.contains("class=\"entry-content") &&
            !ProviderPayload.isErrorPage(raw)

    private fun httpGetJson(url: String, allowedHosts: Set<String> = WP_API_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val result = ResilientHttp.getText(url, allowedHosts, mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json"))
        if (result.body == null) {
            android.util.Log.d("LITERATE_NET", "WP API ${result.failure} ${result.httpCode} for ${sanitizeUrlForLog(url)}")
        }
        return result.body
    }

    suspend fun fetchChaptersForNovel(novelId: String): List<ChapterItem> = withContext(Dispatchers.IO) {
        val cacheKey = "wp_json_ch_v2_$novelId"
        val list = when (novelId) {
            "cm_akashic" -> fetchAkashicAllVolumes()
            "cm_konosuba",
            "nf_konosuba-gods-blessing-on-this-wonderful-world-light-novel-vol-1-17" -> fetchKonoSubaVol1To17()
            "nf_overlord-wn" -> fetchOverlordWnAllChapters()
            "nf_86-eighty-six" -> fetchDarkTranslation86Chapters()
            "cm_higehiro" -> fetchHigehiroChapters()
            "cm_knightsmagic" -> fetchWpCategoryPosts(
                site = "notrans.wordpress.com",
                category = "knights-magic-ln"
            )
            else -> emptyList()
        }
        list
    }

    private suspend fun fetchKonoSubaVol1To17(): List<ChapterItem> {
        val cacheKey = "wp_cg_konosuba_dir_v1"
        val url = "$WP_API/cgtranslations.me/posts/slug:konosuba?fields=ID,title,content"
        val raw = LiterateCache.cachedApiResponse(cacheKey, ::isWpPostJson) {
            httpGetJson(url)
        } ?: return emptyList()

        val contentHtml = try {
            JSONObject(raw).optString("content", "")
        } catch (_: Exception) {
            ""
        }
        if (contentHtml.isBlank()) return emptyList()

        val linkRegex = Regex("""<a[^>]+href="(https?://cgtranslations\.me/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val volRegex = Regex("""volume-(\d+)""", RegexOption.IGNORE_CASE)
        val seenSlugs = HashSet<String>()
        val out = ArrayList<ChapterItem>()
        var num = 1
        for (m in linkRegex.findAll(contentHtml)) {
            val href = m.groupValues[1].trim()
            val slug = href.trimEnd('/').substringAfterLast('/').trim()
            if (slug.isBlank() || !seenSlugs.add(slug.lowercase())) continue
            val lowerSlug = slug.lowercase()
            val isMainVolume = lowerSlug.contains("volume-") || lowerSlug.contains("vol-")
            val isExcluded = lowerSlug.contains("-vn-") ||
                lowerSlug.contains("drama-cd") ||
                lowerSlug.contains("-comic") ||
                lowerSlug.contains("manga") ||
                lowerSlug.contains("art-fanbook")
            if (!isMainVolume || isExcluded) continue

            val rawLabel = decodeHtml(m.groupValues[2].replace(Regex("<[^>]+>"), " "))
                .ifBlank { slug }
            val volNum = volRegex.find(lowerSlug)?.groupValues?.get(1)
            val title = if (volNum != null && !rawLabel.contains("Vol", ignoreCase = true)) {
                "Vol. $volNum · $rawLabel"
            } else {
                rawLabel
            }
            out.add(
                ChapterItem(
                    number = num++,
                    title = title,
                    reads = "—",
                    readTime = "10 min read",
                    externalUrl = "$WP_API/cgtranslations.me/posts/slug:$slug?fields=ID,title,content"
                )
            )
        }
        return out
    }

    private suspend fun fetchOverlordWnAllChapters(): List<ChapterItem> = coroutineScope {
        val page1Task = async {
            val url = "$WP_API/frostfire10.wordpress.com/posts/?type=post&number=100&page=1&order=ASC&order_by=date&fields=ID,title,slug"
            LiterateCache.cachedApiResponse("wp_ff10_overlord_p1", ::isWpListJson) { httpGetJson(url) }
        }
        val page2Task = async {
            val url = "$WP_API/frostfire10.wordpress.com/posts/?type=post&number=100&page=2&order=ASC&order_by=date&fields=ID,title,slug"
            LiterateCache.cachedApiResponse("wp_ff10_overlord_p2", ::isWpListJson) { httpGetJson(url) }
        }
        val slugFilter = Regex("""^overlord-(?:first|second)-half-[a-z0-9-]+$""", RegexOption.IGNORE_CASE)
        val combined = parseWpList(page1Task.await(), "frostfire10.wordpress.com", slugFilter) +
            parseWpList(page2Task.await(), "frostfire10.wordpress.com", slugFilter)
        combined.mapIndexed { idx, ch -> ch.copy(number = idx + 1) }
    }

    private fun fetchDarkTranslation86Chapters(): List<ChapterItem> {
        val url = "https://darktranslation.com/novel/eighty-six-bahasa-indonesia/"
        val cacheKey = "dt_86_toc_v1"
        val html = LiterateCache.cachedApiResponse(cacheKey, ::isDarkTranslationHtml) {
            httpGetJson(url, DARKTRANSLATION_HOSTS)
        } ?: return emptyList()

        val start = html.indexOf("""class="entry-content""")
        if (start < 0) return emptyList()
        val endCandidates = listOf(
            html.indexOf("""<div id="comments"""", start),
            html.indexOf("<footer", start)
        ).filter { it > start }
        val end = endCandidates.minOrNull() ?: html.length
        val scoped = html.substring(start, end)

        val linkRegex = Regex("""<a[^>]+href="(https://darktranslation\.com/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val volRegex = Regex("""(?:volume|jilid)-(\d+)""", RegexOption.IGNORE_CASE)
        val seen = HashSet<String>()
        val out = ArrayList<ChapterItem>()
        var num = 1
        for (m in linkRegex.findAll(scoped)) {
            val href = m.groupValues[1].trim()
            if (href.contains("/novel/") ||
                href.contains("/category/") ||
                href.contains("/tag/") ||
                href.contains("/author/") ||
                href.contains("/wp-content/") ||
                href.contains("/content/uploads/") ||
                Regex("""\.(?:png|jpg|jpeg|webp|gif)$""", RegexOption.IGNORE_CASE).containsMatchIn(href)
            ) continue
            if (!seen.add(href.lowercase())) continue

            val rawTitle = decodeHtml(m.groupValues[2].replace(Regex("<[^>]+>"), " "))
            if (rawTitle.isBlank()) continue
            val volNum = volRegex.find(href)?.groupValues?.get(1)
            val title = when {
                href.contains("cerita-sampingan", ignoreCase = true) && !rawTitle.contains("Sampingan", ignoreCase = true) ->
                    "Cerita Sampingan (Jilid ${volNum ?: "1"}) · $rawTitle"
                volNum != null && !rawTitle.contains("Jilid", ignoreCase = true) && !rawTitle.contains("Vol", ignoreCase = true) ->
                    "Jilid $volNum · $rawTitle"
                else -> rawTitle
            }
            out.add(
                ChapterItem(
                    number = num++,
                    title = title,
                    reads = "—",
                    readTime = "LN",
                    externalUrl = href
                )
            )
        }
        return out
    }

    suspend fun fetchDarkTranslationChapterContent(chapterUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "dt_body_v2_${LiterateCache.sha256Hex(chapterUrl)}"
        val html = LiterateCache.cachedApiResponse(cacheKey, ::isDarkTranslationHtml) {
            httpGetJson(chapterUrl, DARKTRANSLATION_HOSTS)
        } ?: return@withContext null

        val start = html.indexOf("""class="entry-content""")
        if (start < 0) return@withContext null
        val contentOpenEnd = html.indexOf(">", start)
        if (contentOpenEnd < 0) return@withContext null
        val endCandidates = listOf(
            html.indexOf("""<div class="post-nav""", contentOpenEnd),
            html.indexOf("""<div id="comments"""", contentOpenEnd),
            html.indexOf("</article>", contentOpenEnd)
        ).filter { it > contentOpenEnd }
        val end = endCandidates.minOrNull() ?: (contentOpenEnd + 80000).coerceAtMost(html.length)

        val cleaned = AutoTranslator.preserveInlineImages(
            html.substring(contentOpenEnd + 1, end)
                .replace(Regex("""<span class="post-share-wrap[\s\S]*?</span>\s*</span>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<noscript>[\s\S]*?</noscript>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE), ""),
            "https://darktranslation.com"
        )

        val paragraphs = Regex("""<p[^>]*>([\s\S]*?)</p>|\[\[IMG:[^\]]+\]\]""", RegexOption.IGNORE_CASE)
            .findAll(cleaned)
            .flatMap { m ->
                val raw = m.value
                if (raw.startsWith("[[IMG:")) sequenceOf(raw)
                else {
                    val inner = m.groupValues[1]
                    if (inner.contains("[[IMG:")) {
                        inner.split(Regex("""(?=\[\[IMG:)|(?<=\]\])"""))
                            .asSequence()
                            .map { part ->
                                if (part.startsWith("[[IMG:")) part
                                else decodeHtml(part.replace(Regex("<[^>]+>"), " "))
                            }
                    } else {
                        sequenceOf(decodeHtml(inner.replace(Regex("<[^>]+>"), " ")))
                    }
                }
            }
            .filter { it.isNotBlank() }
            .toList()

        paragraphs.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private suspend fun fetchAkashicAllVolumes(): List<ChapterItem> = coroutineScope {
        val cmPostsTask = async {
            val url = "$WP_API/crimsonmagic.me/posts/?type=post&search=akashic&number=100&order=ASC&order_by=date&fields=ID,title,slug"
            val raw = LiterateCache.cachedApiResponse("wp_cm_akashic_posts", ::isWpListJson) {
                httpGetJson(url)
            }
            parseWpList(
                raw = raw,
                site = "crimsonmagic.me",
                slugFilter = Regex("""^akashic-[1234]-[a-z0-9-]+$|^akashic-records-of-the-bastard-magic.*-chapter-\d+$""", RegexOption.IGNORE_CASE)
            )
        }
        val noPostsTask = async {
            fetchWpCategoryPosts(
                site = "notrans.wordpress.com",
                category = "roku-de-nashi-majutsu-koushi-to-kinki-kyouten-ln",
                excludeSlug = Regex("""^v\d+c$""", RegexOption.IGNORE_CASE)
            )
        }

        val vol1to3 = cmPostsTask.await()
        val vol4 = listOf(
            "4736" to "Akashic Records Vol. 4 · Interlude II",
            "4845" to "Akashic Records Vol. 4 · Chapter 6"
        ).map { (id, t) ->
            t to "$WP_API/crimsonmagic.me/posts/$id?fields=ID,title,content"
        }
        val vol6to7 = noPostsTask.await().map { it.title to (it.externalUrl ?: "") }

        val combined = buildList {
            vol1to3.forEach { add(it.title to (it.externalUrl ?: "")) }
            addAll(vol4)
            addAll(vol6to7)
        }.filter { it.second.isNotBlank() }

        combined.mapIndexed { index, (title, apiUrl) ->
            ChapterItem(
                index + 1,
                cleanAkashicTitle(title),
                "—",
                "12 min read",
                externalUrl = apiUrl
            )
        }
    }

    private fun cleanAkashicTitle(raw: String): String {
        return raw
            .replace(Regex("""^Akashic Records of the Bastard Magic(?:al)? Instructor\s*[:,\-–]?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { raw }
    }

    private fun fetchHigehiroChapters(): List<ChapterItem> {
        val url = "$WP_API/crimsonmagic.me/posts/?type=page&search=Shaved&number=100&order=ASC&order_by=date&fields=ID,title,slug"
        val cacheKey = "wp_cm_higehiro_v1"
        val raw = LiterateCache.cachedApiResponse(cacheKey, ::isWpListJson) {
            httpGetJson(url)
        } ?: return emptyList()
        return parseWpList(raw, "crimsonmagic.me", Regex("""^jk-\d+-[a-z0-9-]+$""", RegexOption.IGNORE_CASE))
    }

    private suspend fun fetchCrimsonPagesBySlug(cacheKey: String, slugRegex: Regex): List<ChapterItem> = coroutineScope {
        val pagesRaw = (1..2).map { page ->
            async {
                val url = "$WP_API/crimsonmagic.me/posts/?type=page&number=100&page=$page&order=ASC&order_by=date&fields=ID,title,slug"
                val pKey = "${cacheKey}_p$page"
                LiterateCache.cachedApiResponse(pKey, ::isWpListJson) { httpGetJson(url) }
            }
        }.awaitAll()
        val allPairs = ArrayList<Pair<String, String>>()
        for (raw in pagesRaw) {
            val parsed = parseWpList(raw, "crimsonmagic.me", slugRegex)
            parsed.forEach { ch ->
                if (!ch.externalUrl.isNullOrBlank()) allPairs.add(ch.title to ch.externalUrl)
            }
        }
        allPairs.mapIndexed { idx, (title, apiUrl) ->
            ChapterItem(idx + 1, title, "—", "10 min read", externalUrl = apiUrl)
        }
    }

    private fun fetchWpCategoryPosts(
        site: String,
        category: String,
        excludeSlug: Regex? = null
    ): List<ChapterItem> {
        val url = "$WP_API/$site/posts/?category=$category&number=100&order=ASC&order_by=date&fields=ID,title,slug"
        val key = "wp_${site}_$category"
        val raw = LiterateCache.cachedApiResponse(key, ::isWpListJson) {
            httpGetJson(url)
        } ?: return emptyList()
        return parseWpList(raw, site, slugFilter = null, excludeSlug = excludeSlug)
    }

    private fun parseWpList(
        raw: String?,
        site: String,
        slugFilter: Regex?,
        excludeSlug: Regex? = null
    ): List<ChapterItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<ChapterItem>()
        try {
            val posts = JSONObject(raw).optJSONArray("posts") ?: return emptyList()
            var num = 1
            for (i in 0 until posts.length()) {
                val obj = posts.optJSONObject(i) ?: continue
                val id = obj.optInt("ID", 0)
                val slug = obj.optString("slug", "").trim()
                if (id <= 0 || slug.isBlank()) continue
                if (slugFilter != null && !slugFilter.matches(slug)) continue
                if (excludeSlug != null && excludeSlug.matches(slug)) continue
                val title = decodeHtml(obj.optString("title", "").trim())
                if (title.isBlank()) continue
                out.add(
                    ChapterItem(
                        num++,
                        title,
                        "—",
                        "10 min read",
                        externalUrl = "$WP_API/$site/posts/$id?fields=ID,title,content"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    suspend fun fetchChapterContent(apiUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "wp_post_body_v3_${LiterateCache.sha256Hex(apiUrl)}"
        val rawJson = LiterateCache.cachedApiResponse(cacheKey, ::isWpPostJson) {
            httpGetJson(apiUrl)
        } ?: return@withContext null

        val contentHtml = try {
            JSONObject(rawJson).optString("content", "")
        } catch (_: Exception) {
            ""
        }
        if (contentHtml.isBlank()) return@withContext null

        val cleaned = AutoTranslator.preserveInlineImages(
            contentHtml
                .replace(Regex("""<noscript>[\s\S]*?</noscript>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE), "")
        )

        val pMatches = Regex("""<p[^>]*>([\s\S]*?)</p>|\[\[IMG:[^\]]+\]\]""", RegexOption.IGNORE_CASE)
            .findAll(cleaned)
            .flatMap { m ->
                val raw = m.value
                if (raw.startsWith("[[IMG:")) sequenceOf(raw)
                else m.groupValues[1]
                    .split(Regex("""(?=\[\[IMG:)|(?<=\]\])"""))
                    .asSequence()
                    .map { part ->
                        if (part.startsWith("[[IMG:")) part
                        else decodeHtml(
                            part.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                                .replace(Regex("<[^>]+>"), " ")
                        )
                    }
            }
            .filter {
                it.length >= 2 &&
                    !it.startsWith("Advertisements", ignoreCase = true) &&
                    !it.startsWith("Share this:", ignoreCase = true)
            }
            .toList()

        if (pMatches.isNotEmpty()) return@withContext pMatches.joinToString("\n\n")

        decodeHtml(
            cleaned
                .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
        ).takeIf { it.length >= 10 }
    }

    private fun decodeHtml(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&#038;", "&")
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&#8211;", "–")
            .replace("&#8212;", "—")
            .replace("&#8230;", "...")
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t]+"), " ")
            .trim()
    }
}
