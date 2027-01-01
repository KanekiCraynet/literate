package com.literate.novel.data

import com.literate.novel.core.network.FetchFailure
import com.literate.novel.core.network.ResilientHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * One replacement novel source (22 Dec 2026 provider swap). The replacement
 * providers share this contract so NovelRepository dispatches by
 * id prefix / chapter host instead of growing a branch per source.
 * Syosetsu keeps its own API object and is merged alongside these.
 */
internal data class NovelPage(val novels: List<Novel>, val hasNext: Boolean)

internal interface NovelProvider {
    /** Id prefix, e.g. "rue_" for RueNovel. */
    val prefix: String
    val displayName: String
    /** Exact hosts chapter content may be fetched from. */
    val hosts: Set<String>
    /** True when chapter text is not Indonesian and needs auto-translate. */
    val needsTranslation: Boolean get() = false

    suspend fun fetchCatalog(page: Int, query: String): NovelPage
    suspend fun fetchDetail(slug: String): Novel?
    suspend fun fetchContent(url: String): String?

    fun novelId(slug: String): String = prefix + encodeSlug(slug)
    fun slugOf(novelId: String): String =
        decodeSlug(novelId.removePrefix(prefix))
}

internal object NovelProviders {
    val all: List<NovelProvider> = listOf(
        KakuyomuApi,
        IndoWebNovelApi,
        RanahNovelApi,
        KaoriTranslationApi,
        RueNovelApi,
        NovelVibesApi,
        LightNovelsTranslationsApi,
        LightNovelsAiApi
    )

    fun byId(novelId: String): NovelProvider? =
        all.firstOrNull { novelId.startsWith(it.prefix) }

    fun byHost(url: String): NovelProvider? =
        all.firstOrNull { isAllowedHost(url, it.hosts) }

    /** Ids that may materialize as library/catalog entries.
     * Removed-provider ids (ng_, nf_, ...) stay stored as
     * progress/shelf data but never render as readable novels
     * (23 Dec 2026: an ng_ entry resurfaced with a wrong cover
     * and a dead read button). */
    fun isKnownNovelId(id: String): Boolean =
        id.startsWith("syo_") || id.startsWith("scribd_") ||
            id.startsWith("legacy_offline__") || byId(id) != null
}

internal fun encodeSlug(slug: String): String =
    URLEncoder.encode(slug, "UTF-8").replace("+", "%20")

internal fun decodeSlug(encoded: String): String =
    runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)

internal fun encodeQuery(query: String): String =
    URLEncoder.encode(query.trim(), "UTF-8")

private const val PROVIDER_UA =
    "Mozilla/5.0 (Linux; Android 11; SM-A107F) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

/**
 * Cached GET through the resilient stack. [validate] is the payload
 * shape the parser needs; a challenge/error page is never cached.
 */
internal suspend fun providerGet(
    cacheKey: String,
    url: String,
    hosts: Set<String>,
    validate: (String) -> Boolean
): String? = providerGet(cacheKey, url, hosts, attempts = 3, validate)

/** Bounded-retry variant for one very large page; an overload
 * so existing positional/trailing-lambda callers keep binding
 * to the signature above unchanged. */
internal suspend fun providerGet(
    cacheKey: String,
    url: String,
    hosts: Set<String>,
    attempts: Int,
    validate: (String) -> Boolean
): String? = withContext(Dispatchers.IO) {
    if (!isAllowedHost(url, hosts)) return@withContext null
    LiterateCache.cachedApiResponse(cacheKey, validate) {
        ResilientHttp.getText(
            url, hosts,
            mapOf(
                "User-Agent" to PROVIDER_UA,
                "Accept" to "text/html,application/json"
            ),
            attempts = attempts
        ).body
    }
}

internal data class ProviderGetResult(
    val body: String?,
    val httpCode: Int = 0,
    val failure: FetchFailure? = null
)

/** Like [providerGet] but HTTP/network failure stays distinguishable
 * from an empty/end-of-list answer (pagination must not install a
 * partial chapter list as complete). */
