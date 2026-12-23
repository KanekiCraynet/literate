package com.literate.novel.data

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
        val url = if (query.isBlank()) {
            if (p == 1) "$BASE/" else "$BASE/page/$p/"
        } else {
            if (p > 1) return NovelPage(emptyList(), false)
            "$BASE/?s=${encodeQuery(query)}"
        }
        val html = providerGet(
            "iw_cat_${p}_${query.hashCode()}", url, hosts,
            htmlValidator("flexbox", "/series/")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
        return NovelPage(novels, query.isBlank() && novels.isNotEmpty())
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!isPathSafeToken(slug)) return null
        val html = providerGet(
            "iw_detail_$slug", "$BASE/series/$slug/", hosts,
            htmlValidator("series-chapterlists", "series-titlex")
        ) ?: return null
        return parseDetail(slug, html)
    }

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
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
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
        val synopsis = Regex("""series-synops">\s*<p>([\s\S]*?)</p>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        val author = Regex("""Author</b>\s*<span>([^<]+)</span>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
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
        // Title numbers repeat (fractions, per-volume restarts);
        // reader numbers are sequential, URLs are the identity.
        val chapters = chapterLinks.mapIndexed { index, (chapterTitle, url) ->
            ChapterItem(
                number = index + 1,
                title = chapterTitle.ifBlank { "Chapter ${index + 1}" },
                externalUrl = url
            )
        }
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            status = if (html.contains("Completed", ignoreCase = true) &&
                Regex("""class="status[^"]*">\s*Completed""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(html)
            ) "Completed" else "Ongoing",
            chapters = chapters.size,
            genres = genres,
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters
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
