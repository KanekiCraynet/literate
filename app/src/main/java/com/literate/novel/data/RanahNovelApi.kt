package com.literate.novel.data

import org.json.JSONObject

/**
 * RanahNovel (ranahnovel.com), Indonesian SSR verified live
 * 22 Dec 2026: /novels?page=N catalog, /search?q=, detail page with
 * total chapter count, chapter JSON ranges of 25 at
 * /novel/{slug}/chapters?from=&to=, body in article.chapter-content.
 * A 3,000-chapter title would need 120 range requests for titles, so
 * the chapter list is built from the proven /chapter-{n} URL scheme
 * and titles are enriched from the first range only. Locked premium
 * chapters are rejected at content parse, never shown as text.
 */
internal object RanahNovelApi : NovelProvider {
    override val prefix = "rn_"
    override val displayName = "RanahNovel"
    override val hosts = setOf("ranahnovel.com", "www.ranahnovel.com")
    private const val BASE = "https://ranahnovel.com"
    private const val LANG = "Bahasa Indonesia (RanahNovel)"

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val url = if (query.isBlank()) {
            "$BASE/novels?page=$p"
        } else {
            if (p > 1) return NovelPage(emptyList(), false)
            "$BASE/search?q=${encodeQuery(query)}"
        }
        val html = providerGet(
            "rn_cat_${p}_${query.hashCode()}", url, hosts,
            htmlValidator("/novel/")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseCatalog(html)
        return NovelPage(novels, query.isBlank() && novels.isNotEmpty())
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!isPathSafeToken(slug)) return null
        val html = providerGet(
            "rn_detail_$slug", "$BASE/novel/$slug", hosts,
            htmlValidator("novel-title-block", "chapter-accordion")
        ) ?: return null
        val base = parseDetail(slug, html) ?: return null
        val firstRange = providerGet(
            "rn_chapters_${slug}_1_25",
            "$BASE/novel/$slug/chapters?from=1&to=25",
            hosts
        ) { raw ->
            runCatching { JSONObject(raw).has("chapters") }.getOrDefault(false)
        }
        if (firstRange.isNullOrBlank()) return base
        val titles = parseChapterTitles(firstRange)
        if (titles.isEmpty()) return base
        return base.copy(
            chaptersList = base.chaptersList.map { chapter ->
                titles[chapter.number]?.let { chapter.copy(title = it) } ?: chapter
            }
        )
    }

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "rn_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("chapter-content")
        ) ?: return null
        return parseContent(html)
    }

    internal fun parseCatalog(html: String): List<Novel> {
        val heading = Regex(
            """<h2[^>]*>\s*<a href="/novel/([a-z0-9][a-z0-9\-]*)">([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        return heading.findAll(html).mapNotNull { m ->
            val slug = m.groupValues[1]
            val title = htmlText(m.groupValues[2])
            if (title.isBlank()) return@mapNotNull null
            // Cover, rating, status and progress sit in the card
            // markup before the heading; search a window behind it.
            val windowStart = (m.range.first - 2500).coerceAtLeast(0)
            val before = html.substring(windowStart, m.range.first)
            val cover = Regex("""<img[^>]+src="([^"]+)"""")
                .findAll(before).lastOrNull()?.groupValues?.get(1).orEmpty()
            val progress = Regex("""(\d+)\s*/\s*(\d+)\s*chapter""")
                .find(html.substring(m.range.last, (m.range.last + 2500).coerceAtMost(html.length)))
            val total = progress?.groupValues?.get(2)?.toIntOrNull() ?: 0
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                status = if (before.contains("status-completed")) {
                    "Completed"
                } else "Ongoing",
                chapters = total,
                language = LANG
            )
        }.distinctBy { it.id }.toList()
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val title = Regex("""novel-title-block">\s*<h1>([\s\S]*?)</h1>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        if (title.isBlank()) return null
        val cover = Regex("""<meta property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1).orEmpty()
        val total = Regex("""Daftar Chapter \((\d+)\)""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""Sudah (\d+) chapter""")
                .find(html)?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        val genres = Regex("""href="/genre/[^"]+">([^<]+)</a>""")
            .findAll(html).map { htmlText(it.groupValues[1]) }
            .filter { it.isNotBlank() }.distinct().take(4).toList()
        val author = Regex("""href="/author/[^"]+">\s*([^<]+?)\s*</a>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        val synopsis = Regex("""synopsis-full"[^>]*>([\s\S]*?)</p>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText)
            ?: Regex("""<meta property="og:description" content="([^"]+)"""")
                .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        val chapters = (1..total).map { num ->
            ChapterItem(
                number = num,
                title = "Chapter $num",
                externalUrl = "$BASE/novel/$slug/chapter-$num"
            )
        }
        return providerNovel(
            this, slug, title,
            coverUrl = absoluteUrl(BASE, cover),
            chapters = total,
            genres = genres,
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters
        )
    }

    internal fun parseChapterTitles(json: String): Map<Int, String> {
        val arr = runCatching { JSONObject(json).optJSONArray("chapters") }
            .getOrNull() ?: return emptyMap()
        val out = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("published", true)) continue
            if (obj.optBoolean("premium_locked", false)) continue
            val num = obj.optInt("num", 0)
            val title = obj.optString("title").replace("**", "").trim()
            if (num > 0 && title.isNotBlank()) out[num] = title
        }
        return out
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(
            html,
            Regex("""<article class="chapter-content"[^>]*>"""),
            "</article>"
        ) ?: return null
        val text = htmlParagraphs(body)
        val lower = text.lowercase()
        // Premium/wait-locked chapters render a paywall, not prose.
        if (lower.contains("premium") &&
            (lower.contains("login") || lower.contains("tunggu") ||
                lower.contains("terkunci"))
        ) return null
        return text.takeIf { it.length > 40 }
    }
}
