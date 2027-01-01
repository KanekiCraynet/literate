package com.literate.novel.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
        // Korean slugs arrive percent-encoded and must not be
        // dropped (4/24 on catalog page 3, audit 23 Dec 2026).
        if (slug.isBlank() || slug.contains("/") ||
            slug.contains("..") ||
            !slug.all { it.isLetterOrDigit() || it in "-_%" }
        ) return null
        val html = providerGet(
            "rn_detail_$slug", "$BASE/novel/$slug", hosts,
            htmlValidator("novel-title-block", "chapter-accordion")
        ) ?: return null
        val base = parseDetail(slug, html) ?: return null
        if (base.chapters <= 0) return base
        // Titles endpoint caps ranges at 100 (1-500 answers 400,
        // verified 23 Dec 2026). Ranges fetch 4-way parallel:
        // sequential was 18-31 requests for a long title.
        // Premium, unpublished and wait-locked chapters leave
        // the readable list and become locked markers; a failed
        // range keeps placeholders only for its own numbers and
        // marks the list incomplete instead of publishing a
        // partial list as complete.
        val ranges = ArrayList<Pair<Int, Int>>()
        var from = 1
        while (from <= base.chapters) {
            val to = minOf(from + 99, base.chapters)
            ranges.add(from to to)
            from = to + 1
        }
        val semaphore = Semaphore(4)
        val results = coroutineScope {
            ranges.map { (rangeFrom, rangeTo) ->
                async {
                    semaphore.withPermit {
                        val raw = providerGet(
                            "rn_chapters_${slug}_${rangeFrom}_$rangeTo",
                            "$BASE/novel/$slug/chapters" +
                                "?from=$rangeFrom&to=$rangeTo",
                            hosts
                        ) { r ->
                            runCatching {
                                JSONObject(r).has("chapters")
                            }.getOrDefault(false)
                        }
                        if (raw.isNullOrBlank()) null
                        else parseChapterRange(raw)
                    }
                }
            }.map { it.await() }
        }
        val titles = HashMap<Int, String>()
        val lockedNums = HashSet<Int>()
        var complete = true
        for (result in results) {
            if (result == null) {
                complete = false
                continue
            }
            titles.putAll(result.first)
            lockedNums.addAll(result.second)
        }
        val chapters = base.chaptersList
            .filter { it.number !in lockedNums }
            .map { chapter ->
                titles[chapter.number]?.let {
                    chapter.copy(title = it)
                } ?: chapter
            }
        val lockedChapters = base.chaptersList
            .filter { it.number in lockedNums }
            .map { chapter ->
                chapter.copy(
                    title = titles[chapter.number] ?: chapter.title,
                    locked = true,
                    lockedLabel = "Premium / menunggu unlock " +
                        "di RanahNovel"
                )
            }
        return base.copy(
            chapters = chapters.size,
            chaptersList = chapters,
            lockedChapters = lockedChapters,
            chapterNote = when {
                lockedChapters.isNotEmpty() ->
                    "${lockedChapters.size} chapter premium/" +
                        "menunggu unlock di sumber tidak " +
                        "termasuk daftar baca."
                !complete ->
                    "Sebagian daftar chapter gagal dimuat; " +
                        "judul sementara ditampilkan."
                else -> ""
            },
            chapterListComplete = complete
        )
    }

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "rn_content_v2_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { raw ->
            ProviderPayload.isHtml(raw, "chapter-content") &&
                parseContent(raw) != null
        } ?: return null
        return parseContent(html)
    }

    internal fun parseCatalog(html: String): List<Novel> {
        val heading = Regex(
            """<h2[^>]*>\s*<a href="/novel/([^"/]+)">([\s\S]*?)</a>""",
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
            val after = html.substring(
                m.range.last,
                (m.range.last + 2500).coerceAtMost(html.length)
            )
            val progress = Regex("""(\d+)\s*/\s*(\d+)\s*chapter""")
                .find(after)
            val total = progress?.groupValues?.get(2)?.toIntOrNull() ?: 0
            // Card carries author + genre tags right after the
            // heading; catalog genre was always "Novel" and
            // Adult/Mature titles entered ungated (audit
            // 23 Dec 2026).
            val cardGenres = Regex(
                """card-genres">([\s\S]{0,800}?)</div>"""
            ).find(after)?.groupValues?.get(1)?.let { row ->
                Regex(""">([^<]+)</a>""").findAll(row)
                    .map { htmlText(it.groupValues[1]) }
                    .filter { it.isNotBlank() }.toList()
            }.orEmpty()
            val author = Regex(
                """href="/author/[^"]+">\s*([^<]+?)\s*</a>"""
            ).find(after)?.groupValues?.get(1)
                ?.let(::htmlText).orEmpty()
            providerNovel(
                this, slug, title,
                coverUrl = absoluteUrl(BASE, cover),
                status = when {
                    statusWindow.contains("status-completed") ->
                        "Completed"
                    statusWindow.contains("status-ongoing") ->
                        "Ongoing"
                    else -> STATUS_UNKNOWN
                },
                chapters = total,
                genres = normalizeGenres(cardGenres),
                author = author,
                language = LANG,
                isAdult = hasAdultGenre(cardGenres)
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
        val genres = allGenres.take(6)
        // Detail carries "Status OnGoing/Completed" text; the
        // catalog badge alone used to flip Completed back to
        // Ongoing here (audit 23 Dec 2026).
        val detailStatus = Regex(
            """Status\s+(OnGoing|Ongoing|Completed|Tamat)""",
            RegexOption.IGNORE_CASE
        ).find(htmlText(html))?.groupValues?.get(1)?.let {
            if (it.equals("ongoing", true)) "Ongoing" else "Completed"
        } ?: STATUS_UNKNOWN
        val author = Regex("""href="/author/[^"]+">\s*([^<]+?)\s*</a>""")
            .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        // Synopsis moved to div.summary-text (verified live
        // 1 Jan 2027); synopsis-full is dead markup and the
        // og:description fallback is truncated.
        val synopsis = scopedHtml(
            html,
            Regex("""<div class="summary-text">"""),
            "div"
        )?.let { htmlParagraphs(it) }
            ?.takeIf { it.isNotBlank() }
            ?: Regex("""synopsis-full"[^>]*>([\s\S]*?)</p>""")
                .find(html)?.groupValues?.get(1)?.let(::htmlText)
            ?: Regex("""<meta property="og:description" content="([^"]+)"""")
                .find(html)?.groupValues?.get(1)?.let(::htmlText).orEmpty()
        val ratingText = Regex(
            """rating-text">\s*([\d.]+)\s*/\s*5\s*\((\d+)\s*votes?\)"""
        ).find(html)
        val rating = ratingText?.groupValues?.get(1)
            ?.toDoubleOrNull() ?: 0.0
        val votes = ratingText?.groupValues?.get(2)
            ?.toIntOrNull() ?: 0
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
            genres = normalizeGenres(genres),
            author = author,
            language = LANG,
            synopsis = synopsis,
            chaptersList = chapters,
            rating = rating.coerceIn(0.0, 5.0),
            totalVotes = votes,
            isAdult = hasAdultGenre(allGenres)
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
            // wait_state other than "none" is a timed lock
            // with empty body, same as premium_locked: 75/164
            // chapters of a sampled title (audit 23 Dec 2026).
            val waitState = obj.optString("wait_state", "none")
            if (!obj.optBoolean("published", true) ||
                obj.optBoolean("premium_locked", false) ||
                (waitState.isNotBlank() &&
                    !waitState.equals("none", true))
            ) {
                locked.add(num)
                val lockedTitle = obj.optString("title")
                    .replace("**", "").trim()
                if (lockedTitle.isNotBlank()) out[num] = lockedTitle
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
