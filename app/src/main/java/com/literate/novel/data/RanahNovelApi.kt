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
        if (base.chapters <= 0) return base
        // Titles endpoint caps ranges at 100 (1-500 answers 400,
        // verified 23 Dec 2026). Fetch every range so premium /
        // unpublished chapters leave the list entirely instead of
        // only losing their title in the first 25. A failed range
        // keeps the placeholder list rather than publishing a
        // partial one as complete.
        val titles = HashMap<Int, String>()
        val locked = HashSet<Int>()
        var from = 1
        var complete = true
        while (from <= base.chapters) {
            val to = minOf(from + 99, base.chapters)
            val raw = providerGet(
                "rn_chapters_${slug}_${from}_$to",
                "$BASE/novel/$slug/chapters?from=$from&to=$to",
                hosts
            ) { r ->
                runCatching { JSONObject(r).has("chapters") }
                    .getOrDefault(false)
            }
            if (raw.isNullOrBlank()) {
                complete = false
                break
            }
            val (rangeTitles, rangeLocked) = parseChapterRange(raw)
            titles.putAll(rangeTitles)
            locked.addAll(rangeLocked)
            from = to + 1
        }
        // Incomplete ranges still drop known locked numbers;
        // only unknown ranges keep placeholders.
        val chapters = base.chaptersList
            .filter { it.number !in locked }
            .map { chapter ->
                titles[chapter.number]?.let {
                    chapter.copy(title = it)
                } ?: chapter
            }
        return base.copy(
            chapters = chapters.size,
            chaptersList = chapters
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
            // Cover sits in the card markup before the heading.
            // The status badge is ~173 chars before its own
            // heading (measured live 23 Dec 2026); a wide window
            // reads the previous card's badge and marked 12/24
            // Completed when only 10 were.
            val windowStart = (m.range.first - 2500).coerceAtLeast(0)
            val before = html.substring(windowStart, m.range.first)
            val statusWindow = html.substring(
                (m.range.first - 400).coerceAtLeast(0), m.range.first
            )
            val cover = Regex("""<img[^>]+src="([^"]+)"""")
                .findAll(before).lastOrNull()?.groupValues?.get(1).orEmpty()
            val progress = Regex("""(\d+)\s*/\s*(\d+)\s*chapter""")
                .find(html.substring(m.range.last, (m.range.last + 2500).coerceAtMost(html.length)))
            val total = progress?.groupValues?.get(2)?.toIntOrNull() ?: 0
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                status = if (statusWindow.contains("status-completed")) {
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
        val allGenres = Regex("""href="/genre/[^"]+">([^<]+)</a>""")
            .findAll(html).map { htmlText(it.groupValues[1]) }
            .filter {
                it.isNotBlank() && !it.startsWith("Lihat genre")
            }.distinct().toList()
        val genres = allGenres.take(4)
        // Detail carries "Status OnGoing/Completed" text; the
        // catalog badge alone used to flip Completed back to
        // Ongoing here (audit 23 Dec 2026).
        val detailStatus = Regex(
            """Status\s+(OnGoing|Ongoing|Completed|Tamat)""",
            RegexOption.IGNORE_CASE
        ).find(htmlText(html))?.groupValues?.get(1)?.let {
            if (it.equals("ongoing", true)) "Ongoing" else "Completed"
        } ?: "Ongoing"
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
            status = detailStatus,
            chapters = total,
            genres = genres,
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters,
            isAdult = allGenres.any {
                it.equals("Mature", true) ||
                    it.equals("Smut", true) ||
                    it.equals("Adult", true)
            }
        )
    }

    internal fun parseChapterTitles(json: String): Map<Int, String> =
        parseChapterRange(json).first

    /** Titles plus the numbers that must leave the list:
     * premium-locked and unpublished chapters. */
    internal fun parseChapterRange(
        json: String
    ): Pair<Map<Int, String>, Set<Int>> {
        val arr = runCatching { JSONObject(json).optJSONArray("chapters") }
            .getOrNull() ?: return emptyMap<Int, String>() to emptySet()
        val out = HashMap<Int, String>()
        val locked = HashSet<Int>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val num = obj.optInt("num", 0)
            if (num <= 0) continue
            if (!obj.optBoolean("published", true) ||
                obj.optBoolean("premium_locked", false)
            ) {
                locked.add(num)
                continue
            }
            val title = obj.optString("title").replace("**", "").trim()
            if (title.isNotBlank()) out[num] = title
        }
        return out to locked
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
