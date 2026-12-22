package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * English fan-translation providers added 22 Dec 2026 on owner
 * order, endpoints verified live that day:
 *
 * - NovelVibes (novelvibes.com): WordPress, series are categories,
 *   chapters are posts. Premium chapters carry a lock marker in
 *   the title and a "Premium Content / Login to buy access" body;
 *   both are filtered/rejected, never bypassed.
 * - LightNovelsAI (lightnovelsai.com): WordPress categories/posts
 *   for catalog/detail, but the REST content field is the Chinese
 *   raw; the English text only renders in the chapter page HTML
 *   entry-content. Premium chapters show a preview plus a
 *   "PREMIUM chapter" marker and are rejected whole.
 * - LightNovelsTranslations (lightnovelstranslations.com): HTML
 *   browse/detail/chapter pages (posts REST is empty), chapter
 *   body in div.text_story. VIP read-ahead chapters are not
 *   fetched past their lock markers.
 *
 * Requests stay on-demand through providerGet (cached, exact-host
 * allowlist). English text follows the auto-translate setting.
 */
private const val EN_PAGE_SIZE = 24

private fun isLockedEnglishTitle(title: String): Boolean {
    val t = title.lowercase()
    return t.contains("🔐") || t.contains("🔒") ||
        t.contains("[premium]") || t.contains("premium chapter")
}

private fun parseEnglishContent(text: String): String? {
    val lower = text.lowercase()
    if (lower.contains("premium content") ||
        lower.contains("login to buy access") ||
        lower.contains("this is a premium chapter") ||
        lower.contains("subscribe to our premium") ||
        lower.contains("this chapter is locked") ||
        lower.contains("login to read this chapter") ||
        lower.contains("premium chapter") ||
        lower.contains("full chapter released in") ||
        lower.contains("read this chapter early") ||
        lower.contains("ahead of public release")
    ) return null
    return text.takeIf { it.length > 40 }
}

/**
 * Stable chapter number from the source itself (title/slug/URL),
 * never from position in the filtered list: the offline store keys
 * downloads by number, so an earlier chapter unlocking must not
 * renumber the chapters after it.
 */
internal fun englishChapterNumber(title: String, slugOrUrl: String): Int? {
    val chapter = Regex("""chapter[-_ ]?(\d+)""", RegexOption.IGNORE_CASE)
    chapter.find(slugOrUrl)?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    chapter.find(title)?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    Regex("""(?:^|[-_/])(\d+)(?:[-_/]|$)""").findAll(slugOrUrl)
        .lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    return Regex("""(\d+)\s*$""").find(title.trim())
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
}

/** Assign unused numbers: source number first, else unfiltered
 * position (locked chapters counted, so unlocking shifts nothing). */
internal fun stableChapterNumbers(
    candidates: List<Pair<Int?, Int>>
): List<Int> {
    val used = HashSet<Int>()
    return candidates.map { (source, position) ->
        val number = when {
            source != null && source !in used -> source
            position !in used -> position
            else -> (used.maxOrNull() ?: 0) + 1
        }
        used += number
        number
    }
}

