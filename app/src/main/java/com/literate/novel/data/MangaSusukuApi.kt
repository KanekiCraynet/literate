package com.literate.novel.data

import com.literate.novel.core.network.FetchResult
import com.literate.novel.core.network.ResilientHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * MangaSusuku (18+) hybrid: catalog, search, and detail come direct
 * from mangasusuku.com (real slugs, status, type, genres, author,
 * freshest chapters); Sanka Vollerei REST is the fallback when the
 * site markup/fetch fails, and for chapter pages when the direct
 * reader payload is empty. Verified live 2 Jan 2027: Sanka detail
 * lagged direct by chapters and dropped genres/info.
 */
object MangaSusukuApi {
    private const val API_BASE = "https://www.sankavollerei.web.id/comic/mangasusuku"
    val ALLOWED_HOSTS = setOf("mangasusuku.com", "www.mangasusuku.com")

    @Volatile
    var lastDetailError: String? = null
        private set

    /** Normal catalog: 6 s cap, direct gets the first half. */
    internal const val CATALOG_DIRECT_BUDGET_MS = 3000L

    /** Generic-adult search catalog: 2.8 s adult bound. */
    internal const val SEARCH_CATALOG_DIRECT_BUDGET_MS = 1400L

    /** Reader: 18 s cap, direct gets the first half. */
    internal const val READER_DIRECT_BUDGET_MS = 9000L

    private val apiHosts = setOf("www.sankavollerei.web.id")
    private val siteHosts = setOf("mangasusuku.com", "www.mangasusuku.com")

    private fun fetchJson(url: String): Pair<JSONObject?, FetchResult> {
        val result = ResilientHttp.getText(url, apiHosts)
        val body = result.body ?: return null to result
        val json = runCatching { JSONObject(body) }.getOrNull()
        return if (json != null && json.optBoolean("success")) json to result
        else null to result.copy(body = null, failure = com.literate.novel.core.network.FetchFailure.HTTP,
            httpCode = if (result.httpCode in 200..299) 500 else result.httpCode)
    }

    private fun httpGetJson(url: String): JSONObject? = fetchJson(url).first

    /**
     * Sanka list items carry no slug; the title-derived slug is wrong
     * whenever the site slug differs (e.g. "Agensi Perselingkuhan" is
     * affair-agency). The site redirects /komik/<derived>/ to the real
     * slug, so resolve it there and retry detail with the real slug.
     */
    internal fun slugFromFinalUrl(finalUrl: String): String? {
        val path = runCatching { java.net.URL(finalUrl).path }.getOrNull() ?: return null
        val parts = path.trim('/').split('/').filter { it.isNotBlank() }
        return if (parts.size >= 2 && parts[0] == "komik") parts[1] else null
    }

    private fun resolveRealSlug(derivedSlug: String): String? {
        val result = ResilientHttp.getText(
            "https://mangasusuku.com/komik/$derivedSlug/", siteHosts
        )
        return slugFromFinalUrl(result.finalUrl)?.takeIf { it != derivedSlug }
    }

