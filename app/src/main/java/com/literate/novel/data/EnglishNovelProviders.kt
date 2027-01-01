package com.literate.novel.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

    /** Extra detail fields + premium-body detection. NovelVibes
     * premium chapters carry no lock marker in the title, but
     * the REST excerpt is the paywall text itself (verified
     * 23 Dec 2026: 166/166 premium at a series tail). */
    protected open val detailExtraFields: String = ""
    protected open fun isPremiumBody(post: JSONObject): Boolean = false

    /**
     * All series categories. NovelVibes carries 1,608
     * categories = 17 pages; sequential fetch measured 24.7s
     * cold, past the 12s catalog timeout, so the provider
     * vanished (audit 23 Dec 2026). Pages now fetch 6-way
     * parallel (measured ~2.2s for 16 pages from InstaBox)
     * and search uses the WP server-side category search
     * instead of walking every page.
     */
    private suspend fun fetchCategories(
        query: String = ""
    ): List<JSONObject> {
        if (query.isNotBlank()) {
            val url = "$base/wp-json/wp/v2/categories?per_page=100" +
                "&search=${encodeQuery(query)}" +
                "&_fields=id,name,slug,count,parent"
            val raw = providerGet(
                "${prefix}catsearch_${query.hashCode()}",
                url, hosts, jsonArrayValidator()
            ) ?: return emptyList()
            return parseCategories(raw)
        }
        // First page tells whether more exist; the rest go
        // parallel. A failed later page keeps what arrived
        // rather than emptying the catalog.
        val first = fetchCategoryPage(1) ?: return emptyList()
        if (first.second < 100) return first.first
        val semaphore = Semaphore(6)
        val rest = coroutineScope {
            (2..20).map { page ->
                async {
                    semaphore.withPermit { fetchCategoryPage(page) }
                }
            }.map { it.await() }
        }
        val out = ArrayList(first.first)
        for (pageResult in rest) {
            // Keep every page that arrived; a failed page
            // (transient or past-the-end) never discards
            // later successful pages.
            if (pageResult == null) continue
            out.addAll(pageResult.first)
            if (pageResult.second < 100) break
        }
        return out
    }

    /** Parsed categories + raw count (page-full signal). */
    private suspend fun fetchCategoryPage(
        page: Int
    ): Pair<List<JSONObject>, Int>? {
        val url = "$base/wp-json/wp/v2/categories?per_page=100" +
            "&page=$page&orderby=count&order=desc" +
            "&_fields=id,name,slug,count,parent"
        val raw = providerGet(
            "${prefix}categories_$page", url, hosts,
            jsonArrayValidator()
        ) ?: return null
        val rawCount = runCatching { JSONArray(raw).length() }
            .getOrDefault(0)
        return parseCategories(raw) to rawCount
    }

    /** Series-page metadata: cover, genres, author, synopsis,
     * status, year. featured_media=0 on every sampled
     * NovelVibes/LNAI post and category description is empty,
     * so REST never had any of it. The /category/ archive has
     * no series block either: its first imgseries is the
     * sidebar Popular list, so the old parse handed every
     * title Popular #1's cover/genres/adult flag (verified
     * live 1 Jan 2027). The /series/{slug}/ page (same slug
     * as the category on both sites) carries sertoinfo with
     * all of it. Cached like every provider GET. */
    internal data class CategoryMeta(
        val coverUrl: String,
        val genres: List<String>,
        val author: String = "",
        val synopsis: String = "",
        val status: String = STATUS_UNKNOWN,
        val year: Int = 0,
        val isAdult: Boolean = false
    )

    private suspend fun fetchCategoryMeta(slug: String): CategoryMeta {
        if (slug.isBlank()) return CategoryMeta("", emptyList())
        val html = providerGet(
            "${prefix}seriesmeta_$slug", "$base/series/$slug/",
            hosts, htmlValidator("class=\"sertoinfo\"")
        ) ?: return CategoryMeta("", emptyList())
        return parseCategoryMeta(html)
    }

    internal fun parseCategoryMeta(html: String): CategoryMeta {
        // Class attribute, not bare name: the theme CSS also
        // contains .sertoinfo, far above the real block.
        val infoStart = html.indexOf("class=\"sertoinfo\"")
        if (infoStart < 0) {
            // Legacy imgseries block shape (pre-series-page
            // fixtures); live category archives must never be
            // fed here, their imgseries is the sidebar.
            val start = html.indexOf("imgseries")
            val block = if (start >= 0) {
                html.substring(
                    start, (start + 6000).coerceAtMost(html.length)
                )
            } else html
            val cover = Regex("""<img[^>]+src="([^"]+)"""")
                .findAll(block).map { it.groupValues[1] }
                .firstOrNull {
                    it.contains("/uploads/") &&
                        !it.contains("logo", true) &&
                        !it.contains("loading", true)
                }.orEmpty()
            val genres = Regex(
                """href="[^"]*/genre/[^"/]+/"[^>]*>([^<]+)</a>"""
            ).findAll(block).map { htmlText(it.groupValues[1]) }
                .filter { it.isNotBlank() }.distinct().toList()
            return CategoryMeta(
                absoluteUrl(base, cover), normalizeGenres(genres),
                isAdult = hasAdultGenre(genres)
            )
        }
        // Scope to the series header: the sidebar Popular list
        // further down carries other titles' genres/covers.
        val block = html.substring(
            (infoStart - 3000).coerceAtLeast(0),
            (infoStart + 9000).coerceAtMost(html.length)
        )
        val cover = Regex(
            """<img[^>]+src="([^"]+)"[^>]*attachment-post-thumbnail"""
        ).find(block)?.groupValues?.get(1)
            ?: Regex("""<meta property="og:image" content="([^"]+)"""")
                .find(html)?.groupValues?.get(1).orEmpty()
        val statusText = Regex(
            """sertostat">\s*<span[^>]*>([^<]+)</span>"""
        ).find(block)?.groupValues?.get(1)?.trim().orEmpty()
        fun serField(name: String): String = Regex(
            """sername">$name</span><span class="serval">""" +
                """(?:<a[^>]*>)?([^<]+)"""
        ).find(block)?.groupValues?.get(1)
            ?.let(::htmlText).orEmpty()
        val synopsis = scopedHtml(
            block,
            Regex("""<div[^>]*class="sersys entry-content"[^>]*>"""),
            "div"
        )?.let { htmlParagraphs(it) }.orEmpty()
        val genreBlock = Regex(
            """sertogenre">([\s\S]*?)</div>"""
        ).find(block)?.groupValues?.get(1).orEmpty()
        val genres = Regex(""">([^<]+)</a>""")
            .findAll(genreBlock).map { htmlText(it.groupValues[1]) }
            .filter { it.isNotBlank() }.distinct().toList()
        return CategoryMeta(
            coverUrl = absoluteUrl(base, cover),
            genres = normalizeGenres(genres),
            author = serField("Author"),
            synopsis = synopsis,
            status = when {
                statusText.equals("Ongoing", true) -> "Ongoing"
                statusText.equals("Completed", true) -> "Completed"
                statusText.equals("Hiatus", true) -> "Hiatus"
                else -> STATUS_UNKNOWN
            },
            year = serField("Released")
                .filter { it.isDigit() }.take(4).toIntOrNull() ?: 0,
            // Adult check on the raw list: the 6-genre cap can
            // push Mature out of the displayed genres.
            isAdult = hasAdultGenre(genres)
        )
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

    private fun categoryToNovel(
        obj: JSONObject,
        meta: CategoryMeta = CategoryMeta("", emptyList())
    ): Novel? {
        val id = obj.optInt("id", 0)
        val name = htmlText(obj.optString("name"))
        if (id <= 0 || name.isBlank()) return null
        return providerNovel(
            this, id.toString(), name,
            coverUrl = meta.coverUrl,
            status = meta.status,
            chapters = obj.optInt("count", 0),
            genres = meta.genres,
            author = meta.author,
            language = lang,
            synopsis = meta.synopsis,
            releaseYear = meta.year,
            isAdult = meta.isAdult || hasAdultGenre(meta.genres)
        )
    }

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val categories = fetchCategories(query)
        val filtered = if (query.isBlank()) categories
        else categories.filter {
            it.optString("name").contains(query, ignoreCase = true)
        }
        val slice = filtered
            .drop((p - 1) * EN_PAGE_SIZE)
            .take(EN_PAGE_SIZE)
        // Enrich the visible slice with category-page cover +
        // genres, bounded parallel; cached after first load.
        val semaphore = Semaphore(8)
        val novels = coroutineScope {
            slice.map { obj ->
                async {
                    semaphore.withPermit {
                        val meta = fetchCategoryMeta(
                            obj.optString("slug")
                        )
                        categoryToNovel(obj, meta)
                    }
                }
            }.mapNotNull { it.await() }
        }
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
        // Safety cap only (10,000 posts + one past-the-end
        // confirmation page); a full page beyond that means the
        // list is unconfirmed, not complete.
        while (page <= 101) {
            // categories carries the status/adult signal: posts
            // also sit in ongoing/completed/hiatus/mature
            // categories, which the old _fields dropped, so
            // status stayed Unknown and mature titles unflagged.
            val url = "$base/wp-json/wp/v2/posts?categories=$categoryId" +
                "&per_page=100&page=$page&orderby=date&order=asc" +
                "&_fields=id,slug,title,link,featured_media,categories" +
                detailExtraFields
            val result = providerGetResult(
                "${prefix}detail_v3_${categoryId}_$page", url, hosts,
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
        if (page > 101) return null
        val meta = fetchCategoryMeta(category.optString("slug"))
        val (postStatus, postAdult) = statusFromCategories(
            posts, fetchStatusCategories()
        )
        // Series-page meta + post categories fill what the
        // category-only base novel never had; post status is
        // the fresher signal, series page is the fallback.
        val enriched = baseNovel.copy(
            coverUrl = meta.coverUrl.ifBlank { baseNovel.coverUrl },
            status = if (postStatus != STATUS_UNKNOWN) {
                postStatus
            } else meta.status,
            genres = meta.genres.ifEmpty { baseNovel.genres },
            author = meta.author.ifBlank { baseNovel.author },
            synopsis = meta.synopsis.ifBlank { baseNovel.synopsis },
            releaseYear = if (meta.year > 0) meta.year
            else baseNovel.releaseYear,
            isAdult = baseNovel.isAdult || meta.isAdult ||
                postAdult || hasAdultGenre(meta.genres)
        )
        val readable = visiblePostsWithNumbers(posts)
        val lockedPosts = posts.filter {
            it.slug.isNotBlank() && it.title.isNotBlank() &&
                (it.premiumBody || isLockedEnglishTitle(it.title))
        }
        // Source numbers as progress keys for readable and
        // locked alike (Silver Dragon source 29..361, not
        // positional 1..333; owner decision 23 Dec 2026).
        val allTitles = posts.map { it.title }
        val allSlugs = posts.map { it.slug }
        val numbered = assignSourceNumbers(allTitles, allSlugs)
        val numberByPost = posts.mapIndexed { i, post ->
            post to numbered.numbers[i]
        }.toMap()
        val chapters = readable.map { (_, post) ->
            if (!coverTried && post.featuredMedia > 0) {
                coverTried = true
                cover = fetchCover(post.featuredMedia)
            }
            ChapterItem(
                number = numberByPost[post] ?: 0,
                title = post.title,
                postId = post.id.takeIf { it > 0 },
                externalUrl = chapterUrl(post.slug, post.link)
            )
        }
        val lockedChapters = lockedPosts.map { post ->
            ChapterItem(
                number = numberByPost[post] ?: 0,
                title = post.title,
                postId = post.id.takeIf { it > 0 },
                externalUrl = chapterUrl(post.slug, post.link),
                locked = true,
                lockedLabel = "Premium di $displayName"
            )
        }
        if (chapters.isEmpty() && lockedChapters.isEmpty()) {
            return enriched
        }
        return enriched.copy(
            coverUrl = cover.ifBlank { enriched.coverUrl },
            // Detail count = readable chapters; catalog count
            // included premium posts (866 vs 478 readable).
            chapters = chapters.size,
            chaptersList = chapters,
            lockedChapters = lockedChapters,
            chapterNote = lockedNote(chapters, lockedChapters),
            volumeEncodedChapters = numbered.volumeEncoded
        )
    }

    /** Gap/premium marker text: where the readable list stops
     * or has holes because of premium chapters. */
    internal fun lockedNote(
        readable: List<ChapterItem>,
        locked: List<ChapterItem>
    ): String {
        if (locked.isEmpty()) return premiumUnknownNote()
        val firstLocked = locked.minOf { it.number }
        val lastLocked = locked.maxOf { it.number }
        val lastReadable = readable.maxOfOrNull { it.number } ?: 0
        return if (firstLocked > lastReadable) {
            "Chapter $firstLocked-$lastLocked premium di " +
                "$displayName, tidak termasuk daftar baca."
        } else {
            "${locked.size} chapter premium di $displayName " +
                "dilewati (mulai chapter $firstLocked)."
        }
    }

    /** LightNovelsAI premium has no lawful detail signal
     * (title/slug/excerpt/class_list/meta/category HTML all
     * checked 23 Dec 2026; REST acf is paywall bypass and
     * banned), so the list warns instead of promising. */
    protected open fun premiumUnknownNote(): String = ""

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

    /** Visible posts with their 1-based position in the full
     * list (locked posts keep occupying their number). */
    internal fun visiblePostsWithNumbers(
        posts: List<EnPost>
    ): List<Pair<Int, EnPost>> =
        posts.mapIndexedNotNull { i, post ->
            if (post.slug.isBlank() || post.title.isBlank() ||
                post.premiumBody ||
                isLockedEnglishTitle(post.title)
            ) null else (i + 1) to post
        }

    /** Ids of the status/adult categories (ongoing, completed,
     * hiatus, mature), one small cached lookup shared by every
     * detail. Empty when the site has none of them; the
     * series-page status then carries the detail. */
    private suspend fun fetchStatusCategories(): Map<Int, String> {
        val url = "$base/wp-json/wp/v2/categories" +
            "?slug=ongoing,completed,hiatus,mature" +
            "&_fields=id,slug"
        val raw = providerGet(
            "${prefix}statuscats", url, hosts, jsonArrayValidator()
        ) ?: return emptyMap()
        return parseStatusCategories(raw)
    }

    internal fun parseStatusCategories(
        raw: String
    ): Map<Int, String> {
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: return emptyMap()
        val out = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optInt("id", 0)
            val slug = obj.optString("slug")
            if (id > 0 && slug.isNotBlank()) out[id] = slug
        }
        return out
    }

    /** (status, isAdult) from posts' category ids. Status
     * comes from the newest post carrying one (posts arrive
     * oldest-first; a finished series' early posts may still
     * say ongoing). Any mature post flags the title adult. */
    internal fun statusFromCategories(
        posts: List<EnPost>,
        slugById: Map<Int, String>
    ): Pair<String, Boolean> {
        var status = STATUS_UNKNOWN
        var adult = false
        for (post in posts) {
            for (id in post.categories) {
                when (slugById[id]) {
                    "ongoing" -> status = "Ongoing"
                    "completed" -> status = "Completed"
                    "hiatus" -> status = "Hiatus"
                    "mature" -> adult = true
                }
            }
        }
        return status to adult
    }

    internal data class EnPost(
        val id: Int,
        val slug: String,
        val title: String,
        val link: String,
        val featuredMedia: Int,
        val premiumBody: Boolean = false,
        val categories: List<Int> = emptyList()
    )

    internal fun parsePosts(raw: String): List<EnPost> {
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<EnPost>()
        for (i in 0 until arr.length()) {
            // Blank/malformed posts stay as placeholders: dropping
            // them would renumber every later chapter.
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                out.add(EnPost(0, "", "", "", 0))
                continue
            }
            val premium = isPremiumBody(obj)
            val slug = obj.optString("slug")
            val title = htmlText(
                obj.optJSONObject("title")?.optString("rendered").orEmpty()
            )
            val categories = obj.optJSONArray("categories")
                ?.let { arr ->
                    (0 until arr.length()).map { arr.optInt(it, 0) }
                        .filter { it > 0 }
                }.orEmpty()
            out.add(
                EnPost(
                    obj.optInt("id", 0),
                    slug, title, obj.optString("link"),
                    obj.optInt("featured_media", 0),
                    premiumBody = premium,
                    categories = categories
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
    override val detailExtraFields: String = ",excerpt"

    override fun isPremiumBody(post: JSONObject): Boolean {
        val excerpt = htmlText(
            post.optJSONObject("excerpt")?.optString("rendered")
                .orEmpty()
        ).lowercase()
        return excerpt.contains("premium content") ||
            excerpt.contains("login to buy access")
    }

    override fun chapterUrl(slug: String, link: String): String =
        "$base/wp-json/wp/v2/posts?slug=${encodeQuery(slug)}"

    override suspend fun fetchChapterBody(url: String): String? {
        // Validator rejects premium bodies so a paywall
        // response is never cached 24h and blocks unlock.
        val raw = providerGet(
            "nv_content_v2_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { parseRestContent(it) != null } ?: return null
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
    override fun premiumUnknownNote(): String =
        "Sebagian chapter akhir di LightNovelsAI premium dan " +
            "baru ketahuan saat dibuka; daftar ini belum " +
            "menandai batasnya."

    // English text renders only in the chapter page HTML; the REST
    // content field is the untranslated raw.
    override fun chapterUrl(slug: String, link: String): String =
        link.ifBlank { "$base/$slug/" }

    override suspend fun fetchChapterBody(url: String): String? {
        val html = providerGet(
            "lnai_content_v2_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { raw ->
            ProviderPayload.isHtml(raw, "entry-content") &&
                parseHtmlContent(raw) != null
        } ?: return null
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
        // Browse paginates 6 per page (~108 novels); search is
        // server-side via field-search (verified live 23 Dec
        // 2026) instead of filtering 6 browse titles.
        val p = page.coerceAtLeast(1)
        val url = if (query.isBlank()) {
            "$BASE/browse/?paged=$p"
        } else {
            "$BASE/browse/?field-search=${encodeQuery(query)}" +
                "&paged=$p"
        }
        val html = providerGet(
            "lnt_browse_${p}_${query.hashCode()}", url, hosts,
            htmlValidator("/novel/")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
        val hasNext = Regex("""[?&]paged=${p + 1}(?![0-9])""")
            .containsMatchIn(html)
        return NovelPage(novels, hasNext)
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
            "lnt_content_v2_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { raw ->
            ProviderPayload.isHtml(raw, "text_story") &&
                parseContent(raw) != null
        } ?: return null
        return parseContent(html)
    }

    /** Site wordmark banner / favicon are not covers. */
    internal fun isSiteArtwork(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("lnt-banner-wordmark") ||
            u.contains("placeholder") ||
            u.contains("favicon") ||
            u.contains("cropped-favicon")
    }

    internal fun parseCatalog(html: String): List<Novel> {
        // Browse cards carry status, chapter count and genre
        // links (verified live 23 Dec 2026); the old parser
        // threw them away and kept the placeholder banner as
        // cover for 5/6 titles.
        val card = Regex(
            """<article class="read_list-story-item">([\s\S]*?)</article>""",
            RegexOption.IGNORE_CASE
        )
        val cards = card.findAll(html).map { it.groupValues[1] }
            .toList()
        if (cards.isNotEmpty()) {
            return cards.mapNotNull { parseCard(it) }
                .distinctBy { it.id }
        }
        // Fallback: bare novel links (search variants).
        val link = Regex(
            """<a[^>]+href="https://lightnovelstranslations\.com/novel/([a-z0-9][a-z0-9\-_]*)/"[^>]*>([\s\S]{0,600}?)</a>""",
            RegexOption.IGNORE_CASE
        )
        val bySlug = LinkedHashMap<String, Novel>()
        for (m in link.findAll(html)) {
            val slug = m.groupValues[1]
            val inner = m.groupValues[2]
            val title = Regex("""alt="([^"]+)"""").find(inner)
                ?.groupValues?.get(1)?.let(::htmlText)
                ?.takeIf {
                    it.isNotBlank() &&
                        !it.equals("Cover unavailable", true)
                }
                ?: htmlText(inner).ifBlank { null }
                ?: continue
            val cover = Regex("""<img[^>]+src="([^"]+)"""")
                .find(inner)?.groupValues?.get(1).orEmpty()
            val candidate = providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover)
                    .takeUnless { isSiteArtwork(it) }.orEmpty(),
                language = LANG
            )
            val prev = bySlug[slug]
            if (prev == null ||
                (prev.coverUrl.isBlank() &&
                    candidate.coverUrl.isNotBlank())
            ) {
                bySlug[slug] = candidate.copy(
                    coverUrl = candidate.coverUrl
                        .ifBlank { prev?.coverUrl.orEmpty() }
                )
            }
        }
        return bySlug.values.toList()
    }

    private fun parseCard(cardHtml: String): Novel? {
        val slug = Regex(
            """href="https://lightnovelstranslations\.com/novel/([a-z0-9][a-z0-9\-_]*)/""""
        ).find(cardHtml)?.groupValues?.get(1) ?: return null
        val title = Regex("""<h3>\s*<a[^>]*>([\s\S]*?)</a>""")
            .find(cardHtml)?.groupValues?.get(1)
            ?.let(::htmlText)?.ifBlank { null } ?: return null
        val cover = Regex("""<img[^>]+src="([^"]+)"""")
            .find(cardHtml)?.groupValues?.get(1).orEmpty()
        val meta = Regex(
            """lnt-b-book-meta">([\s\S]*?)</ul>"""
        ).find(cardHtml)?.groupValues?.get(1)?.let { row ->
            Regex("""<li>([^<]+)</li>""").findAll(row)
                .map { htmlText(it.groupValues[1]) }.toList()
        }.orEmpty()
        val status = meta.firstOrNull {
            it.equals("Ongoing", true) ||
                it.equals("Completed", true) ||
                it.equals("Hiatus", true)
        }?.replaceFirstChar { it.uppercase() } ?: STATUS_UNKNOWN
        val chapterCount = meta.firstNotNullOfOrNull {
            Regex("""(\d+)\s*Chapters?""", RegexOption.IGNORE_CASE)
                .find(it)?.groupValues?.get(1)?.toIntOrNull()
        } ?: 0
        val genres = Regex(
            """lnt-b-book-genres">([\s\S]*?)</div>"""
        ).find(cardHtml)?.groupValues?.get(1)?.let { row ->
            Regex(""">([^<]+)</a>""").findAll(row)
                .map { htmlText(it.groupValues[1]) }
                .filter { it.isNotBlank() }.toList()
        }.orEmpty()
        val synopsis = Regex(
            """lnt-b-description">([\s\S]*?)</p>"""
        ).find(cardHtml)?.groupValues?.get(1)
            ?.let(::htmlText).orEmpty()
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover)
                .takeUnless { isSiteArtwork(it) }.orEmpty(),
            status = status,
            chapters = chapterCount,
            genres = normalizeGenres(genres),
            language = LANG,
            synopsis = synopsis,
            isAdult = hasAdultGenre(genres)
        )
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val title = Regex("""<meta property="og:title" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        if (title.isBlank()) return null
        val cover = Regex("""<meta property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1).orEmpty()
            .takeUnless { isSiteArtwork(it) }.orEmpty()
        // TOC items carry lock/unlock class (verified live
        // 22-23 Dec 2026): VIP read-ahead chapters become
        // locked markers instead of the list silently stopping
        // mid-story. Latest-release links elsewhere duplicate
        // and reorder chapters, so only TOC items count.
        val tocItems = Regex(
            """<li id="lnt-chapter-\d+"[^>]*class="([^"]*)"[^>]*>""" +
                """[\s\S]{0,400}?<a href="([^"]+)"(?: title="([^"]*)")?""",
            RegexOption.IGNORE_CASE
        ).findAll(html).toList()
        val titles: List<String>
        val urls: List<String>
        val lockedFlags: List<Boolean>
        if (tocItems.isNotEmpty()) {
            titles = tocItems.mapIndexed { i, item ->
                htmlText(item.groupValues[3])
                    .ifBlank { "Chapter ${i + 1}" }
            }
            urls = tocItems.map { it.groupValues[2] }
            lockedFlags = tocItems.map {
                "lock" in it.groupValues[1].split(" ")
            }
        } else {
            urls = Regex(
                """href="(https://lightnovelstranslations\.com/novel/${Regex.escape(slug)}/[^"?#]+)"""",
                RegexOption.IGNORE_CASE
            ).findAll(html)
                .map { it.groupValues[1] }
                .filter { !it.endsWith("/feed/") }
                .distinct()
                .toList()
            titles = urls.indices.map { "Chapter ${it + 1}" }
            lockedFlags = urls.map { false }
        }
        // Source numbers from TOC titles ("12 Their ...").
        val numbered = assignSourceNumbers(titles, urls)
        val all = titles.mapIndexed { i, chapterTitle ->
            ChapterItem(
                number = numbered.numbers[i],
                title = chapterTitle,
                externalUrl = urls[i],
                locked = lockedFlags[i],
                lockedLabel = if (lockedFlags[i]) {
                    "VIP di LightNovelsTranslations"
                } else ""
            )
        }
        val chapters = all.filterNot { it.locked }
        val lockedChapters = all.filter { it.locked }
        // Detail header carries status, tags, author, full
        // synopsis and rating (verified live 1 Jan 2027); the
        // old parse dropped all of it, so detail overwrote
        // catalog metadata with Unknown/[Novel]/generic and
        // carried the adult flag.
        val statusText = Regex("""novel_status">([^<]+)</div>""")
            .find(html)?.groupValues?.get(1)?.trim().orEmpty()
        val tags = Regex("""novel_tags_list">([\s\S]*?)</div>\s*</div>""")
            .find(html)?.groupValues?.get(1)?.let { row ->
                Regex("""<span>([^<]+)</span>""").findAll(row)
                    .map { htmlText(it.groupValues[1]) }
                    .filter { it.isNotBlank() }.toList()
            }.orEmpty()
        val author = Regex(
            """<li><span>Author:</span>\s*([^<]+)</li>"""
        ).find(html)?.groupValues?.get(1)
            ?.let(::htmlText).orEmpty()
        val synopsis = scopedHtml(
            html,
            Regex("""<div[^>]*class="novel_text"[^>]*>"""),
            "div"
        )?.substringBefore("<div class=\"alternate_titles\"")
            ?.let { htmlParagraphs(it) }
            ?.takeIf { it.isNotBlank() }
            ?: Regex(
                """<meta property="og:description" content="([^"]+)""""
            ).find(html)?.groupValues?.get(1)
                ?.let(::htmlText).orEmpty()
        val rating = Regex("""lnt-rating-average">([\d.]+)\s*/\s*5""")
            .find(html)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val votes = Regex("""lnt-rating-count">(\d+)\s*ratings?""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            status = when {
                statusText.equals("Ongoing", true) -> "Ongoing"
                statusText.equals("Completed", true) -> "Completed"
                statusText.equals("Hiatus", true) -> "Hiatus"
                else -> STATUS_UNKNOWN
            },
            chapters = chapters.size,
            genres = normalizeGenres(tags),
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters,
            rating = rating.coerceIn(0.0, 5.0),
            totalVotes = votes,
            isAdult = hasAdultGenre(tags),
            lockedChapters = lockedChapters,
            chapterNote = if (lockedChapters.isNotEmpty()) {
                "Chapter ${lockedChapters.minOf { it.number }}-" +
                    "${lockedChapters.maxOf { it.number }} VIP di " +
                    "LightNovelsTranslations, tidak termasuk " +
                    "daftar baca."
            } else "",
            volumeEncodedChapters = numbered.volumeEncoded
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
