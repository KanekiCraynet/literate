package com.literate.novel.data

import org.json.JSONObject
import java.net.URLEncoder

/**
 * Kaori Translation (kaoritranslation.blogspot.com), Blogger fan
 * translation verified live 22 Dec 2026. Series are Blogger labels;
 * catalog/search group recent feed entries by label, detail reads
 * the label summary feed in 50-post chunks (full-content feed is
 * heavy; summary verified live 22 Dec 2026),
 * chapter body comes from the post page .post-body (single-quoted
 * class live, audit 23 Dec 2026). The summary feed caps at 24
 * entries whatever max-results asks, so paging advances by the
 * actual entry count, never by the requested chunk.
 */
internal object KaoriTranslationApi : NovelProvider {
    override val prefix = "kt_"
    override val displayName = "Kaori Translation"
    override val hosts = setOf("kaoritranslation.blogspot.com")
    private const val BASE = "https://kaoritranslation.blogspot.com"
    private const val LANG = "Bahasa Indonesia (Kaori Translation)"
    private const val LANG_EN = "English (Kaori Translation)"

    /** [ENG] series are English fan translations mislabeled
     * Indonesian, so auto-translate never ran (audit 23 Dec
     * 2026). Detected from the label/title prefix. */
    internal fun isEnglishSeries(label: String): Boolean =
        label.trimStart().startsWith("[ENG]", ignoreCase = true)

