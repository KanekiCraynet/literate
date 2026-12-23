package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * RueNovel (ruenovel.site; the ruerenovel spelling is NXDOMAIN),
 * WordPress verified live 22 Dec 2026. Series are WP categories,
 * chapters are posts in the category. The plain _fields parameter
 * trips their WAF; the _fields[] form passes and keeps payloads
 * light. HTML pages sit behind an interstitial from datacenter IPs,
 * so everything goes through WP REST. Sister host luinovel.site
 * served the interstitial on every path checked 22 Dec 2026 and is
 * deliberately not a host. When WP REST itself times out, the RSS
 * feed (verified live that day) is the catalog/detail fallback;
 * chapter bodies still resolve through WP REST by post slug.
 */
internal object RueNovelApi : NovelProvider {
    override val prefix = "rue_"
    override val displayName = "RueNovel"
    override val hosts = setOf("ruenovel.site", "www.ruenovel.site")
    private const val BASE = "https://ruenovel.site"
    private const val LANG = "Bahasa Indonesia (RueNovel)"
    private const val PAGE_SIZE = 24

    // Category slugs that are shelves, not series.
    private val genericSlugs = setOf(
        "manga", "light-novel", "ongoing", "completed", "complete",
        "tamat", "web-novel", "novel", "uncategorized", "drop",
        "hiatus"
    )

    /** Series landing post ("<Series> Bahasa Indonesia Light
     * Novel"): first post of every series (5/5 sampled live
     * 23 Dec 2026), synopsis + PRO list, not a chapter. */
    internal fun isLandingTitle(title: String): Boolean {
        val t = title.lowercase()
        return t.contains("bahasa indonesia") &&
            !Regex("(?<![a-z])(chapter|bab)(?![a-z])")
                .containsMatchIn(t)
    }

    private fun fields(vararg names: String): String =
        names.joinToString("&") { "_fields%5B%5D=$it" }

    private suspend fun fetchCategories(): List<JSONObject> {
        val url = "$BASE/wp-json/wp/v2/categories?per_page=100" +
            "&orderby=count&order=desc&" +
            fields("id", "name", "slug", "count")
        val raw = providerGet("rue_categories", url, hosts, jsonArrayValidator())
            ?: return emptyList()
        return parseCategories(raw)
    }

