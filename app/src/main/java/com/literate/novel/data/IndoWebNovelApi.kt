package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * IndoWebNovel (indowebnovel.id), WordPress ZNovel theme verified
 * live 22 Dec 2026. Catalog/search/detail are HTML (series is not a
 * REST post type); chapter slugs embed the chapter title, so chapter
 * URLs are stored from the detail list and never guessed. The site
 * signals anti-scrape, so requests stay on-demand and cached.
 */
internal object IndoWebNovelApi : NovelProvider {
    override val prefix = "iw_"
    override val displayName = "IndoWebNovel"
    override val hosts = setOf("indowebnovel.id", "www.indowebnovel.id")
    private const val BASE = "https://indowebnovel.id"
    private const val LANG = "Bahasa Indonesia (IndoWebNovel)"

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        // Search paginates as /page/N/?s=query (verified live
        // 23 Dec 2026); search used to stop at page 1.
        val url = if (query.isBlank()) {
            if (p == 1) "$BASE/" else "$BASE/page/$p/"
        } else {
            if (p == 1) "$BASE/?s=${encodeQuery(query)}"
            else "$BASE/page/$p/?s=${encodeQuery(query)}"
        }
        val html = providerGet(
            "iw_cat_${p}_${query.hashCode()}", url, hosts,
            htmlValidator("flexbox", "/series/")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
        val hasNext = novels.isNotEmpty() &&
            html.contains("/page/${p + 1}/")
        return NovelPage(novels, hasNext)
    }

    // One detail page carries the whole chapter list (~1.1 MB
    // HTML for Cultivation Online, verified 24 Dec 2026), so a
    // failed attempt is not re-downloaded three times before
    // the user sees an error: one retry (which is also the
    // TLS/DoH alternative-IP attempt), then the retry button.
    internal const val DETAIL_ATTEMPTS = 2