internal suspend fun providerGetResult(
    cacheKey: String,
    url: String,
    hosts: Set<String>,
    validate: (String) -> Boolean
): ProviderGetResult = withContext(Dispatchers.IO) {
    if (!isAllowedHost(url, hosts)) {
        return@withContext ProviderGetResult(null, failure = FetchFailure.NETWORK)
    }
    LiterateCache.getValidatedApiResponse(cacheKey, allowExpired = false, validate)
        ?.let { return@withContext ProviderGetResult(it, httpCode = 200) }
    val result = ResilientHttp.getText(
        url, hosts,
        mapOf(
            "User-Agent" to PROVIDER_UA,
            "Accept" to "text/html,application/json"
        )
    )
    val body = result.body?.takeIf {
        runCatching { validate(it) }.getOrDefault(false)
    }
    if (body != null) {
        LiterateCache.putValidatedApiResponse(cacheKey, body, validate)
        return@withContext ProviderGetResult(body, result.httpCode)
    }
    // HTTP 400 is WordPress past-the-end pagination: an expired
    // cached page must not mask it as a 200, or the chapter list
    // never terminates. Other failures (network, 5xx, WAF 403)
    // keep the stale-cache fallback.
    if (canServeExpiredCache(result.httpCode)) {
        LiterateCache.getValidatedApiResponse(
            cacheKey, allowExpired = true, validate
        )?.let { return@withContext ProviderGetResult(it, httpCode = 200) }
    }
    ProviderGetResult(null, result.httpCode, result.failure)
}

internal fun canServeExpiredCache(httpCode: Int): Boolean =
    httpCode != 400

internal fun htmlValidator(vararg markers: String): (String) -> Boolean =
    { raw -> ProviderPayload.isHtml(raw, *markers) }

internal fun jsonArrayValidator(): (String) -> Boolean =
    { raw -> ProviderPayload.isJsonArray(raw) }

/** Visible text of an HTML fragment, whitespace collapsed.
 * Rust core only (native/htmltext); no Kotlin fallback. */
// Lazy so touching other top-level helpers in this file does not
// load the native library before the first conversion call.
private val rustHtml by lazy { RustHtml() }

internal fun decodeEntities(raw: String): String = rustHtml.decodeEntities(raw)

internal fun htmlText(fragment: String): String = rustHtml.htmlText(fragment)

/** Paragraphs of a chapter body fragment, blank spacers dropped.
 * Illustrations keep their place as [[IMG:url]] entries, the
 * format the reader already renders. Rust core only. */
internal fun htmlParagraphs(fragment: String): String =
    rustHtml.htmlParagraphs(fragment)

/** Inner HTML of the first element whose opening tag matches
 * [openTag], counting nested elements of the same tag so a nested
 * div (image wrapper) does not cut the chapter short. */
internal fun scopedHtml(html: String, openTag: Regex, closeTag: String): String? {
    val open = openTag.find(html) ?: return null
    val tagName = Regex("""<([a-zA-Z][a-zA-Z0-9]*)""")
        .find(open.value)?.groupValues?.get(1)?.lowercase()
        ?: return null
    val start = open.range.last + 1
    val tagRegex = Regex(
        """</?$tagName(?:\s[^>]*)?/?>""", RegexOption.IGNORE_CASE
    )
    var depth = 1
    for (m in tagRegex.findAll(html, start)) {
        val tag = m.value
        when {
            tag.startsWith("</") -> {
                depth--
                if (depth == 0) {
                    return html.substring(start, m.range.first)
                        .takeIf { it.isNotBlank() }
                }
            }
            tag.endsWith("/>") -> Unit
            else -> depth++
        }
    }
    return null
}

internal fun absoluteUrl(base: String, raw: String): String {
    val clean = decodeEntities(raw.trim())
    return when {
        clean.startsWith("https://") || clean.startsWith("http://") -> clean
        clean.startsWith("//") -> "https:$clean"
        clean.startsWith("/") -> base.trimEnd('/') + clean
        clean.isBlank() -> ""
        else -> base.trimEnd('/') + "/" + clean
    }
}