    /**
     * Validated cache: only a Sanka success envelope carrying the shape
     * [validate] accepts is written or served (fresh or stale). An error
     * payload with HTTP 200 used to lock the provider for 24h.
     */
    private fun cachedJson(
        cacheKey: String,
        url: String,
        validate: (String) -> Boolean
    ): JSONObject? {
        val raw = LiterateCache.cachedApiResponse(
            cacheKey,
            validate
        ) { httpGetJson(url)?.toString() } ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun cachedHtml(
        cacheKey: String,
        url: String,
        marker: String
    ): String? = LiterateCache.cachedApiResponse(
        cacheKey, { it.contains(marker) }
    ) { ResilientHttp.getText(url, siteHosts).body }

    internal fun decodeHtml(raw: String): String {
        var out = raw.replace(Regex("<[^>]+>"), " ")
        out = out.replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#039;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ")
        out = Regex("&#(\\d+);").replace(out) {
            val codePoint = it.groupValues[1].toIntOrNull()
            if (codePoint != null &&
                Character.isValidCodePoint(codePoint) &&
                codePoint !in 0xD800..0xDFFF
            ) {
                String(Character.toChars(codePoint))
            } else {
                ""
            }
        }
        return out.replace(Regex("\\s+"), " ").trim()
    }

    /** Direct catalog/search cards (`bsx`): real slug, cover,
     * completed badge, latest chapter. Type/genres live on detail. */
    internal fun parseDirectList(html: String): List<ComicItem> {
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        val card = Regex(
            """class="bsx">\s*<a href="https?://(?:www\.)?mangasusuku\.com/komik/([^/"]+)/" title="([^"]*)"([\s\S]*?)(?=class="bsx">|</div></div></div><div class="pagination|$)"""
        )
        for (m in card.findAll(html)) {
            val slug = m.groupValues[1].trim()
            val title = ComicRepository.cleanComicTitle(
                decodeHtml(m.groupValues[2])
            )
            if (slug.isBlank() || title.isBlank() || !seen.add(slug)) continue
            val block = m.groupValues[3]
            val cover = Regex("""<img[^>]+(?:data-src|src)="([^"]+)"""")
                .find(block)?.groupValues?.get(1).orEmpty()
            val chapter = Regex("""class="epxs">([^<]+)""")
                .find(block)?.groupValues?.get(1).orEmpty()
            val chapterNum = Regex("""(\d+)""").find(chapter)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            result.add(
                ComicItem(
                    // Stable ID from title (pre-direct parser); real
                    // site slug lives in path for fetching, so
                    // bookmarks/progress keep resolving.
                    id = "ms_${slugify(title).ifBlank { slug }}",
                    title = title,
                    type = ComicType.MANGA,
                    path = "https://mangasusuku.com/komik/$slug/",
                    coverUrl = cover,
                    status = if (block.contains("status Completed"))
                        "Completed" else "Unknown",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = chapterNum,
                    isAdult = true
                )
            )
        }
        return result
    }

    private fun slugify(title: String): String = title.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')

    internal data class SusukuChapterRow(
        val value: Double,
        val suffixRank: Double,
        val chapter: ComicChapter
    )

    /** Leading chapter value plus suffix tie-break ("37 b"). */
    internal fun chapterValueAndSuffix(text: String): Pair<Double, Double> {
        val match = Regex("""(\d+(?:\.\d+)?)""").find(text)
            ?: return Double.MAX_VALUE to 0.0
        val suffix = text.substring(match.range.last + 1)
            .trim().lowercase()
        val tie = when {
            suffix.isBlank() -> 0.0
            suffix.length == 1 && suffix[0] in 'a'..'z' ->
                (suffix[0] - 'a' + 1) / 100.0
            else -> 0.005
        }
        return (match.groupValues[1].toDoubleOrNull()
            ?: Double.MAX_VALUE) to tie
    }

    /** Number attached to a chapter keyword, not a volume prefix. */
    internal fun chapterKeywordValue(title: String): Double? =
        Regex(
            """(?i)\b(?:chapter|ch|episode|ep)\.?\s*(\d+(?:\.\d+)?)"""
        ).find(title)?.groupValues?.get(1)?.toDoubleOrNull()

    /**
     * Display order is chapter value, then suffix (37 a
     * before 37 b).
     * Identity decision (2 Jan 2027): no silent migration.
     * Saved progress keys on [ComicChapter.number] with no
     * chapter path, and pre-direct Sanka assigned positional
     * identities in numeric-only stable order over its
     * newest-first list (37 b = 1, 37 a = 2). Ambiguous or
     * short lists therefore keep that legacy identity per
     * path while displaying in correct order; renumbering to
     * display position would reopen the wrong chapter.
     * Whole, distinct labels on 3+ lists keep label identity,
     * which sanitizeChapters already assigned on both routes.
     */
    internal fun orderSusukuChapters(
        rows: List<SusukuChapterRow>
    ): List<ComicChapter> {
        fun displayValue(row: SusukuChapterRow): Double =
            chapterKeywordValue(row.chapter.title) ?: row.value
        // Historical pipeline: provider sorted by the first
        // number in the title (the volume in "Vol 2 Chapter 1")
        // and numbered 1..N; sanitizeChapters then stable-sorted
        // that list by the chapter-keyword number and, for an
        // ambiguous list of 3+, renumbered in that order. Saved
        // identities are that sanitized rank, not the raw
        // provider number. Short lists were never renumbered,
        // so they keep the raw provider identity. Equal chapter
        // values keep provider order, preserving 37 b = 1,
        // 37 a = 2 while display order is a before b.
        val providerOrder = rows.sortedBy {
            chapterValueAndSuffix(it.chapter.title).first
        }
        val legacyIdentity = HashMap<String, Int>()
        val identityOrder = if (rows.size >= 3) {
            providerOrder.sortedBy { displayValue(it) }
        } else {
            providerOrder
        }
        identityOrder.forEachIndexed { idx, row ->
            legacyIdentity[row.chapter.path] = idx + 1
        }
        val usableLabels = rows.size >= 3 &&
            rows.all {
                displayValue(it) > 0 &&
                    displayValue(it) ==
                    displayValue(it).toInt().toDouble()
            } &&
            rows.map { displayValue(it) }.distinct().size == rows.size
        return rows.sortedWith(
            compareBy<SusukuChapterRow> { displayValue(it) }
                .thenBy { it.suffixRank }
        ).map { row ->
            if (usableLabels) {
                row.chapter.copy(number = displayValue(row).toInt())
            } else {
                row.chapter.copy(
                    number = legacyIdentity[row.chapter.path] ?: 0
                )
            }
        }
    }

    /**
     * Direct stage with a reserved Sanka fallback. The direct
     * request blocks on synchronous HTTP (9 s connect, 14 s
     * read, retries), so awaiting it inline let one stalled
     * request eat the whole search budget and abandon
     * MangaSusuku before a cached Sanka response could answer.
     * Run it detached, abandon the await at [directBudgetMs],
     * and always leave the caller time for Sanka. A null list
     * is a failed stage; an empty list is a successful
     * no-match. Both stages failing (or one failing beside a
     * successful empty) is partial for search callers.
     */
    internal suspend fun directThenSanka(
        directBudgetMs: Long,
        failOnError: Boolean,
        direct: () -> List<ComicItem>?,
        sanka: () -> List<ComicItem>?
    ): List<ComicItem> {
        val deferred = CoroutineScope(Dispatchers.IO).async {
            runCatching { direct() }.getOrNull()
        }
        val directRows = try {
            withTimeoutOrNull(directBudgetMs) { deferred.await() }
        } catch (e: CancellationException) {
            deferred.cancel()
            throw e
        } finally {
            // Never join: blocking HTTP ignores cancellation.
            deferred.cancel()
        }
        if (!directRows.isNullOrEmpty()) return directRows
        val sankaRows = runCatching { sanka() }.getOrNull()
        if (!sankaRows.isNullOrEmpty()) return sankaRows
        if (directRows != null && sankaRows != null) {
            return emptyList()
        }
        return providerFailure("MangaSusuku", failOnError)
    }

    suspend fun fetchCatalog(
        page: Int = 1,
        failOnError: Boolean = false,
        directBudgetMs: Long = CATALOG_DIRECT_BUDGET_MS
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val directUrl = "https://mangasusuku.com/komik/" +
            "?order=update&page=${page.coerceAtLeast(1)}"
        val url = "$API_BASE/latest/${page.coerceAtLeast(1)}"
        // Catalog cap is 6 s in ComicCatalogFetcher (2.8 s
        // for generic-adult search); reserve the rest for Sanka.
        directThenSanka(
            directBudgetMs = directBudgetMs,
            failOnError = failOnError,
            direct = {
                cachedHtml(
                    "mangasusuku_direct_catalog_$directUrl",
                    directUrl, "bsx"
                )?.let { parseDirectList(it) }
            },
            sanka = {
                cachedJson(
                    "sanka_mangasusuku_$url", url,
                    { ProviderPayload.isSankaArray(it, "mangaList") }
                )?.let { parseList(it.optJSONArray("mangaList")) }
            }
        )
    }

    suspend fun searchComics(
        query: String,
        failOnError: Boolean = false
    ): List<ComicItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val directUrl = "https://mangasusuku.com/?s=" +
            URLEncoder.encode(trimmed, "UTF-8")
        val url = "$API_BASE/search/$enc/1"
        // Search cap is 2.8 s in ComicSearchEngine; reserve
        // the second half for Sanka.
        directThenSanka(
            directBudgetMs = 1400L,
            failOnError = failOnError,
            direct = {
                cachedHtml(
                    "mangasusuku_direct_search_$directUrl",
                    directUrl, "bsx"
                )?.let { parseDirectList(it) }
            },
            sanka = {
                cachedJson(
                    "sanka_mangasusuku_search_$enc", url,
                    { ProviderPayload.isSankaArray(it, "results") }
                )?.let { parseList(it.optJSONArray("results")) }
            }
        )
    }

    internal fun parseList(array: JSONArray?): List<ComicItem> {
        if (array == null) return emptyList()
        val result = ArrayList<ComicItem>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val title = ComicRepository.cleanComicTitle(item.optString("title"))
            if (title.isBlank()) continue
            val slug = slugify(title)
            if (slug.isBlank() || !seen.add(slug)) continue
            val chapterNum = Regex("""(\d+)""").find(item.optString("chapter"))
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            result.add(
                ComicItem(
                    id = "ms_$slug",
                    title = title,
                    type = ComicType.MANGA,
                    path = "https://mangasusuku.com/manga/$slug/",
                    coverUrl = item.optString("image"),
                    status = "Unknown",
                    genres = listOf("18+"),
                    synopsis = "",
                    estimatedChapters = chapterNum,
                    isAdult = true
                )
            )
        }
        return result
    }


