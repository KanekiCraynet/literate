package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * RueNovel (ruenovel.site; the ruerenovel spelling is NXDOMAIN),
 * WordPress verified live 22 Dec 2026. Series are WP categories,
 * chapters are posts in the category. The plain _fields parameter
 * trips their WAF; the _fields[] form passes and keeps payloads
 * light. HTML pages sit behind an interstitial from datacenter IPs,
 * so everything goes through WP REST.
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
        "manga", "light-novel", "ongoing", "completed", "tamat",
        "web-novel", "novel", "uncategorized", "drop", "hiatus"
    )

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
            if (obj.optInt("count", 0) <= 0) continue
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
            chapters = obj.optInt("count", 0),
            language = LANG
        )
    }

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val categories = fetchCategories()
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
            ) ?: break
            val parsed = parsePosts(raw)
            if (parsed.isEmpty()) break
            for (post in parsed) {
                if (isLockedTitle(post.title)) continue
                chapters.add(
                    ChapterItem(
                        number = chapters.size + 1,
                        title = post.title,
                        externalUrl = "$BASE/wp-json/wp/v2/posts?slug=${post.slug}"
                    )
                )
                if (cover.isBlank() && post.featuredMedia > 0) {
                    cover = fetchCover(post.featuredMedia)
                }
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