internal fun providerNovel(
    provider: NovelProvider,
    slug: String,
    title: String,
    coverUrl: String = "",
    status: String = STATUS_UNKNOWN,
    chapters: Int = 0,
    genres: List<String> = emptyList(),
    author: String = "Unknown",
    language: String,
    synopsis: String = "",
    chaptersList: List<ChapterItem> = emptyList(),
    rating: Double = 0.0,
    totalVotes: Int = 0,
    releaseYear: Int = 0,
    isAdult: Boolean = false,
    lockedChapters: List<ChapterItem> = emptyList(),
    chapterNote: String = "",
    chapterListComplete: Boolean = true,
    volumeEncodedChapters: Boolean = false
): Novel = Novel(
    id = provider.novelId(slug),
    title = title,
    coverUrl = coverUrl,
    rating = rating,
    totalVotes = totalVotes,
    status = status,
    chapters = chapters.coerceAtLeast(chaptersList.size),
    genres = genres.ifEmpty { listOf("Novel") },
    author = author.ifBlank { "Unknown" },
    originalLanguage = language,
    releaseYear = releaseYear,
    synopsis = synopsis.ifBlank {
        "Novel dari ${provider.displayName}, dibaca langsung dari sumbernya."
    },
    chaptersList = chaptersList,
    isAdult = isAdult,
    lockedChapters = lockedChapters,
    chapterNote = chapterNote,
    chapterListComplete = chapterListComplete,
    volumeEncodedChapters = volumeEncodedChapters
)

/** Status the source does not state. Filters treat it as
 * matching both Ongoing and Completed: unknown is not a fake
 * Ongoing that hides the provider from the Completed filter
 * (audit 23 Dec 2026). */
internal const val STATUS_UNKNOWN = "Unknown"

/** Genre label normalized to the Jelajah filter vocabulary:
 * LOVE_STORY -> Romance, "Martial-Arts" -> Martial Arts,
 * Japanese Syosetsu keywords mapped by the caller. */
internal fun normalizeGenre(raw: String): String {
    // Source tags are messy: "Fantasy.", "Genre : Adventure".
    val clean = raw.trim().replace('_', ' ').replace('-', ' ')
        .replace(Regex("(?i)^genre\\s*:\\s*"), "")
        .trim().trimEnd('.', ',')
        .replace(Regex("\\s+"), " ")
    val mapped = when (clean.lowercase()) {
        "love story", "love", "romance" -> "Romance"
        "sci fi", "science fiction" -> "Sci-Fi"
        "slice of life" -> "Slice of Life"
        "martial arts" -> "Martial Arts"
        "school life" -> "School Life"
        "different world (isekai)", "isekai" -> "Isekai"
        "transmigration" -> "Reincarnation"
        "yuri", "shoujo ai" -> "Romance"
        "yuri harem", "multiple partners" -> "Harem"
        "cultivation" -> "Xianxia"
        "apocalyptic", "post apocalyptic" -> "Post-Apocalyptic"
        "light novel", "web novel", "novel",
        // Protagonist descriptors are tags, not genres.
        "op main lead", "male protagonist",
        "female protagonist", "male lead", "female lead" -> ""
        // Indonesian genre labels (Kaori landing posts).
        "komedi" -> "Comedy"
        "romantis", "romansa" -> "Romance"
        "aksi" -> "Action"
        "fantasi" -> "Fantasy"
        "misteri" -> "Mystery"
        "horor" -> "Horror"
        "petualangan" -> "Adventure"
        "sejarah" -> "Historical"
        "kehidupan sekolah", "sekolah" -> "School Life"
        "bela diri" -> "Martial Arts"
        "dewasa" -> "Mature"
        "psikologis" -> "Psychological"
        "reinkarnasi" -> "Reincarnation"
        "tragedi" -> "Tragedy"
        "olahraga" -> "Sports"
        "fiksi ilmiah" -> "Sci-Fi"
        "pasca apokaliptik" -> "Post-Apocalyptic"
        else -> clean.split(" ").joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { it.uppercase() }
        }
    }
    return mapped
}

internal fun normalizeGenres(raw: List<String>): List<String> =
    raw.map(::normalizeGenre).filter { it.isNotBlank() }
        .distinct().take(6)

/** Metadata a series landing post prints in its body
 * (RueNovel WP landing, Kaori Blogger landing): author,
 * genre list, status, year, synopsis. Both sources carry
 * it; parsers used to drop the landing post unread. */
internal data class LandingMeta(
    val author: String = "",
    val genres: List<String> = emptyList(),
    val status: String = STATUS_UNKNOWN,
    val year: Int = 0,
    val synopsis: String = ""
)