    // Parsed-detail cache key. It carries "_detail_", so
    // LiterateCache applies the 6h detail TTL and the 7-day
    // stale-if-error bound, same as the raw HTML entry.
    internal fun parsedDetailCacheKey(slug: String): String =
        "iw_detail_parsed_$slug"

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!isPathSafeToken(slug)) return null
        // Parsed cache first: a revisit within the TTL neither
        // re-requests nor re-parses the ~1.1 MB detail page.
        LiterateCache.getValidatedApiResponse(
            parsedDetailCacheKey(slug), allowExpired = false
        ) { decodeParsedDetail(slug, it) != null }
            ?.let { return decodeParsedDetail(slug, it) }
        val html = providerGet(
            "iw_detail_$slug", "$BASE/series/$slug/", hosts,
            DETAIL_ATTEMPTS,
            htmlValidator("series-chapterlists", "series-titlex")
        )
        val parsed = html?.let { parseDetail(slug, it) }
        if (parsed != null && parsed.chaptersList.isNotEmpty()) {
            LiterateCache.putValidatedApiResponse(
                parsedDetailCacheKey(slug),
                encodeParsedDetail(parsed)
            ) { decodeParsedDetail(slug, it) != null }
            return parsed
        }
        if (parsed != null) return parsed
        // Fetch/parse failed: a stale parsed list beats an
        // empty screen, within the cache stale bound.
        return LiterateCache.getValidatedApiResponse(
            parsedDetailCacheKey(slug), allowExpired = true
        ) { decodeParsedDetail(slug, it) != null }
            ?.let { decodeParsedDetail(slug, it) }
    }

    /** Compact JSON of the parsed detail; [PARSED_CACHE_VERSION]
     * in the payload invalidates older shapes on read. */
    internal fun encodeParsedDetail(novel: Novel): String {
        val chapters = JSONArray()
        for (chapter in novel.chaptersList) {
            chapters.put(
                JSONObject()
                    .put("n", chapter.number)
                    .put("t", chapter.title)
                    .put("u", chapter.externalUrl.orEmpty())
            )
        }
        return JSONObject()
            .put("v", PARSED_CACHE_VERSION)
            .put("id", novel.id)
            .put("title", novel.title)
            .put("cover", novel.coverUrl)
            .put("status", novel.status)
            .put("chapters", novel.chapters)
            .put("genres", JSONArray(novel.genres))
            .put("author", novel.author)
            .put("synopsis", novel.synopsis)
            .put("rating", novel.rating)
            .put("year", novel.releaseYear)
            .put("adult", novel.isAdult)
            .put("volumeEncoded", novel.volumeEncodedChapters)
            .put("list", chapters)
            .toString()
    }

    /** Null on any shape/version/id mismatch, so a poisoned or
     * outdated entry is evicted by the validated cache read
     * instead of being served. Chapter numbers are the source
     * numbers from the parse, kept verbatim as progress keys. */
    internal fun decodeParsedDetail(
        slug: String,
        raw: String
    ): Novel? = runCatching {
        val json = JSONObject(raw)
        if (json.optInt("v") != PARSED_CACHE_VERSION) return null
        if (json.optString("id") != novelId(slug)) return null
        val title = json.optString("title").ifBlank { return null }
        val list = json.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        val chapters = ArrayList<ChapterItem>(list.length())
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            val url = item.optString("u")
            if (!isAllowedHost(url, hosts)) return null
            chapters.add(
                ChapterItem(
                    number = item.getInt("n"),
                    title = item.optString("t")
                        .ifBlank { "Chapter ${item.getInt("n")}" },
                    externalUrl = url
                )
            )
        }
        val genresJson = json.optJSONArray("genres")
        val genres = if (genresJson == null) {
            emptyList()
        } else {
            (0 until genresJson.length())
                .map { genresJson.optString(it) }
                .filter { it.isNotBlank() }
        }
        providerNovel(
            this, slug, title,
            coverUrl = json.optString("cover"),
            status = json.optString("status")
                .ifBlank { STATUS_UNKNOWN },
            chapters = json.optInt("chapters", chapters.size),
            genres = genres,
            author = json.optString("author"),
            language = LANG,
            synopsis = json.optString("synopsis"),
            chaptersList = chapters,
            // Additive fields: older cache entries decode as
            // 0 instead of failing the version check.
            rating = json.optDouble("rating", 0.0),
            releaseYear = json.optInt("year", 0),
            isAdult = json.optBoolean("adult"),
            volumeEncodedChapters =
                json.optBoolean("volumeEncoded")
        )
    }.getOrNull()

    private const val PARSED_CACHE_VERSION = 1

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "iw_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("title-chapter")
        ) ?: return null
        return parseContent(html)
    }

    internal fun parseCatalog(html: String): List<Novel> {
        val item = Regex(
            """<a\s+href="https://indowebnovel\.id/series/([a-z0-9][a-z0-9\-]*)/"[^>]*?\stitle="([^"]+)"[^>]*>([\s\S]{0,1200}?)</a>""",
            RegexOption.IGNORE_CASE
        )
        return item.findAll(html).mapNotNull { m ->
            val slug = m.groupValues[1]
            val title = htmlText(m.groupValues[2])
            if (title.isBlank()) return@mapNotNull null
            val cover = Regex("""<img src="([^"]+)"""")
                .find(m.groupValues[3])?.groupValues?.get(1).orEmpty()
            // Card side lists the latest chapter; its source
            // number is the catalog chapter count. No genre or
            // status on the card: status stays Unknown instead
            // of a fake Ongoing (audit 23 Dec 2026).
            // Bound the look-ahead at the next card so a card
            // without its own latest-chapter link never
            // inherits the following novel's count.
            val nextCard = html.indexOf(
                "flexbox3-item", m.range.last
            ).takeIf { it > m.range.last } ?: html.length
            val afterEnd = minOf(
                m.range.last + 1500, nextCard, html.length
            )
            val after = html.substring(m.range.last, afterEnd)
            val latest = Regex(
                """-(?:chapter|chaoter|chpater|chatper)-(\d+)-"""
            ).find(after)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                chapters = latest,
                language = LANG,
                // Card carries an adult/18+ label on some titles
                // (verified live 23 Dec 2026); gate those.
                isAdult = Regex(
                    """adult|18\+""", RegexOption.IGNORE_CASE
                ).containsMatchIn(m.groupValues[3])
            )
        }.distinctBy { it.id }.toList()
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val title = Regex("""series-titlex">\s*<h2[^>]*>([\s\S]*?)</h2>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText)
            ?.ifBlank { null }
            ?: Regex("""<meta property="og:title" content="([^"]+)"""")
                .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        if (title.isBlank()) return null
        val cover = Regex("""<meta property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1).orEmpty()
        val genres = Regex("""series-genres">([\s\S]*?)</div>""")
            .find(html)?.groupValues?.get(1)?.let { row ->
                Regex(""">([^<]+)</a>""").findAll(row)
                    .map { htmlText(it.groupValues[1]) }
                    .filter { it.isNotBlank() }.toList()
            }.orEmpty()
        // Full synopsis: every <p> in series-synops, not only
        // the first (266 of 561 chars on the sampled title).
        val synopsis = scopedHtml(
            html,
            Regex("""<div class="series-synops">"""),
            "div"
        )?.let { htmlParagraphs(it) }.orEmpty()
        val author = Regex("""Author</b>\s*<span>([^<]+)</span>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        // ratingValue is a 5-star average on sampled titles
        // despite bestRating=10 theme meta; only a value past
        // 5 is read as a 10-scale score.
        val ratingRaw = Regex(
            """itemprop="ratingValue">([\d.]+)</span>"""
        ).find(html)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val rating = if (ratingRaw > 5.0) ratingRaw / 2 else ratingRaw
        val year = Regex("""Published</b>\s*<span>\s*(\d{4})""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val tags = Regex("""Tags</b>\s*<span>([\s\S]*?)</span>""")
            .find(html)?.groupValues?.get(1)?.let { row ->
                Regex(""">([^<]+)</a>""").findAll(row)
                    .map { htmlText(it.groupValues[1]) }
                    .filter { it.isNotBlank() }.toList()
            }.orEmpty()
        val chapterLinks = Regex(
            """<a href="(https://indowebnovel\.id/[^"]+)"[^>]*>\s*<span>([\s\S]*?)</span>""",
            RegexOption.IGNORE_CASE
        ).findAll(html)
            .filter {
                // Source typos chaoter/chpater/chatper are real
                // chapters; dropping them shifted every later
                // number (Shadow Slave: 1,537 titles, audit
                // 23 Dec 2026).
                Regex(
                    """-(chapter|chaoter|chpater|chatper)-"""
                ).containsMatchIn(it.groupValues[1])
            }
            .map { htmlText(it.groupValues[2]) to it.groupValues[1] }
            .distinctBy { it.second }
            .toList()
            .reversed()
        // Source chapter numbers as progress keys (Shadow
        // Slave titles run to 3068); duplicates/extras are
        // offset by assignSourceNumbers, never renumbered
        // positionally (owner decision 23 Dec 2026).
        val numbered = assignSourceNumbers(
            chapterLinks.map { it.first },
            chapterLinks.map { it.second }
        )
        val chapters = chapterLinks.mapIndexed { index, (chapterTitle, url) ->
            ChapterItem(
                number = numbered.numbers[index],
                title = chapterTitle.ifBlank {
                    "Chapter ${numbered.numbers[index]}"
                },
                externalUrl = url
            )
        }
        val statusText = Regex(
            """class="status[^"]*">\s*([^<]+)""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)?.trim().orEmpty()
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            status = when {
                statusText.equals("Completed", true) ||
                    statusText.equals("Tamat", true) -> "Completed"
                statusText.equals("Ongoing", true) -> "Ongoing"
                else -> STATUS_UNKNOWN
            },
            chapters = chapters.size,
            // Filter-vocabulary tags first across genres AND
            // tags: sorting only the tags left six stated
            // genres filling the 6-genre cap, so a priority
            // tag (System/Reincarnation/Mature/...) still
            // fell off the end.
            genres = normalizeGenres(
                (genres + tags).sortedByDescending {
                    normalizeGenre(it) in setOf(
                        "System", "Reincarnation", "Isekai",
                        "Harem", "Mature", "Smut", "Ecchi",
                        "Adult", "Xianxia", "Post-Apocalyptic"
                    )
                }
            ),
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters,
            rating = rating.coerceIn(0.0, 5.0),
            releaseYear = year,
            // Detail genre carries Mature/Smut even when the
            // catalog card had no adult label (audit 23 Dec).
            isAdult = hasAdultGenre(genres + tags),
            volumeEncodedChapters = numbered.volumeEncoded
        )
    }

    internal fun parseContent(html: String): String? {
        val start = html.indexOf("id=\"content\"")
        if (start < 0) return null
        val openEnd = html.indexOf('>', start)
        if (openEnd < 0) return null
        val nav = html.indexOf("pagi-", openEnd)
        val end = if (nav > openEnd) nav else html.length
        return htmlParagraphs(html.substring(openEnd + 1, end))
            .takeIf { it.length > 40 }
    }
}