    internal fun parseCategories(raw: String): List<JSONObject> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slug = obj.optString("slug")
            if (slug in genericSlugs) continue
            if (slug.all { it.isDigit() }) continue // year shelves
            // count 1 is landing-only: no readable chapter.
            if (obj.optInt("count", 0) < 2) continue
            out.add(obj)
        }
        return out
    }

    private fun categoryToNovel(obj: JSONObject): Novel? {
        val id = obj.optInt("id", 0)
        val name = htmlText(obj.optString("name"))
        if (id <= 0 || name.isBlank()) return null
        return providerNovel(
            this, id.toString(), name,
            // Category count includes the landing post.
            chapters = (obj.optInt("count", 0) - 1).coerceAtLeast(0),
            language = LANG
        )
    }

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val categories = fetchCategories()
        if (categories.isEmpty()) return fetchCatalogRss(p, query)
        val filtered = if (query.isBlank()) categories else categories.filter {
            it.optString("name").contains(query, ignoreCase = true)
        }
        val novels = filtered
            .drop((p - 1) * PAGE_SIZE)
            .take(PAGE_SIZE)
            .mapNotNull { categoryToNovel(it) }
        return NovelPage(novels, filtered.size > p * PAGE_SIZE)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (slug.startsWith("rss:")) {
            return fetchDetailRss(slug.removePrefix("rss:"))
        }
        // slug is the WP category id.
        val categoryId = slug.toIntOrNull() ?: return null
        val category = fetchCategories()
            .firstOrNull { it.optInt("id") == categoryId } ?: return null
        val base = categoryToNovel(category) ?: return null
        val chapters = ArrayList<ChapterItem>()
        var cover = ""
        var page = 1
        while (page <= 10) {
            val url = "$BASE/wp-json/wp/v2/posts?categories=$categoryId" +
                "&per_page=100&page=$page&orderby=date&order=asc&" +
                fields("id", "slug", "title", "link", "featured_media")
            val raw = providerGet(
                "rue_detail_${categoryId}_$page", url, hosts,
                jsonArrayValidator()
            ) ?: return if (page == 1) base else null
            val parsed = parsePosts(raw)
            if (parsed.isEmpty()) break
            for (post in parsed) {
                if (cover.isBlank() && post.featuredMedia > 0) {
                    cover = fetchCover(post.featuredMedia)
                }
                if (isLockedTitle(post.title) ||
                    isLandingTitle(post.title)
                ) continue
                chapters.add(
                    ChapterItem(
                        number = chapters.size + 1,
                        title = post.title,
                        externalUrl = "$BASE/wp-json/wp/v2/posts?slug=${post.slug}"
                    )
                )
            }
            if (parsed.size < 100) break
            page++
        }
        if (chapters.isEmpty()) return base
        return base.copy(
            coverUrl = cover,
            chapters = chapters.size,
            chaptersList = chapters
        )
    }


    // --- RSS fallback (WP REST unreachable) ---

    internal data class RssItem(
        val title: String,
        val link: String,
        val categories: List<String>
    )

    internal fun parseRss(raw: String): List<RssItem> {
        return Regex("<item>([\\s\\S]*?)</item>").findAll(raw).mapNotNull { m ->
            val item = m.groupValues[1]
            fun tag(name: String): String = Regex(
                "<$name>(?:<!\\[CDATA\\[)?([\\s\\S]*?)(?:\\]\\]>)?</$name>"
            ).find(item)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
            val title = tag("title")
            val link = tag("link")
            if (title.isBlank() || link.isBlank()) return@mapNotNull null
            val cats = Regex(
                "<category>(?:<!\\[CDATA\\[)?([\\s\\S]*?)(?:\\]\\]>)?</category>"
            ).findAll(item).map { htmlText(it.groupValues[1]) }
                .filter { it.isNotBlank() && it.lowercase().replace(" ", "-") !in genericSlugs }
                .toList()
            RssItem(title, link, cats)
        }.toList()
    }

    private suspend fun fetchRss(): List<RssItem> {
        val raw = providerGet("rue_rss", "$BASE/feed/", hosts) {
            it.contains("<rss") && it.contains("<item>")
        } ?: return emptyList()
        return parseRss(raw)
    }

    private suspend fun fetchCatalogRss(page: Int, query: String): NovelPage {
        if (page > 1) return NovelPage(emptyList(), false)
        val series = LinkedHashMap<String, Int>()
        for (item in fetchRss()) {
            for (cat in item.categories) {
                series[cat] = (series[cat] ?: 0) + 1
            }
        }
        val novels = series.entries
            .filter { query.isBlank() || it.key.contains(query, true) }
            .map { (name, count) ->
                providerNovel(
                    this, "rss:$name", name,
                    chapters = count, language = LANG
                )
            }
        return NovelPage(novels, false)
    }

    private suspend fun fetchDetailRss(name: String): Novel? {
        if (name.isBlank()) return null
        val items = fetchRss()
            .filter {
                name in it.categories && !isLockedTitle(it.title) &&
                    !isLandingTitle(it.title)
            }
            .reversed()
        if (items.isEmpty()) return null
        val chapters = items.mapIndexed { index, item ->
            val postSlug = item.link.trimEnd('/').substringAfterLast('/')
            ChapterItem(
                number = index + 1,
                title = item.title,
                externalUrl = "$BASE/wp-json/wp/v2/posts?slug=$postSlug"
            )
        }
        return providerNovel(
            this, "rss:$name", name,
            chapters = chapters.size, language = LANG,
            chaptersList = chapters
        )
    }

    private suspend fun fetchCover(mediaId: Int): String {
        val url = "$BASE/wp-json/wp/v2/media/$mediaId?" +
            fields("source_url")
        val raw = providerGet(
            "rue_media_$mediaId", url, hosts
        ) { ProviderPayload.isJsonObjectField(it, "source_url") }
            ?: return ""
        return runCatching { JSONObject(raw).optString("source_url") }
            .getOrDefault("")
    }

    override suspend fun fetchContent(url: String): String? {
        val raw = providerGet(
            "rue_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            jsonArrayValidator()
        ) ?: return null
        return parseContent(raw)
    }

    internal data class RuePost(
        val slug: String,
        val title: String,
        val featuredMedia: Int
    )

    internal fun parsePosts(raw: String): List<RuePost> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RuePost>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slug = obj.optString("slug")
            val title = htmlText(
                obj.optJSONObject("title")?.optString("rendered").orEmpty()
            )
            if (slug.isBlank() || title.isBlank()) continue
            out.add(RuePost(slug, title, obj.optInt("featured_media", 0)))
        }
        return out
    }

    internal fun isLockedTitle(title: String): Boolean {
        val t = title.lowercase()
        return t.contains("[pro]") || t.contains("pro chapter") ||
            t.contains("🔒")
    }

    internal fun parseContent(raw: String): String? {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val post = arr.optJSONObject(0) ?: return null
        val html = post.optJSONObject("content")
            ?.optString("rendered").orEmpty()
        if (html.isBlank()) return null
        val text = htmlParagraphs(html)
        val lower = text.lowercase()
        if (lower.contains("konten ini terkunci") ||
            lower.contains("khusus member pro") ||
            lower.contains("login untuk membaca")
        ) return null
        return text.takeIf { it.length > 40 }
    }
}
