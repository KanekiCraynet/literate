package com.literate.novel.data

/**
 * NovelGratis (novelgratis.com), Indonesian SSR catalog verified live
 * 22 Dec 2026: /daftar-pustaka?page=N cards, /search?q= same cards,
 * detail lists every chapter, chapter body in article.reader-fallback.
 * Their /api/ routes are robots-disallowed, so HTML only.
 */
internal object NovelGratisApi : NovelProvider {
    override val prefix = "ng_"
    override val displayName = "NovelGratis"
    override val hosts = setOf("novelgratis.com", "www.novelgratis.com")
    private const val BASE = "https://novelgratis.com"
    private const val LANG = "Bahasa Indonesia (NovelGratis)"

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val url = if (query.isBlank()) {
            "$BASE/daftar-pustaka?page=${page.coerceAtLeast(1)}"
        } else {
            if (page > 1) return NovelPage(emptyList(), false)
            "$BASE/search?q=${encodeQuery(query)}"
        }
        val html = providerGet(
            "ng_cat_${page}_${query.hashCode()}", url, hosts,
            htmlValidator("novel-card", "daftar-pustaka")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
        val hasNext = query.isBlank() && novels.isNotEmpty() &&
            html.contains("page=${page + 1}")
        return NovelPage(novels, hasNext)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!isPathSafeToken(slug)) return null
        val html = providerGet(
            "ng_detail_$slug", "$BASE/daftar-pustaka/$slug", hosts,
            htmlValidator("chapter-item", "novel-detail")
        ) ?: return null
        return parseDetail(slug, html)
    }

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "ng_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("reader-fallback")
        ) ?: return null
        return parseContent(html)
    }

    internal fun parseCatalog(html: String): List<Novel> {
        val card = Regex(
            """<a href="/daftar-pustaka/([a-z0-9][a-z0-9\-]*)" class="novel-card[^"]*">([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        return card.findAll(html).mapNotNull { m ->
            val slug = m.groupValues[1]
            val block = m.groupValues[2]
            val title = Regex("""<h3 class="novel-title">([\s\S]*?)</h3>""")
                .find(block)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val cover = Regex("""<img src="([^"]+)"""")
                .find(block)?.groupValues?.get(1).orEmpty()
            val count = Regex("""<span class="novel-count">(\d+)""")
                .find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val genre = Regex("""novel-genre-badge[^"]*">([^<]+)<""")
                .find(block)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                status = if (block.contains("novel-tag end")) "Completed" else "Ongoing",
                chapters = count,
                genres = listOfNotNull(genre.takeIf { it.isNotBlank() }),
                language = LANG
            )
        }.distinctBy { it.id }.toList()
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val title = Regex("""<h1>([\s\S]*?)</h1>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        if (title.isBlank()) return null
        val cover = Regex("""novel-detail-cover">\s*<img src="([^"]+)"""")
            .find(html)?.groupValues?.get(1).orEmpty()
        val genres = Regex("""detail-genre-row">([\s\S]*?)</div>""")
            .find(html)?.groupValues?.get(1)?.let { row ->
                Regex(""">([^<]+)</a>""").findAll(row)
                    .map { htmlText(it.groupValues[1]) }
                    .filter { it.isNotBlank() }.toList()
            }.orEmpty()
        val author = Regex("""Author:</strong>\s*<a[^>]*>([^<]+)</a>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        val synopsis = scopedHtml(
            html, Regex("""<div class="synopsis">"""), "</div>"
        )?.let(::htmlParagraphs).orEmpty()
        val year = Regex("""Rilis\s+(\d{4})""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val chapters = Regex(
            """<a class="chapter-item" href="/${Regex.escape(slug)}/chapter-(\d+)"[^>]*>\s*<span class="chapter-item-title">([\s\S]*?)</span>""",
            RegexOption.IGNORE_CASE
        ).findAll(html).map { m ->
            val num = m.groupValues[1].toInt()
            ChapterItem(
                number = num,
                title = htmlText(m.groupValues[2]).ifBlank { "Chapter $num" },
                externalUrl = "$BASE/$slug/chapter-$num"
            )
        }.distinctBy { it.number }.sortedBy { it.number }.toList()
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            status = if (html.contains("novel-status-text completed")) {
                "Completed"
            } else "Ongoing",
            chapters = chapters.size,
            genres = genres,
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters,
            releaseYear = year
        )
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(
            html,
            Regex("""<article class="reader-fallback">"""),
            "</article>"
        ) ?: return null
        return htmlParagraphs(body).takeIf { it.length > 40 }
    }
}