/** Shared WordPress category=series / post=chapter provider. */
internal abstract class WpCategoryNovelProvider(
    override val prefix: String,
    override val displayName: String,
    override val hosts: Set<String>,
    protected val base: String,
    private val genericSlugs: Set<String>
) : NovelProvider {
    override val needsTranslation = true
    private val lang = "English ($displayName)"

    protected abstract fun chapterUrl(slug: String, link: String): String
    protected abstract suspend fun fetchChapterBody(url: String): String?

    private suspend fun fetchCategories(): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        while (page <= 5) {
            val url = "$base/wp-json/wp/v2/categories?per_page=100" +
                "&page=$page&orderby=count&order=desc" +
                "&_fields=id,name,slug,count,parent"
            val raw = providerGet(
                "${prefix}categories_$page", url, hosts, jsonArrayValidator()
            ) ?: break
            val rawCount = runCatching { JSONArray(raw).length() }
                .getOrDefault(0)
            out.addAll(parseCategories(raw))
            if (rawCount < 100) break
            page++
        }
        return out
    }

    internal fun parseCategories(raw: String): List<JSONObject> {
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slug = obj.optString("slug")
            if (slug in genericSlugs) continue
            if (slug.isNotEmpty() && slug.all { it.isDigit() }) continue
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
            language = lang
        )
    }

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val categories = fetchCategories()
        val filtered = if (query.isBlank()) categories else categories.filter {
            it.optString("name").contains(query, ignoreCase = true)
        }
        val novels = filtered
            .drop((p - 1) * EN_PAGE_SIZE)
            .take(EN_PAGE_SIZE)
            .mapNotNull { categoryToNovel(it) }
        return NovelPage(novels, filtered.size > p * EN_PAGE_SIZE)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        val categoryId = slug.toIntOrNull() ?: return null
        val category = fetchCategories()
            .firstOrNull { it.optInt("id") == categoryId } ?: return null
        val baseNovel = categoryToNovel(category) ?: return null
        val posts = ArrayList<EnPost>()
        var cover = ""
        var coverTried = false
        var page = 1
        while (page <= 10) {
            val url = "$base/wp-json/wp/v2/posts?categories=$categoryId" +
                "&per_page=100&page=$page&orderby=date&order=asc" +
                "&_fields=id,slug,title,link,featured_media"
            val result = providerGetResult(
                "${prefix}detail_${categoryId}_$page", url, hosts,
                jsonArrayValidator()
            )
            val raw = result.body
            if (raw == null) {
                // WordPress answers a page past the end with HTTP
                // 400 (exact multiple of 100 posts): that is the
                // end of the list. Any other failure must stay
                // retryable instead of installing a partial list
                // as complete.
                if (page > 1 && result.httpCode == 400) break
                return null
            }
            val rawCount = runCatching { JSONArray(raw).length() }
                .getOrDefault(0)
            if (rawCount == 0) break
            posts.addAll(parsePosts(raw))
            if (rawCount < 100) break
            page++
        }
        val visible = posts.withIndex()
            .filter { !isLockedEnglishTitle(it.value.title) }
        val numbers = stableChapterNumbers(visible.map { (index, post) ->
            englishChapterNumber(post.title, post.slug) to index + 1
        })
        val chapters = visible.mapIndexed { i, (_, post) ->
            if (!coverTried && post.featuredMedia > 0) {
                coverTried = true
                cover = fetchCover(post.featuredMedia)
            }
            ChapterItem(
                number = numbers[i],
                title = post.title,
                postId = post.id.takeIf { it > 0 },
                externalUrl = chapterUrl(post.slug, post.link)
            )
        }
        if (chapters.isEmpty()) return baseNovel
        return baseNovel.copy(
            coverUrl = cover,
            chapters = chapters.size,
            chaptersList = chapters
        )
    }

    private suspend fun fetchCover(mediaId: Int): String {
        val url = "$base/wp-json/wp/v2/media/$mediaId?_fields=source_url"
        val raw = providerGet("${prefix}media_$mediaId", url, hosts) {
            ProviderPayload.isJsonObject(it, "source_url")
        } ?: return ""
        return runCatching { JSONObject(raw).optString("source_url") }
            .getOrDefault("")
    }

    override suspend fun fetchContent(url: String): String? =
        fetchChapterBody(url)?.let(::parseEnglishContent)

    internal data class EnPost(
        val id: Int,
        val slug: String,
        val title: String,
        val link: String,
        val featuredMedia: Int
    )

    internal fun parsePosts(raw: String): List<EnPost> {
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<EnPost>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slug = obj.optString("slug")
            val title = htmlText(
                obj.optJSONObject("title")?.optString("rendered").orEmpty()
            )
            if (slug.isBlank() || title.isBlank()) continue
            out.add(
                EnPost(
                    obj.optInt("id", 0),
                    slug, title, obj.optString("link"),
                    obj.optInt("featured_media", 0)
                )
            )
        }
        return out
    }
}

internal object NovelVibesApi : WpCategoryNovelProvider(
    prefix = "nv_",
    displayName = "NovelVibes",
    hosts = setOf("novelvibes.com", "www.novelvibes.com"),
    base = "https://novelvibes.com",
    genericSlugs = setOf(
        "blog", "uncategorized", "announcements", "novel", "novels",
        "light-novel", "web-novel", "ongoing", "completed", "hiatus",
        "romance", "fantasy", "action", "drama", "comedy", "mature"
    )
) {
    override fun chapterUrl(slug: String, link: String): String =
        "$base/wp-json/wp/v2/posts?slug=${encodeQuery(slug)}"

    override suspend fun fetchChapterBody(url: String): String? {
        val raw = providerGet(
            "nv_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            jsonArrayValidator()
        ) ?: return null
        return parseRestContent(raw)
    }

    internal fun parseRestContent(raw: String): String? {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val post = arr.optJSONObject(0) ?: return null
        val title = htmlText(
            post.optJSONObject("title")?.optString("rendered").orEmpty()
        )
        if (isLockedEnglishTitle(title)) return null
        val html = post.optJSONObject("content")
            ?.optString("rendered").orEmpty()
        if (html.isBlank()) return null
        return parseEnglishContent(htmlParagraphs(html))
    }
}