    /** Direct detail: infotable status/type/author/artist, genre
     * links, synopsis, full chapter list with real chapter slugs.
     * Null when identity does not match [comic]. */
    internal fun parseDirectDetail(
        html: String,
        comic: ComicItem
    ): ComicItem? {
        val title = Regex(
            """<h1 class="entry-title"[^>]*>([\s\S]*?)</h1>"""
        ).find(html)?.groupValues?.get(1)?.let { decodeHtml(it) }
            .orEmpty()
        if (title.isBlank()) return null
        val trusted = listOf(comic.title) +
            SearchAliasHelper.getCuratedAliases(comic.title)
        val identityOk = ComicRepository.pickChapterSourceMatch(
            comic.title, trusted, listOf(comic.copy(title = title))
        ) != null
        if (!identityOk) return null

        fun info(label: String): String = Regex(
            """<td>$label</td>\s*<td>([\s\S]*?)</td>"""
        ).find(html)?.groupValues?.get(1)?.let { decodeHtml(it) }
            .orEmpty()
        val status = when {
            info("Status").contains("Completed", true) ||
                info("Status").contains("Tamat", true) -> "Completed"
            info("Status").contains("Ongoing", true) ||
                info("Status").contains("Berjalan", true) -> "Ongoing"
            else -> comic.status
        }
        val type = when (info("Type").lowercase()) {
            "manhwa" -> ComicType.MANHWA
            "webtoon" -> ComicType.WEBTOON
            "manga", "doujinshi" -> ComicType.MANGA
            else -> comic.type
        }
        val genres = ArrayList<String>()
        genres.add("18+")
        Regex("""mangasusuku\.com/genres/[^"]+"[^>]*>([^<]+)</a>""")
            .findAll(html).forEach {
                val name = decodeHtml(it.groupValues[1])
                if (name.isNotBlank() && name !in genres) genres.add(name)
            }
        val synopsis = Regex(
            """entry-content entry-content-single"[^>]*>([\s\S]*?)</div>"""
        ).find(html)?.groupValues?.get(1)?.let { decodeHtml(it) }
            .orEmpty()
        val cover = Regex(
            """property="og:image" content="([^"]+)""""
        ).find(html)?.groupValues?.get(1).orEmpty()
        // data-num carries suffixes live ("325 End", "37 a").
        val rawChapters = ArrayList<SusukuChapterRow>()
        val seenChapters = HashSet<String>()
        Regex(
            """<li data-num="([^"]*)">[\s\S]*?<a href="https?://(?:www\.)?mangasusuku\.com/([^/"]+)/">\s*<span class="chapternum">([^<]+)</span>"""
        ).findAll(html).forEach { m ->
            val chSlug = m.groupValues[2].trim()
            if (chSlug.isBlank() || !seenChapters.add(chSlug)) {
                return@forEach
            }
            val (value, tie) = chapterValueAndSuffix(
                m.groupValues[1].trim()
            )
            rawChapters.add(
                SusukuChapterRow(
                    value = value,
                    suffixRank = tie,
                    chapter = ComicChapter(
                        number = 0,
                        title = decodeHtml(m.groupValues[3]),
                        path = "ms_ch_$chSlug"
                    )
                )
            )
        }
        val chapters = orderSusukuChapters(rawChapters)
        val author = info("Author").takeIf {
            it.isNotBlank() && !it.equals("Unknown", true)
        } ?: info("Artist").takeIf {
            it.isNotBlank() && !it.equals("Unknown", true)
        } ?: comic.author
        return comic.copy(
            type = type,
            coverUrl = cover.ifBlank { comic.coverUrl },
            status = status,
            genres = if (genres.size > 1) genres else comic.genres,
            synopsis = synopsis.ifBlank { comic.synopsis },
            chapters = chapters,
            estimatedChapters = maxOf(
                comic.estimatedChapters,
                chapters.maxOfOrNull { it.number } ?: 0,
                rawChapters.mapNotNull {
                    it.value.takeIf { v -> v != Double.MAX_VALUE }
                        ?.toInt()
                }.maxOrNull() ?: 0
            ),
            isAdult = true,
            author = author
        )
    }

