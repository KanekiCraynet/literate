package com.literate.novel.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

    private suspend fun fetchCategoriesRaw(): List<JSONObject> {
        val url = "$BASE/wp-json/wp/v2/categories?per_page=100" +
            "&orderby=count&order=desc&" +
            fields("id", "name", "slug", "count")
        val raw = providerGet("rue_categories", url, hosts, jsonArrayValidator())
            ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: return emptyList()
        return (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
    }

    private suspend fun fetchCategories(): List<JSONObject> =
        fetchCategoriesRaw().filter { obj ->
            val slug = obj.optString("slug")
            slug !in genericSlugs &&
                !slug.all { it.isDigit() } &&
                obj.optInt("count", 0) >= 2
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

    private fun categoryToNovel(
        obj: JSONObject,
        status: String = STATUS_UNKNOWN,
        coverUrl: String = "",
        meta: LandingMeta = LandingMeta()
    ): Novel? {
        val id = obj.optInt("id", 0)
        val name = htmlText(obj.optString("name"))
        if (id <= 0 || name.isBlank()) return null
        return providerNovel(
            this, id.toString(), name,
            coverUrl = coverUrl,
            status = status,
            genres = meta.genres,
            author = meta.author,
            synopsis = meta.synopsis,
            releaseYear = meta.year,
            isAdult = hasAdultGenre(meta.genres),
            // Category count includes the landing post.
            chapters = (obj.optInt("count", 0) - 1).coerceAtLeast(0),
            language = LANG
        )
    }

    /**
     * Series status + landing cover from the Ongoing/Complete
     * shelf categories: shelf posts are the series landing
     * posts and carry the series category id + featured media
     * (verified live 23 Dec 2026). Catalog had neither status
     * nor cover before. Genre taxonomy does exist: WP tags
     * on the landing posts (verified live 1 Jan 2027, 41
     * tags); shelf posts carry the tag ids.
     */
    internal data class ShelfMeta(
        val status: String,
        val coverMediaId: Int,
        val tagIds: List<Int> = emptyList()
    )

    /** Tag id -> genre name, one request for the taxonomy. */
    private suspend fun fetchTagNames(): Map<Int, String> {
        val url = "$BASE/wp-json/wp/v2/tags?per_page=100&" +
            fields("id", "name")
        val raw = providerGet(
            "rue_tags", url, hosts, jsonArrayValidator()
        ) ?: return emptyMap()
        return parseTagNames(raw)
    }

    internal fun parseTagNames(raw: String): Map<Int, String> {
        val arr = runCatching { JSONArray(raw) }
            .getOrNull() ?: return emptyMap()
        val out = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optInt("id", 0)
            val name = htmlText(obj.optString("name"))
            if (id > 0 && name.isNotBlank()) out[id] = name
        }
        return out
    }

    private suspend fun fetchShelfMeta(
        categories: List<JSONObject>
    ): Map<Int, ShelfMeta> {
        val shelves = categories.filter {
            it.optString("slug") in setOf("ongoing", "complete", "completed")
        }
        if (shelves.isEmpty()) return emptyMap()
        val out = HashMap<Int, ShelfMeta>()
        for (shelf in shelves) {
            val status = if (shelf.optString("slug") == "ongoing") {
                "Ongoing"
            } else "Completed"
            var page = 1
            while (page <= 3) {
                val url = "$BASE/wp-json/wp/v2/posts" +
                    "?categories=${shelf.optInt("id")}" +
                    "&per_page=100&page=$page&" +
                    fields("id", "title", "featured_media", "categories", "tags")
                val raw = providerGet(
                    "rue_shelf_${shelf.optInt("id")}_$page",
                    url, hosts, jsonArrayValidator()
                ) ?: break
                val arr = runCatching { JSONArray(raw) }
                    .getOrNull() ?: break
                if (arr.length() == 0) break
                for (i in 0 until arr.length()) {
                    val post = arr.optJSONObject(i) ?: continue
                    val cats = post.optJSONArray("categories")
                        ?: continue
                    for (j in 0 until cats.length()) {
                        val catId = cats.optInt(j)
                        if (catId > 0 && catId != shelf.optInt("id")) {
                            val tags = post.optJSONArray("tags")
                            val tagIds = if (tags == null) {
                                emptyList()
                            } else {
                                (0 until tags.length())
                                    .map { tags.optInt(it) }
                                    .filter { it > 0 }
                            }
                            out.putIfAbsent(
                                catId,
                                ShelfMeta(
                                    status,
                                    post.optInt("featured_media", 0),
                                    tagIds
                                )
                            )
                        }
                    }
                }
                if (arr.length() < 100) break
                page++
            }
        }
        return out
    }

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val rawCategories = fetchCategoriesRaw()
        val categories = rawCategories.filter { obj ->
            val slug = obj.optString("slug")
            slug !in genericSlugs &&
                !slug.all { it.isDigit() } &&
                obj.optInt("count", 0) >= 2
        }
        if (categories.isEmpty()) return fetchCatalogRss(p, query)
        val filtered = if (query.isBlank()) categories else categories.filter {
            it.optString("name").contains(query, ignoreCase = true)
        }
        val slice = filtered
            .drop((p - 1) * PAGE_SIZE)
            .take(PAGE_SIZE)
        val shelfMeta = fetchShelfMeta(rawCategories)
        val tagNames = fetchTagNames()
        val semaphore = Semaphore(8)
        val novels = coroutineScope {
            slice.map { obj ->
                async {
                    semaphore.withPermit {
                        val meta = shelfMeta[obj.optInt("id")]
                        val cover = if (meta != null &&
                            meta.coverMediaId > 0
                        ) {
                            fetchCover(meta.coverMediaId)
                        } else ""
                        categoryToNovel(
                            obj,
                            status = meta?.status ?: STATUS_UNKNOWN,
                            coverUrl = cover,
                            meta = LandingMeta(
                                genres = normalizeGenres(
                                    meta?.tagIds.orEmpty()
                                        .mapNotNull { tagNames[it] }
                                )
                            )
                        )
                    }
                }
            }.mapNotNull { it.await() }
        }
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
        val posts = ArrayList<RuePost>()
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
            posts.addAll(parsed)
            if (parsed.size < 100) break
            page++
        }
        for (post in posts) {
            if (cover.isBlank() && post.featuredMedia > 0) {
                cover = fetchCover(post.featuredMedia)
                break
            }
        }
        val readablePosts = posts.filterNot {
            isLockedTitle(it.title) || isLandingTitle(it.title)
        }
        val lockedPosts = posts.filter {
            isLockedTitle(it.title) && !isLandingTitle(it.title)
        }
        // Source (volume, chapter) numbers as progress keys;
        // prolog takes chapter 0 of its volume (owner
        // decision 23 Dec 2026).
        val numbered = assignSourceNumbers(
            posts.filterNot { isLandingTitle(it.title) }
                .map { it.title },
            posts.filterNot { isLandingTitle(it.title) }
                .map { it.slug }
        )
        val numberByPost = posts
            .filterNot { isLandingTitle(it.title) }
            .mapIndexed { i, post -> post to numbered.numbers[i] }
            .toMap()
        val chapters = readablePosts.map { post ->
            ChapterItem(
                number = numberByPost[post] ?: 0,
                title = post.title,
                externalUrl = "$BASE/wp-json/wp/v2/posts?slug=${post.slug}"
            )
        }
        val lockedChapters = lockedPosts.map { post ->
            ChapterItem(
                number = numberByPost[post] ?: 0,
                title = post.title,
                externalUrl = "$BASE/wp-json/wp/v2/posts?slug=${post.slug}",
                locked = true,
                lockedLabel = "PRO di RueNovel"
            )
        }
        val shelfMeta = fetchShelfMeta(fetchCategoriesRaw())
        val landing = posts.firstOrNull { isLandingTitle(it.title) }
        val landingMeta = if (landing != null) {
            fetchLandingMeta(landing.slug)
        } else LandingMeta()
        val tagNames = fetchTagNames()
        val genres = landingMeta.genres.ifEmpty {
            normalizeGenres(
                shelfMeta[categoryId]?.tagIds.orEmpty()
                    .mapNotNull { tagNames[it] }
            )
        }
        val meta = landingMeta.copy(genres = genres)
        val status = shelfMeta[categoryId]?.status
            ?: meta.status
        val enriched = base.copy(
            genres = genres.ifEmpty { base.genres },
            author = meta.author.ifBlank { base.author },
            synopsis = meta.synopsis.ifBlank { base.synopsis },
            releaseYear = meta.year,
            isAdult = hasAdultGenre(genres)
        )
        if (chapters.isEmpty() && lockedChapters.isEmpty()) {
            return enriched.copy(coverUrl = cover, status = status)
        }
        return enriched.copy(
            coverUrl = cover,
            status = status,
            chapters = chapters.size,
            chaptersList = chapters,
            lockedChapters = lockedChapters,
            chapterNote = if (lockedChapters.isNotEmpty()) {
                "${lockedChapters.size} chapter PRO di RueNovel " +
                    "tidak termasuk daftar baca."
            } else "",
            volumeEncodedChapters = numbered.volumeEncoded
        )
    }

    /** Landing post body prints Penulis/genre/status/tahun/
     * Synopsis; parse it instead of dropping the post. */
    private suspend fun fetchLandingMeta(
        slug: String
    ): LandingMeta {
        val url = "$BASE/wp-json/wp/v2/posts?slug=$slug&" +
            fields("content", "tags")
        val raw = providerGet(
            "rue_landing_$slug", url, hosts,
            jsonArrayValidator()
        ) ?: return LandingMeta()
        val post = runCatching { JSONArray(raw) }
            .getOrNull()?.optJSONObject(0) ?: return LandingMeta()
        val html = post.optJSONObject("content")
            ?.optString("rendered").orEmpty()
        val meta = parseLandingMeta(html)
        if (meta.genres.isNotEmpty()) return meta
        val tags = post.optJSONArray("tags") ?: return meta
        val tagNames = fetchTagNames()
        return meta.copy(
            genres = normalizeGenres(
                (0 until tags.length())
                    .map { tags.optInt(it) }
                    .mapNotNull { tagNames[it] }
            )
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
        // Resolve the numeric category when REST is back so an
        // rss: entry reads the same chapters/numbers as the
        // numeric entry instead of a divergent identity; the
        // rss id (and its progress) is kept.
        val numeric = fetchCategories().firstOrNull {
            htmlText(it.optString("name"))
                .equals(name, ignoreCase = true)
        }
        if (numeric != null) {
            val detail = fetchDetail(numeric.optInt("id").toString())
            if (detail != null) {
                return detail.copy(id = novelId("rss:$name"))
            }
        }
        val items = fetchRss()
            .filter {
                name in it.categories && !isLockedTitle(it.title) &&
                    !isLandingTitle(it.title)
            }
            .reversed()
        if (items.isEmpty()) return null
        val numbered = assignSourceNumbers(
            items.map { it.title },
            items.map { it.link }
        )
        val chapters = items.mapIndexed { index, item ->
            val postSlug = item.link.trimEnd('/').substringAfterLast('/')
            ChapterItem(
                number = numbered.numbers[index],
                title = item.title,
                externalUrl = "$BASE/wp-json/wp/v2/posts?slug=$postSlug"
            )
        }
        return providerNovel(
            this, "rss:$name", name,
            chapters = chapters.size, language = LANG,
            chaptersList = chapters,
            volumeEncodedChapters = numbered.volumeEncoded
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
            "rue_content_v2_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { parseContent(it) != null } ?: return null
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