internal fun parseLandingMeta(rawText: String): LandingMeta {
    val text = htmlText(rawText)
    fun field(vararg names: String): String {
        // Landing meta is often one comma-packed line:
        // "Penulis: X, genre: A, B, kategori: Light Novel,
        // status: Ongoing, tahun: 2019, Synopsis..." so a
        // value ends at the next known key, not only newline.
        // Some landings drop the separators entirely once the
        // summary HTML collapses to text ("Author: X Genre:
        // Fantasy Status: Ongoing Year: 2023"): a known key
        // after plain whitespace also starts a field and ends
        // the previous value, instead of the first value
        // swallowing every field after it.
        val keys = "penulis|author|artist|genre|genres|" +
            "kategori|category|type|status|tahun|year|synopsis"
        val stop = "(?=\\s*(?:,|\\|)?\\s*(?:$keys)" +
            "\\b[^:\\n]{0,12}:|[\\n|]|$)"
        for (name in names) {
            val m = Regex(
                "(?i)(?:^|[\\n|,\\s])\\s*" + Regex.escape(name) +
                    "\\s*(?:in coo)?\\s*:\\s*(.+?)" + stop
            ).find(text)
            if (m != null) return m.groupValues[1].trim()
                .trimEnd(',')
        }
        return ""
    }
    val genreRaw = field("genre", "genres")
    val genres = normalizeGenres(
        genreRaw.split(',', '/').map { it.trim() }
            .filter { it.isNotBlank() }
    )
    val statusRaw = field("status").lowercase()
    val status = when {
        "ongoing" in statusRaw -> "Ongoing"
        "completed" in statusRaw || "complete" in statusRaw ||
            "tamat" in statusRaw || "one-shot" in statusRaw ||
            "one shot" in statusRaw -> "Completed"
        else -> STATUS_UNKNOWN
    }
    val synopsis = Regex(
        "(?is)synopsis\\s*:\\s*(.+)"
    ).find(text)?.groupValues?.get(1)?.trim()
        ?.take(600).orEmpty()
    return LandingMeta(
        author = field("penulis", "author"),
        genres = genres,
        status = status,
        year = field("tahun", "year")
            .filter { it.isDigit() }.take(4).toIntOrNull() ?: 0,
        synopsis = synopsis
    )
}

/** Adult genre signal shared by catalog/detail parsers. */
internal fun hasAdultGenre(genres: List<String>): Boolean =
    genres.any {
        it.equals("Adult", true) || it.equals("Mature", true) ||
            it.equals("Smut", true) || it.equals("Ecchi", true) ||
            it.equals("Hentai", true)
    }

/** Chapter number from a title like "Chapter 12", "Bab 3", "Vol 2 Chapter 5". */
internal fun chapterNumberOf(title: String, fallback: Int): Int {
    val match = Regex(
        """(?:chapter|bab|episode|ep\.?)\s*(\d+)""",
        RegexOption.IGNORE_CASE
    ).find(title) ?: Regex("""(\d+)""").find(title)
    return match?.groupValues?.get(1)?.toIntOrNull() ?: fallback
}

/** (volume, chapter) the source itself prints, or nulls.
 * Covers "Volume 4 Chapter 17", "Chapter 3068", "Bab 484",
 * "第12話", leading "12 The Threat", trailing "TRPM 01",
 * slug "...-chapter-29". Specials (prolog/ilustrasi/epilog)
 * carry a volume but no chapter. */
internal fun sourceVolumeChapter(
    title: String,
    slug: String = ""
): Pair<Int?, Int?> {
    val volume = Regex(
        """(?:volume|vol\.?)\s*(\d+)""", RegexOption.IGNORE_CASE
    ).find(title)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""vol(\d+)""", RegexOption.IGNORE_CASE)
            .find(slug)?.groupValues?.get(1)?.toIntOrNull()
    val chapter = Regex(
        """(?:chapter|chaoter|chpater|chatper|bab|episode|ep\.?)\s*[-#]?\s*(\d+)""",
        RegexOption.IGNORE_CASE
    ).find(title)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""第\s*(\d+)\s*話""").find(title)
            ?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex(
            """(?:chapter|chaoter|chpater|chatper)-(\d+)""",
            RegexOption.IGNORE_CASE
        ).find(slug)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""^\s*(\d+)\b""").find(title)
            ?.groupValues?.get(1)?.toIntOrNull()
        // Trailing number ("TRPM 407") only without a volume:
        // "Prolog Volume 1" is a special, not chapter 1.
        ?: if (volume == null) {
            Regex("""\b(\d+)\s*$""")
                .find(title.replace("🔐", "").replace("🔒", "").trim())
                ?.groupValues?.get(1)?.toIntOrNull()
        } else null
    return volume to chapter
}

