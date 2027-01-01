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
        val (novels, hasNext) = parseSearch(html)
        return NovelPage(novels, hasNext)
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
        // LOVE_STORY etc. normalized to the filter vocabulary
        // (Romance), never "Love_story" (audit 23 Dec 2026).
        // tagLabels are raw Japanese and never matched a
        // filter; common ones map to the same vocabulary,
        // unmapped tags drop instead of polluting the chips.
        val genre = normalizeGenre(work.optString("genre"))
        val mappedTags = tags.flatMap { kakuyomuTagGenres(it) }
        return providerNovel(
            this, id, title,
            coverUrl = work.optString("ogImageUrl"),
            status = when (work.optString("serialStatus")) {
                "COMPLETED" -> "Completed"
                "RUNNING" -> "Ongoing"
                else -> STATUS_UNKNOWN
            },
            chapters = work.optInt("publicEpisodeCount", chaptersList.size),
            genres = normalizeGenres(
                listOfNotNull(genre.takeIf { it.isNotBlank() }) +
                    mappedTags
            ),
            author = author,
            language = LANG,
            synopsis = work.optString("introduction").trim()
                .ifBlank { work.optString("catchphrase").trim() },
            chaptersList = chaptersList,
            releaseYear = work.optString("publishedAt")
                .take(4).toIntOrNull() ?: 0,
            // One age-gate policy (23 Dec 2026): sexual or
            // violent/cruel signals gate the title, same as
            // Syosetsu R15/zankoku. R15 stays gated per owner.
            isAdult = work.optBoolean("isSexual", false) ||
                work.optBoolean("isViolent", false) ||
                work.optBoolean("isCruel", false) ||
                hasAdultGenre(mappedTags)
        )
    }

    /** Common Kakuyomu tagLabels in the Jelajah filter
     * vocabulary; empty for tags with no filter equivalent. */
    internal fun kakuyomuTagGenres(tag: String): List<String> {
        val mapped = when (tag.trim()) {
            "異世界転生" -> listOf("Isekai", "Reincarnation")
            "異世界転移", "異世界" -> listOf("Isekai")
            "ハーレム", "逆ハーレム" -> listOf("Harem")
            "ラブコメ" -> listOf("Romance", "Comedy")
            "恋愛", "悪役令嬢", "婚約破棄", "乙女ゲーム",
            "百合", "BL", "GL" -> listOf("Romance")
            "ファンタジー", "魔法", "剣と魔法" -> listOf("Fantasy")
            "冒険", "ダンジョン", "現代ダンジョン" ->
                listOf("Adventure")
            "バトル", "アクション", "無双" -> listOf("Action")
            "コメディ", "ギャグ" -> listOf("Comedy")
            "シリアス", "ドラマ" -> listOf("Drama")
            "ホラー" -> listOf("Horror")
            "ミステリー", "推理" -> listOf("Mystery")
            "学園", "学校" -> listOf("School Life")
            "ほのぼの", "日常", "スローライフ" ->
                listOf("Slice of Life")
            "SF", "宇宙" -> listOf("Sci-Fi")
            "ロボット" -> listOf("Mecha")
            "歴史", "戦国", "時代劇" -> listOf("Historical")
            "武侠" -> listOf("Wuxia")
            "仙侠", "修仙" -> listOf("Xianxia")
            "チート", "スキル", "ステータス", "レベルアップ",
            "VRMMO", "MMO" -> listOf("System")
            "復讐" -> listOf("Tragedy")
            "ヤンデレ", "心理" -> listOf("Psychological")
            "超能力", "妖怪", "吸血鬼", "幽霊" ->
                listOf("Supernatural")
            "少女" -> listOf("Shoujo")
            "少年" -> listOf("Shounen")
            "青年" -> listOf("Seinen")
            "女性向け" -> listOf("Josei")
            "スポーツ" -> listOf("Sports")
            "R15", "成人向け" -> listOf("Mature")
            "残酷", "残酷な描写あり", "グロ" -> listOf("Dark")
            "エッチ", "えっち" -> listOf("Ecchi")
            else -> emptyList()
        }
        // 主人公最強（人脈）-style variants share the prefix.
        return mapped.ifEmpty {
            if (tag.startsWith("主人公最強")) listOf("Action")
            else emptyList()
        }
    }

    /**
     * Search results are only the searchWorks nodes. The page
     * also carries 20 hotWorks recommendations; listing every
     * Work: in Apollo turned a 0-result query into 20 fake
     * results with hasNext forever (audit 23 Dec 2026).
     * hasNext/totalCount come from the connection itself.
     */
    internal fun parseSearch(html: String): Pair<List<Novel>, Boolean> {
        val apollo = apolloState(html) ?: return emptyList<Novel>() to false
        val root = apollo.optJSONObject("ROOT_QUERY")
            ?: return emptyList<Novel>() to false
        val searchKey = root.keys().asSequence()
            .firstOrNull { it.startsWith("searchWorks") }
            ?: return emptyList<Novel>() to false
        val connection = root.optJSONObject(searchKey)
            ?: return emptyList<Novel>() to false
        val nodes = connection.optJSONArray("nodes")
        val out = ArrayList<Novel>()
        if (nodes != null) {
            for (i in 0 until nodes.length()) {
                val ref = nodes.optJSONObject(i)
                    ?.optString("__ref").orEmpty()
                val work = apollo.optJSONObject(ref) ?: continue
                workToNovel(apollo, work)?.let { out.add(it) }
            }
        }
        val hasNext = connection.optJSONObject("pageInfo")
            ?.optBoolean("hasNextPage", false) ?: false
        return out.distinctBy { it.id } to hasNext
    }

    internal fun parseWorks(html: String): List<Novel> =
        parseSearch(html).first

    internal fun parseDetail(slug: String, html: String): Novel? {
        val apollo = apolloState(html) ?: return null
        val work = apollo.optJSONObject("Work:$slug") ?: return null
        // Full episode list from the Apollo table of contents:
        // the HTML only links the first ~7 episodes, so a
        // 160-episode work listed 7 chapters (audit 23 Dec
        // 2026). HTML links stay as fallback only.
        val tocEpisodeIds = ArrayList<String>()
        val tocRefs = work.optJSONArray("tableOfContentsV2")
        if (tocRefs != null) {
            for (i in 0 until tocRefs.length()) {
                val ref = tocRefs.optJSONObject(i)
                    ?.optString("__ref").orEmpty()
                val unions = apollo.optJSONObject(ref)
                    ?.optJSONArray("episodeUnions") ?: continue
                for (j in 0 until unions.length()) {
                    val epRef = unions.optJSONObject(j)
                        ?.optString("__ref").orEmpty()
                    val epId = epRef.removePrefix("Episode:")
                    if (epId.isNotBlank() && epId != epRef) {
                        tocEpisodeIds.add(epId)
                    }
                }
            }
        }
        val episodeIds = tocEpisodeIds.distinct().ifEmpty {
            Regex("""/works/$slug/episodes/(\d+)""")
                .findAll(html).map { it.groupValues[1] }
                .distinct().toList()
        }
        val titles = episodeIds.map { episodeId ->
            apollo.optJSONObject("Episode:$episodeId")
                ?.optString("title")?.trim().orEmpty()
        }
        // Source episode numbers (第N話) as progress keys;
        // unnumbered specials never shift real episodes.
        val numbered = assignSourceNumbers(
            titles.mapIndexed { i, t -> t.ifBlank { "Episode ${i + 1}" } }
        )
        val chapters = episodeIds.mapIndexed { index, episodeId ->
            ChapterItem(
                number = numbered.numbers[index],
                title = titles[index]
                    .ifBlank { "Episode ${index + 1}" },
                externalUrl = "$BASE/works/$slug/episodes/$episodeId"
            )
        }
        val novel = workToNovel(apollo, work, chapters) ?: return null
        val publicCount = work.optInt("publicEpisodeCount", 0)
        return novel.copy(
            // Catalog cover: ogImageUrl is absent on search
            // works; detail og:image fills it when present.
            coverUrl = novel.coverUrl.ifBlank {
                Regex(
                    """<meta property="og:image" content="([^"]+)""""
                ).find(html)?.groupValues?.get(1).orEmpty()
            },
            chapters = maxOf(publicCount, chapters.size),
            chapterListComplete = if (tocEpisodeIds.isNotEmpty()) {
                publicCount == 0 || chapters.size >= publicCount
            } else {
                publicCount in 1..chapters.size
            },
            volumeEncodedChapters = numbered.volumeEncoded
        )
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