    internal fun languageOf(label: String): String =
        if (isEnglishSeries(label)) LANG_EN else LANG
    private const val CHUNK = 24

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        // Feed pages return a variable raw count (24, then 16),
        // so start-index=(p-1)*24+1 skipped entries 41-48
        // forever (audit 23 Dec 2026). Walk chunks advancing
        // by the raw count actually returned, then slice the
        // entry window for this page. Chunks are cached.
        val wanted = p * CHUNK
        val entries = ArrayList<FeedEntry>()
        var total = Int.MAX_VALUE
        var fetchedRaw = 0
        var start = 1
        // Window slices kept entries, so walk until enough
        // kept entries arrived (blank entries dropped by the
        // parser must not shift page boundaries).
        while (entries.size < wanted && fetchedRaw < total &&
            start <= 5000
        ) {
            val url = buildString {
                append("$BASE/feeds/posts/summary?alt=json")
                append("&max-results=$CHUNK&start-index=$start")
                if (query.isNotBlank()) {
                    append("&q=${encodeQuery(query)}")
                }
            }
            val raw = providerGet(
                "kt_cat_${start}_${query.hashCode()}", url, hosts
            ) { ProviderPayload.isJsonObjectField(it, "feed") }
                ?: break
            val parsed = parseFeedPage(raw)
            total = parsed.first
            if (parsed.third == 0) break
            entries.addAll(parsed.second)
            fetchedRaw += parsed.third
            start += parsed.third
        }
        val window = entries.drop((p - 1) * CHUNK).take(CHUNK)
        val novels = groupFeedNovels(window)
        val hasNext = entries.size > p * CHUNK ||
            (total != Int.MAX_VALUE && fetchedRaw < total)
        return NovelPage(novels, hasNext)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        // slug is the Blogger label (series name).
        if (slug.isBlank() || slug.length > 200) return null
        val encoded = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
        val entries = ArrayList<FeedEntry>()
        var total = Int.MAX_VALUE
        var fetchedRaw = 0
        var start = 1
        while (fetchedRaw < total && start <= 5000) {
            val url = "$BASE/feeds/posts/summary/-/$encoded" +
                "?alt=json&max-results=$CHUNK&start-index=$start"
            val raw = providerGet(
                "kt_detail_${slug.hashCode()}_$start", url, hosts
            ) { ProviderPayload.isJsonObjectField(it, "feed") }
                // A failed later page must not publish the newest
                // chunk renumbered from 1 as the complete list.
                ?: return null
            val parsed = parseFeedPage(raw)
            total = parsed.first
            if (parsed.third == 0) break
            entries.addAll(parsed.second)
            fetchedRaw += parsed.third
            // Advance by raw feed positions returned (24 cap),
            // not requested chunk or post-filter count: jumping
            // 50 skipped posts 25-50, and dropped blank entries
            // would repeat the next entry (audit + CodeAnt).
            start += parsed.third
        }
        if (entries.isEmpty()) return null
        // Never publish a partial list renumbered as complete.
        if (fetchedRaw < total) return null
        // Landing entry summary prints Genre/Author/Status/
        // Year; parse it before dropping it from chapters.
        val meta = landingMetaOf(
            entries.filter { isLandingEntry(it.title, slug) }
        )
        val ordered = entries.reversed()
            .filterNot { isLandingEntry(it.title, slug) }
        // Source (volume, chapter) numbers as progress keys:
        // prolog/ilustrasi take chapter 0 of their volume and
        // never shift Chapter 1 (owner decision 23 Dec 2026).
        val numbered = assignSourceNumbers(
            ordered.map { it.title },
            ordered.map { it.link }
        )
        val chapters = ordered.mapIndexed { index, entry ->
            ChapterItem(
                number = numbered.numbers[index],
                title = entry.title,
                externalUrl = entry.link
            )
        }
        return providerNovel(
            this, slug, slug,
            coverUrl = entries.firstNotNullOfOrNull { it.thumbnail } ?: "",
            status = meta.status,
            genres = meta.genres,
            author = meta.author,
            synopsis = meta.synopsis,
            releaseYear = meta.year,
            isAdult = hasAdultGenre(meta.genres),
            chapters = chapters.size,
            language = languageOf(slug),
            chaptersList = chapters,
            volumeEncodedChapters = numbered.volumeEncoded
        )
    }

    override suspend fun fetchContent(url: String): String? {
        // Validator matches the parser anchor (either quote
        // style): an unparseable page must not cache as valid.
        val html = providerGet(
            "kt_content_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { raw ->
            ProviderPayload.isHtml(raw) &&
                POST_BODY.containsMatchIn(raw)
        } ?: return null
        return parseContent(html)
    }

    // Live Blogger markup single-quotes the class attribute.
    private val POST_BODY = Regex(
        """<div class=['"]post-body[^'"]*['"][^>]*>"""
    )

    /** Series landing post ("<Title> [LN] Bahasa Indonesia"):
     * carries the label but no chapter marker; it is not a
     * chapter and must not shift numbering. */
    internal fun isLandingEntry(title: String, label: String): Boolean {
        val t = title.lowercase()
        val markers = listOf(
            "chapter", "bab", "volume", "vol.", "short story",
            "prolog", "epilog", "ilustrasi", "illustration",
            "interlude", "side story", "extra"
        )
        if (markers.any { Regex("""(?<![a-z])""" + Regex.escape(it) + """(?![a-z])""").containsMatchIn(t) }) return false
        val labelCore = label.lowercase()
            .substringBefore(":").trim()
            .takeIf { it.length >= 4 } ?: label.lowercase().trim()
        return labelCore.isNotBlank() &&
            (t.contains("[ln]") ||
                t.contains("bahasa indonesia")) &&
            Regex("(?<![a-z])" + Regex.escape(labelCore) + "(?![a-z])")
                .containsMatchIn(t)
    }

    internal data class FeedEntry(
        val title: String,
        val link: String,
        val labels: List<String>,
        val thumbnail: String?,
        val summary: String = ""
    )

    internal fun parseFeed(raw: String): Pair<Int, List<FeedEntry>> =
        parseFeedPage(raw).let { it.first to it.second }

    /** Total, kept entries, raw entry count before filtering. */
    internal fun parseFeedPage(
        raw: String
    ): Triple<Int, List<FeedEntry>, Int> {
        val feed = runCatching { JSONObject(raw).optJSONObject("feed") }
            .getOrNull() ?: return Triple(0, emptyList(), 0)
        val total = feed.optJSONObject("openSearch\$totalResults")
            ?.optString("\$t")?.toIntOrNull() ?: 0
        val arr = feed.optJSONArray("entry") ?: return Triple(total, emptyList(), 0)
        val entries = ArrayList<FeedEntry>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val title = e.optJSONObject("title")?.optString("\$t").orEmpty()
            val links = e.optJSONArray("link")
            var link = ""
            if (links != null) {
                for (j in 0 until links.length()) {
                    val l = links.optJSONObject(j) ?: continue
                    if (l.optString("rel") == "alternate") {
                        link = l.optString("href")
                        break
                    }
                }
            }
            if (title.isBlank() || link.isBlank()) continue
            val cats = e.optJSONArray("category")
            val labels = ArrayList<String>()
            if (cats != null) {
                for (j in 0 until cats.length()) {
                    val term = cats.optJSONObject(j)?.optString("term").orEmpty()
                    if (term.isNotBlank()) labels.add(term)
                }
            }
            val thumb = e.optJSONObject("media\$thumbnail")
                ?.optString("url")?.takeIf { it.isNotBlank() }
                ?.replace(Regex("""/s\d+(-c)?/"""), "/s400/")
            val summary = e.optJSONObject("summary")
                ?.optString("\$t").orEmpty()
            entries.add(
                FeedEntry(title, link, labels, thumb, summary)
            )
        }
        return Triple(total, entries, arr.length())
    }

    internal fun parseFeedNovels(raw: String): List<Novel> =
        groupFeedNovels(parseFeed(raw).second)

    internal fun groupFeedNovels(entries: List<FeedEntry>): List<Novel> {
        val byLabel = LinkedHashMap<String, FeedEntry>()
        for (entry in entries) {
            for (label in entry.labels) {
                if (label.length < 3) continue
                if (!byLabel.containsKey(label)) byLabel[label] = entry
            }
        }
        return byLabel.map { (label, entry) ->
            // A landing entry in the window carries the
            // series genre/author/status in its summary.
            val meta = landingMetaOf(
                entries.filter {
                    label in it.labels &&
                        isLandingEntry(it.title, label)
                }
            )
            providerNovel(
                this, label, label,
                coverUrl = entry.thumbnail ?: "",
                status = meta.status,
                genres = meta.genres,
                author = meta.author,
                synopsis = meta.synopsis,
                releaseYear = meta.year,
                isAdult = hasAdultGenre(meta.genres),
                language = languageOf(label)
            )
        }
    }

    /**
     * Merge landing-post metadata field by field. Selecting
     * only a landing whose genre parsed discarded author,
     * status, year, and synopsis from landings that state
     * those but no genre (or whose genre line did not parse).
     */
    internal fun landingMetaOf(landing: List<FeedEntry>): LandingMeta {
        val metas = landing.map { parseLandingMeta(it.summary) }
        return LandingMeta(
            author = metas.firstOrNull { it.author.isNotBlank() }
                ?.author.orEmpty(),
            genres = metas.firstOrNull { it.genres.isNotEmpty() }
                ?.genres.orEmpty(),
            status = metas.firstOrNull {
                it.status != STATUS_UNKNOWN
            }?.status ?: STATUS_UNKNOWN,
            year = metas.firstOrNull { it.year != 0 }?.year ?: 0,
            synopsis = metas.firstOrNull {
                it.synopsis.isNotBlank()
            }?.synopsis.orEmpty()
        )
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(html, POST_BODY, "</div>")
            ?: return null
        return htmlParagraphs(body).takeIf { it.length > 40 }
    }
}