internal data class NumberedChapters(
    val numbers: List<Int>,
    val volumeEncoded: Boolean
)

/**
 * Source numbers as progress keys (owner decision 23 Dec 2026).
 * Plain source chapter when it is unique and monotonic (gaps
 * kept: LightNovelsAI 29..361). When numbering restarts per
 * volume (Kaori/RueNovel) the key encodes volume*10000+chapter
 * so Vol 2 Chapter 1 never collides with Vol 1 Chapter 1;
 * specials (prolog/ilustrasi) take chapter 0 of their volume,
 * epilog/extra continue after the volume's last chapter, so
 * they never shift real chapters. Duplicate source numbers
 * (NovelVibes 335 twice) keep the first and offset later ones
 * by +100000 per repeat: unique, stable, title still shows
 * the source number.
 */
internal fun assignSourceNumbers(
    titles: List<String>,
    slugs: List<String> = List(titles.size) { "" }
): NumberedChapters {
    val parsed = titles.mapIndexed { i, title ->
        sourceVolumeChapter(title, slugs.getOrElse(i) { "" })
    }
    val chapters = parsed.map { it.second }
    val numbered = chapters.filterNotNull()
    val restarts = numbered.zipWithNext().any { (a, b) -> b < a }
    val duplicates = numbered.size != numbered.distinct().size
    val volumeEncoded = (restarts || duplicates) &&
        parsed.any { (it.first ?: 1) > 1 }
    // Specials before the first numbered chapter of a volume
    // (ilustrasi + prolog) count up to chapter 0: -1, 0.
    val leadingSpecials = HashMap<Int, Int>()
    val seenNumbered = HashSet<Int>()
    for ((volume, chapter) in parsed) {
        val vol = if (volumeEncoded) volume ?: 1 else 0
        if (chapter != null) seenNumbered.add(vol)
        else if (vol !in seenNumbered) {
            leadingSpecials[vol] = (leadingSpecials[vol] ?: 0) + 1
        }
    }
    val leadingAssigned = HashMap<Int, Int>()
    fun leadingKey(vol: Int): Int {
        val total = leadingSpecials[vol] ?: 1
        val idx = leadingAssigned.getOrDefault(vol, 0)
        leadingAssigned[vol] = idx + 1
        return idx - (total - 1)
    }
    val used = HashSet<Int>()
    val out = ArrayList<Int>(titles.size)
    var lastInVolume = HashMap<Int, Int>()
    var lastPlain = 0
    for ((index, pair) in parsed.withIndex()) {
        val (volume, chapter) = pair
        var key: Int
        if (volumeEncoded) {
            val vol = volume ?: 1
            val ch = chapter ?: run {
                val last = lastInVolume[vol] ?: 0
                if (last == 0) leadingKey(vol) else last + 1
            }
            key = vol * 10000 + ch
            // Trailing specials continue the volume sequence
            // too, so two in a row never collide.
            lastInVolume[vol] =
                maxOf(lastInVolume[vol] ?: 0, ch)
        } else {
            // Special between chapters takes the next number
            // only when no real chapter claims it next.
            val nextNumbered = parsed.drop(index + 1)
                .firstNotNullOfOrNull { it.second }
            key = chapter ?: when {
                lastPlain == 0 -> leadingKey(0)
                nextNumbered == lastPlain + 1 -> lastPlain
                else -> lastPlain + 1
            }
            if (chapter != null) lastPlain = maxOf(lastPlain, chapter)
            else lastPlain = maxOf(lastPlain, key)
        }
        var offset = 0
        while (!used.add(key + offset)) offset += 100000
        out.add(key + offset)
    }
    return NumberedChapters(out, volumeEncoded)
}
