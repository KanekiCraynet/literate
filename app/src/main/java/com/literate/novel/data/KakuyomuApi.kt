package com.literate.novel.data

import org.json.JSONObject

/**
 * Kakuyomu (kakuyomu.jp), Japanese Next.js SSR verified live
 * 22-23 Dec 2026. Search/detail parse the Apollo state in
 * __NEXT_DATA__ (CSS classes are hashed); the genre recent_works
 * page is legacy SSR without __NEXT_DATA__ (catalog always empty,
 * audit 23 Dec 2026), so the catalog rides the empty-query search
 * page, which carries the same Apollo works. Episodes are legacy
 * HTML with div.widget-episodeBody plus extra attributes. Work
 * ids exceed Long range, so ids stay strings end to end.
 */
internal object KakuyomuApi : NovelProvider {
    override val prefix = "kk_"
    override val displayName = "Kakuyomu"
    override val hosts = setOf("kakuyomu.jp", "www.kakuyomu.jp")
    override val needsTranslation = true
    private const val BASE = "https://kakuyomu.jp"
    private const val LANG = "Japanese (Kakuyomu, Auto-ID)"

    // Live markup carries extra attributes after the class
    // (js-episode-body, data-viewer-*): allow anything around it.
    private val EPISODE_BODY = Regex(
        """<div[^>]*class="[^"]*widget-episodeBody[^"]*"[^>]*>"""
    )

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val url = "$BASE/search?q=${encodeQuery(query)}&page=$p"
        val html = providerGet(
            "kk_cat_${p}_${query.hashCode()}", url, hosts,
            htmlValidator("__NEXT_DATA__")
        ) ?: return NovelPage(emptyList(), false)
        val novels = parseWorks(html)
        return NovelPage(novels, novels.size >= 20)
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        if (!slug.all { it.isDigit() } || slug.isBlank()) return null
        val html = providerGet(
            "kk_detail_$slug", "$BASE/works/$slug", hosts,
            htmlValidator("__NEXT_DATA__")
        ) ?: return null
        return parseDetail(slug, html)
    }

    override suspend fun fetchContent(url: String): String? {
        // robots.txt disallows the /read suffix; plain episode URL only.
        if (url.endsWith("/read")) return null
        // Validator matches the parser anchor exactly: a page
        // whose episode body the regex cannot scope must not
        // enter the cache as a valid-but-unparseable chapter.
        val html = providerGet(
            "kk_content_${LiterateCache.sha256Hex(url)}", url, hosts
        ) { raw ->
            ProviderPayload.isHtml(raw) &&
                EPISODE_BODY.containsMatchIn(raw)
        } ?: return null
        return parseContent(html)
    }

    internal fun apolloState(html: String): JSONObject? {
        val json = Regex(
            """<script id="__NEXT_DATA__" type="application/json">([\s\S]*?)</script>"""
        ).find(html)?.groupValues?.get(1) ?: return null
        return runCatching {
            JSONObject(json)
                .optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?.optJSONObject("__APOLLO_STATE__")
        }.getOrNull()
    }

    private fun workToNovel(
        apollo: JSONObject,
        work: JSONObject,
        chaptersList: List<ChapterItem> = emptyList()
    ): Novel? {
        val id = work.optString("id").trim()
        val title = work.optString("title").trim()
        if (id.isBlank() || title.isBlank()) return null
        val authorRef = work.optJSONObject("author")?.optString("__ref").orEmpty()
        val author = apollo.optJSONObject(authorRef)?.let {
            it.optString("activityName").ifBlank { it.optString("name") }
        }.orEmpty()
        val tags = work.optJSONArray("tagLabels")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
                .filter { it.isNotBlank() }
        }.orEmpty()
        val genre = work.optString("genre").lowercase()
            .replaceFirstChar { it.uppercase() }
        return providerNovel(
            this, id, title,
            coverUrl = work.optString("ogImageUrl"),
            status = if (work.optString("serialStatus") == "COMPLETED") {
                "Completed"
            } else "Ongoing",
            chapters = work.optInt("publicEpisodeCount", chaptersList.size),
            genres = (listOfNotNull(genre.takeIf { it.isNotBlank() }) + tags)
                .distinct().take(4),
            author = author,
            language = LANG,
            synopsis = work.optString("introduction").trim()
                .ifBlank { work.optString("catchphrase").trim() },
            chaptersList = chaptersList,
            isAdult = work.optBoolean("isSexual", false)
        )
    }

    internal fun parseWorks(html: String): List<Novel> {
        val apollo = apolloState(html) ?: return emptyList()
        val out = ArrayList<Novel>()
        val keys = apollo.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.startsWith("Work:")) continue
            val work = apollo.optJSONObject(key) ?: continue
            workToNovel(apollo, work)?.let { out.add(it) }
        }
        return out.distinctBy { it.id }
    }

    internal fun parseDetail(slug: String, html: String): Novel? {
        val apollo = apolloState(html) ?: return null
        val work = apollo.optJSONObject("Work:$slug") ?: return null
        val episodeIds = Regex("""/works/$slug/episodes/(\d+)""")
            .findAll(html).map { it.groupValues[1] }
            .distinct().toList()
        val chapters = episodeIds.mapIndexed { index, episodeId ->
            val title = apollo.optJSONObject("Episode:$episodeId")
                ?.optString("title")?.trim().orEmpty()
            ChapterItem(
                number = index + 1,
                title = title.ifBlank { "Episode ${index + 1}" },
                externalUrl = "$BASE/works/$slug/episodes/$episodeId"
            )
        }
        return workToNovel(apollo, work, chapters)
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(html, EPISODE_BODY, "</div>")
            ?: return null
        val paragraphs = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
            .findAll(body)
            .map { htmlText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .toList()
        return paragraphs.joinToString("\n\n").takeIf { it.length > 40 }
    }
}