internal object LightNovelsAiApi : WpCategoryNovelProvider(
    prefix = "lnai_",
    displayName = "LightNovelsAI",
    hosts = setOf("lightnovelsai.com", "www.lightnovelsai.com"),
    base = "https://lightnovelsai.com",
    genericSlugs = setOf(
        "blog", "uncategorized", "announcements", "novel", "novels",
        "light-novel", "web-novel", "ongoing", "completed", "hiatus",
        "romance", "fantasy", "action", "drama", "comedy", "mature"
    )
) {
    // English text renders only in the chapter page HTML; the REST
    // content field is the untranslated raw.
    override fun chapterUrl(slug: String, link: String): String =
        link.ifBlank { "$base/$slug/" }

    override suspend fun fetchChapterBody(url: String): String? {
        val html = providerGet(
            "lnai_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("entry-content")
        ) ?: return null
        return parseHtmlContent(html)
    }

    internal fun parseHtmlContent(html: String): String? {
        val body = scopedHtml(
            html,
            Regex("""<div[^>]*class="[^"]*entry-content[^"]*"[^>]*>""",
                RegexOption.IGNORE_CASE),
            "div"
        ) ?: return null
        return parseEnglishContent(htmlParagraphs(body))
    }
}

internal object LightNovelsTranslationsApi : NovelProvider {
    override val prefix = "lnt_"
    override val displayName = "LightNovelsTranslations"
    override val hosts = setOf(
        "lightnovelstranslations.com", "www.lightnovelstranslations.com"
    )
    override val needsTranslation = true
    private const val BASE = "https://lightnovelstranslations.com"
    private const val LANG = "English (LightNovelsTranslations)"

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        if (page > 1) return NovelPage(emptyList(), false)
        val html = providerGet(
            "lnt_browse", "$BASE/browse/", hosts,
            htmlValidator("/novel/")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
            .filter { query.isBlank() || it.title.contains(query, true) }
        return NovelPage(novels, false)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!isPathSafeToken(slug)) return null
        val html = providerGet(
            "lnt_detail_$slug", "$BASE/novel/$slug/", hosts,
            htmlValidator("og:title")
        ) ?: return null
        return parseDetail(slug, html)
    }

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "lnt_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("text_story")
        ) ?: return null
        return parseContent(html)
    }

    internal fun parseCatalog(html: String): List<Novel> {
        val link = Regex(
            """<a[^>]+href="https://lightnovelstranslations\.com/novel/([a-z0-9][a-z0-9\-_]*)/"[^>]*>([\s\S]{0,600}?)</a>""",
            RegexOption.IGNORE_CASE
        )
        return link.findAll(html).mapNotNull { m ->
            val slug = m.groupValues[1]
            val inner = m.groupValues[2]
            val title = Regex("""alt="([^"]+)"""").find(inner)
                ?.groupValues?.get(1)?.let(::htmlText)
                ?.ifBlank { null }
                ?: htmlText(inner).ifBlank { null }
                ?: return@mapNotNull null
            val cover = Regex("""<img[^>]+src="([^"]+)"""")
                .find(inner)?.groupValues?.get(1).orEmpty()
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                language = LANG
            )
        }.distinctBy { it.id }.toList()
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val title = Regex("""<meta property="og:title" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        if (title.isBlank()) return null
        val cover = Regex("""<meta property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1).orEmpty()
        // TOC items carry lock/unlock class (verified live 22 Dec
        // 2026): VIP read-ahead chapters are class "lock" and are
        // excluded; latest-release links elsewhere duplicate and
        // reorder chapters, so only TOC items count.
        val tocItems = Regex(
            """<li id="lnt-chapter-\d+"[^>]*class="([^"]*)"[^>]*>""" +
                """[\s\S]{0,400}?<a href="([^"]+)"(?: title="([^"]*)")?""",
            RegexOption.IGNORE_CASE
        ).findAll(html).toList()
        val chapters = if (tocItems.isNotEmpty()) {
            val visible = tocItems.withIndex().filter { (_, item) ->
                "lock" !in item.groupValues[1].split(" ")
            }
            val numbers = stableChapterNumbers(visible.map { (index, item) ->
                val title = htmlText(item.groupValues[3])
                englishChapterNumber(title, item.groupValues[2]) to index + 1
            })
            visible.mapIndexed { i, (_, item) ->
                ChapterItem(
                    number = numbers[i],
                    title = htmlText(item.groupValues[3])
                        .ifBlank { "Chapter ${numbers[i]}" },
                    externalUrl = item.groupValues[2]
                )
            }
        } else {
            val urls = Regex(
                """href="(https://lightnovelstranslations\.com/novel/${Regex.escape(slug)}/[^"?#]+)"""",
                RegexOption.IGNORE_CASE
            ).findAll(html)
                .map { it.groupValues[1] }
                .filter { !it.endsWith("/feed/") }
                .distinct()
                .toList()
            val numbers = stableChapterNumbers(urls.mapIndexed { index, url ->
                englishChapterNumber("", url) to index + 1
            })
            urls.mapIndexed { index, url ->
                ChapterItem(
                    number = numbers[index],
                    title = "Chapter ${numbers[index]}",
                    externalUrl = url
                )
            }
        }
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            chapters = chapters.size,
            language = LANG,
            chaptersList = chapters
        )
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(
            html,
            Regex("""<div[^>]*class="[^"]*text_story[^"]*"[^>]*>""",
                RegexOption.IGNORE_CASE),
            "div"
        ) ?: return null
        return parseEnglishContent(htmlParagraphs(body))
    }
}