    /** Direct reader images from the ts_reader payload. */
    internal fun parseDirectChapterPages(html: String): List<String> {
        val images = Regex(""""images":\[([^\]]+)\]""")
            .find(html)?.groupValues?.get(1).orEmpty()
        return Regex(""""(https?:[^"]+)"""").findAll(images)
            .map { it.groupValues[1].replace("\\/", "/") }
            .filter { it.startsWith("http") }
            .distinct().toList()
    }

    /** Sanka chapters: same order/identity rules as direct. */
    internal fun parseSankaChapters(
        chaptersArray: JSONArray?
    ): List<ComicChapter> {
        if (chaptersArray == null) return emptyList()
        val rows = ArrayList<SusukuChapterRow>()
        val seenSlugs = HashSet<String>()
        for (i in 0 until chaptersArray.length()) {
            val ch = chaptersArray.optJSONObject(i) ?: continue
            val chSlug = ch.optString("slug").trim().trim('/')
            if (chSlug.isBlank() || !seenSlugs.add(chSlug)) continue
            val chTitle = ch.optString("title")
                .replace(Regex("\\s+"), " ").trim()
            val (value, tie) = chapterValueAndSuffix(chTitle)
            rows.add(
                SusukuChapterRow(
                    value, tie,
                    ComicChapter(0, chTitle, "ms_ch_$chSlug")
                )
            )
        }
        return orderSusukuChapters(rows)
    }

    suspend fun fetchComicDetail(comic: ComicItem): ComicItem = withContext(Dispatchers.IO) {
        // Fetch slug from path (real site slug); ID stays the
        // stable title-derived key. Legacy rows carry
        // /manga/<derived>/, which redirects to the real slug.
        val slug = slugFromFinalUrl(comic.path)
            ?: comic.path.trim('/').substringAfterLast('/')
                .takeIf { it.isNotBlank() && it.contains("mangasusuku") == false }
            ?: comic.id.removePrefix("ms_")
                .takeIf { it.isNotBlank() && it != comic.id }
            ?: return@withContext comic
        val directUrl = "https://mangasusuku.com/komik/$slug/"
        val direct = cachedHtml(
            "mangasusuku_direct_detail_$slug", directUrl, "chapterlist"
        )?.let { parseDirectDetail(it, comic) }
        if (direct != null && direct.chapters.isNotEmpty()) {
            lastDetailError = null
            return@withContext direct
        }
        var url = "$API_BASE/detail/$slug"
        var json = cachedJson("sanka_mangasusuku_detail_$slug", url, { ProviderPayload.isSankaArray(it, "chapters") })
        if (json == null) {
            val realSlug = resolveRealSlug(slug)
            if (realSlug != null) {
                url = "$API_BASE/detail/$realSlug"
                json = cachedJson("sanka_mangasusuku_detail_$realSlug", url, { ProviderPayload.isSankaArray(it, "chapters") })
            }
        }
        if (json == null) {
            val (_, failure) = fetchJson(url)
            lastDetailError = failure.describe("MangaSusuku")
            return@withContext direct?.copy(
                chapters = comic.chapters
            ) ?: comic
        }
        // Identity: detail title or alternative titles must be this work.
        val detailTitle = json.optString("title")
        val altTitles = json.optString("alternativeTitle")
            .split("/").map { it.trim() }.filter { it.isNotBlank() }
        // Trusted aliases come only from the requested comic. The
        // returned detail's own alternative titles are candidates to
        // check, never trusted aliases, or any wrong detail could
        // match itself.
        val trusted = listOf(comic.title) +
            SearchAliasHelper.getCuratedAliases(comic.title)
        val returnedTitles = listOf(detailTitle) + altTitles
        val identityOk = returnedTitles.any { returned ->
            ComicRepository.pickChapterSourceMatch(
                comic.title, trusted, listOf(comic.copy(title = returned))
            ) != null
        }
        if (!identityOk) {
            lastDetailError = "Detail MangaSusuku tidak cocok dengan judul ini."
            return@withContext direct?.copy(
                chapters = comic.chapters
            ) ?: comic
        }
        lastDetailError = null

        val genresArray = json.optJSONArray("genres")
        val parsedGenres = ArrayList<String>()
        parsedGenres.add("18+")
        if (genresArray != null) {
            for (i in 0 until genresArray.length()) {
                val name = genresArray.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                if (name.isNotBlank() && name !in parsedGenres) parsedGenres.add(name)
            }
        }

        val chapters = parseSankaChapters(json.optJSONArray("chapters"))

        val rawStatus = json.optString("status").trim()
            .ifBlank { json.optJSONObject("detail")?.optString("status")?.trim().orEmpty() }
        val resolvedStatus = when {
            rawStatus.contains("Tamat", true) ||
                rawStatus.contains("Completed", true) ||
                rawStatus.contains("Complete", true) -> "Completed"
            rawStatus.contains("Berjalan", true) ||
                rawStatus.contains("Ongoing", true) -> "Ongoing"
            else -> comic.status
        }
        // parsedGenres always carries "18+"; only replace the
        // known genres when the detail stated real ones.
        val resolvedGenres =
            if (parsedGenres.size > 1 || comic.genres.isEmpty()) parsedGenres
            else comic.genres
        if (chapters.isEmpty() && direct != null) {
            return@withContext direct.copy(chapters = comic.chapters)
        }
        comic.copy(
            coverUrl = json.optString("image").takeIf { it.startsWith("http") } ?: comic.coverUrl,
            status = resolvedStatus,
            genres = resolvedGenres,
            synopsis = json.optString("synopsis").replace(Regex("\\s+"), " ").trim()
                .ifBlank { comic.synopsis },
            chapters = chapters.ifEmpty { comic.chapters },
            isAdult = true,
            author = json.optString("author").trim().ifBlank { comic.author }
        )
    }

    /**
     * Reader pages: bound the direct stage below the reader's
     * 18 s deadline so an uncached direct stall cannot exhaust
     * it before a cached Sanka response can answer. Detached
     * like [directThenSanka]; never join blocking HTTP.
     */
    internal suspend fun directPagesThenSanka(
        directBudgetMs: Long,
        direct: () -> List<String>,
        sanka: () -> List<String>
    ): List<String> {
        val deferred = CoroutineScope(Dispatchers.IO).async {
            runCatching { direct() }.getOrDefault(emptyList())
        }
        val directPages = try {
            withTimeoutOrNull(directBudgetMs) { deferred.await() }
        } catch (e: CancellationException) {
            deferred.cancel()
            throw e
        } finally {
            deferred.cancel()
        }
        if (!directPages.isNullOrEmpty()) return directPages
        return runCatching { sanka() }.getOrDefault(emptyList())
    }

    suspend fun fetchChapterPages(chapterPath: String): List<String> = withContext(Dispatchers.IO) {
        val slug = chapterPath.removePrefix("ms_ch_").trim().trim('/')
        if (slug.isBlank()) return@withContext emptyList()
        val directUrl = "https://mangasusuku.com/$slug/"
        val url = "$API_BASE/chapter/$slug"
        directPagesThenSanka(
            directBudgetMs = READER_DIRECT_BUDGET_MS,
            direct = {
                cachedHtml(
                    "mangasusuku_direct_pages_$slug",
                    directUrl, "readerarea"
                )?.let { parseDirectChapterPages(it) }.orEmpty()
            },
            sanka = {
                val json = cachedJson(
                    "sanka_mangasusuku_pages_$slug", url,
                    { ProviderPayload.isSankaArray(it, "images") }
                )
                val images = json?.optJSONArray("images")
                val result = ArrayList<String>()
                if (images != null) {
                    for (i in 0 until images.length()) {
                        val imgUrl = images.optString(i).trim()
                        if (imgUrl.startsWith("http") &&
                            imgUrl !in result
                        ) result.add(imgUrl)
                    }
                }
                result
            }
        )
    }
}
