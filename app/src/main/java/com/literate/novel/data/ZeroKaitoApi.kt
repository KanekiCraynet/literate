package com.literate.novel.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object ZeroKaitoApi {

    private const val BASE_URL = "https://zerokaito.blogspot.com"

    // Only this exact blogspot host: other *.blogspot.com blogs are different
    // sites and must not be fetched as ZeroKaito chapters.
    val ALLOWED_HOSTS = setOf("zerokaito.blogspot.com")

    private data class CuratedZkEntry(
        val label: String,
        val title: String,
        val coverUrl: String,
        val chapters: Int,
        val status: String,
        val genres: List<String>,
        val synopsis: String
    )

    private val curatedEntries = listOf(
        CuratedZkEntry(
            label = "Roshi-dere",
            title = "Roshidere (Alya Sometimes Hides Her Feelings in Russian)",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx130687-yny5jDh62wbA.jpg",
            chapters = 220,
            status = "Ongoing",
            genres = listOf("Romance", "Comedy", "School", "Slice of Life"),
            synopsis = "Alisa Mikhailovna Kujou, gadis cantik berdarah Rusia yang duduk di sebelah Masachika Kuze, sering bersikap dingin namun diam-diam menggoda Masachika dalam bahasa Rusia—tanpa tahu Masachika sebenarnya mengerti semua ucapannya."
        ),
        CuratedZkEntry(
            label = "Otonari no Tenshi-sama",
            title = "Otonari no Tenshi-sama (The Angel Next Door Spoils Me Rotten)",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx113533-u3D4i0jHzt2z.jpg",
            chapters = 454,
            status = "Ongoing",
            genres = listOf("Romance", "Slice of Life", "School"),
            synopsis = "Amane Fujimiya tinggal bersebelahan dengan Mahiru Shiina, gadis tercantik di sekolah yang dijuluki Malaikat. Setelah Amane meminjamkan payungnya saat hujan, hubungan mereka perlahan menjadi semakin dekat."
        ),
        CuratedZkEntry(
            label = "Gimai Seikatsu",
            title = "Gimai Seikatsu (Days with My Stepsister)",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx126268-c3BmsZ0LlJWr.png",
            chapters = 140,
            status = "Ongoing",
            genres = listOf("Drama", "Romance", "Slice of Life"),
            synopsis = "Yuuta Asamura dan Saki Ayase tiba-tiba menjadi saudara tiri setelah orang tua mereka menikah kembali. Keduanya sepakat menjaga jarak yang sehat, namun perlahan saling memahami dan tumbuh perasaan di antara mereka."
        ),
        CuratedZkEntry(
            label = "Keiken-zumi",
            title = "Our Dating Story",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx132264-FilTiY7aeNPY.jpg",
            chapters = 150,
            status = "Ongoing",
            genres = listOf("Romance", "Comedy", "School"),
            synopsis = "Ryuuto Kashima yang pemalu menembak Runa Shirakawa, gadis gyaru populer di sekolahnya, dan secara mengejutkan diterima hingga kisah cinta mereka dimulai dari dua dunia yang bertolak belakang."
        ),
        CuratedZkEntry(
            label = "Saijou no Osewa",
            title = "Saijo no Osewa: Takane no Hana Darakena Meimon Kou de...",
            coverUrl = "",
            chapters = 70,
            status = "Ongoing",
            genres = listOf("Romance", "Comedy", "School"),
            synopsis = "Itsuki Tomonari harus mengurus Hinako Konohana, putri bangsawan tercantik dan paling berprestasi di sekolah elit yang ternyata sama sekali tidak bisa mengurus dirinya sendiri di rumah."
        ),
        CuratedZkEntry(
            label = "Imouza",
            title = "Tomodachi no Imouto ga Ore ni dake Uzai (Imouza)",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx109253-AzeaVQipztIv.jpg",
            chapters = 65,
            status = "Ongoing",
            genres = listOf("Comedy", "Romance", "School"),
            synopsis = "Akiteru Ooboshi selalu diganggu oleh Iroha Kohinata, adik dari sahabatnya sendiri, yang bersikap manis di depan semua orang namun hanya menyebalkan dan menggoda Akiteru."
        ),
        CuratedZkEntry(
            label = "Three Days Happiness",
            title = "Mikkakan no Koufuku (Three Days of Happiness)",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx98361-Zn6ICdUCq7pf.jpg",
            chapters = 20,
            status = "Completed",
            genres = listOf("Drama", "Psychological", "Romance"),
            synopsis = "Kusunoki menjual sisa umur hidupnya demi uang dan hanya menyisakan tiga bulan terakhir, diawasi oleh seorang pengamat bernama Miyagi."
        ),
        CuratedZkEntry(
            label = "Kou2",
            title = "Kou-2 ni Time Leap Shita Ore ga, Touji Suki Datta Sensei ni Kokutta Kekka",
            coverUrl = "",
            chapters = 80,
            status = "Completed",
            genres = listOf("Romance", "Comedy", "School"),
            synopsis = "Setelah melompat waktu kembali ke masa SMA kelas 2, sang tokoh utama memberanikan diri menyatakan perasaannya kepada guru yang dulu ia sukai."
        ),
        CuratedZkEntry(
            label = "Jinsei Gyakuten",
            title = "Jinsei Gyakuten: Uwaki Sarete Enzai wo Kiserareta Ore ga...",
            coverUrl = "",
            chapters = 60,
            status = "Ongoing",
            genres = listOf("Drama", "Romance", "School"),
            synopsis = "Setelah difitnah dan dikhianati, kehidupan sang protagonis berbalik total ketika gadis paling populer di sekolah mengulurkan tangannya."
        ),
        CuratedZkEntry(
            label = "Eiyuu to Majo no Tensei Love-Come",
            title = "Eiyuu to Majo no Tensei Love Comedy",
            coverUrl = "",
            chapters = 55,
            status = "Ongoing",
            genres = listOf("Fantasy", "Romance", "Comedy"),
            synopsis = "Pahlawan dan penyihir yang dulunya bermusuhan di dunia fantasi bereinkarnasi ke Jepang modern dan kembali dipertemukan dalam kisah komedi romantis."
        ),
        CuratedZkEntry(
            label = "Ojou-sama no Yousu ga Okashii",
            title = "Ore ga Kokuhaku Saretara, Ojou-sama no Yousu ga Okashii",
            coverUrl = "",
            chapters = 50,
            status = "Ongoing",
            genres = listOf("Romance", "Comedy", "School"),
            synopsis = "Sejak sang nona muda menyatakan perasaannya, sikap dan tingkah lakunya berubah drastis setiap kali berada di dekat protagonis."
        ),
        CuratedZkEntry(
            label = "Top Idol-sama",
            title = "Ore no Haitoku Meshi wo Onedarisezu ni Irarenai, Otonari no Top Idol-sama",
            coverUrl = "",
            chapters = 45,
            status = "Ongoing",
            genres = listOf("Romance", "Slice of Life", "Comedy"),
            synopsis = "Idol papan atas yang tinggal di sebelah kamar diam-diam selalu datang meminta masakan lezat tengah malam buatan sang protagonis."
        ),
        CuratedZkEntry(
            label = "After School at Family Restorant",
            title = "Houkago, Famires de, Kurasu no Ano Ko to",
            coverUrl = "",
            chapters = 45,
            status = "Ongoing",
            genres = listOf("Romance", "Slice of Life", "School"),
            synopsis = "Pertemuan rutin sepulang sekolah di restoran keluarga bersama teman sekelas yang perlahan menumbuhkan rasa nyaman dan cinta."
        ),
        CuratedZkEntry(
            label = "Hanayome wo Ryakudatsu",
            title = "Hanayome wo Ryakudatsu sareta Ore wa Tada Heion ni Kurashitai",
            coverUrl = "",
            chapters = 45,
            status = "Ongoing",
            genres = listOf("Fantasy", "Romance", "Drama"),
            synopsis = "Setelah tunangannya direbut, sang protagonis hanya ingin menjalani hidup tenang jauh dari intrik dan drama."
        ),
        CuratedZkEntry(
            label = "Boku to Shinigami no Nanokakan",
            title = "Boku to Shinigami no Nanokakan",
            coverUrl = "",
            chapters = 15,
            status = "Completed",
            genres = listOf("Drama", "Supernatural", "Romance"),
            synopsis = "Kisah tujuh hari penuh makna bersama seorang dewa kematian sebelum batas waktu terakhir tiba."
        )
    )

    private val curatedByLabel = curatedEntries.associateBy { it.label.lowercase() }

    private val excludedMetaLabels = setOf(
        "tamat", "short story", "english", "oneshot", "shimotsuki-san wa mob ga suki", "our dating story"
    )

    fun encodeNovelId(label: String): String {
        val b64 = android.util.Base64.encodeToString(
            label.toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        return "zk_$b64"
    }

    fun decodeLabel(novelId: String): String {
        val raw = novelId.removePrefix("zk_")
        return try {
            String(
                android.util.Base64.decode(raw, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING),
                Charsets.UTF_8
            )
        } catch (_: Exception) {
            raw
        }
    }

    fun getCoreCatalog(): List<Novel> = curatedEntries.map { entry ->
        Novel(
            id = encodeNovelId(entry.label),
            title = entry.title,
            coverUrl = entry.coverUrl,
            rating = 0.0,
            totalVotes = 0,
            status = entry.status,
            chapters = entry.chapters,
            genres = entry.genres,
            author = "ZeroKaito",
            originalLanguage = "Japanese (ZeroKaito ID)",
            releaseYear = 2024,
            synopsis = entry.synopsis,
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        )
    }

    private fun httpGet(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): String? {
        if (!isAllowedHost(url, allowedHosts)) return null
        val conn = com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection(url) { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            c.setRequestProperty("Referer", "$BASE_URL/")
        } ?: return null
        return try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchAllCatalog(): List<Novel> = withContext(Dispatchers.IO) {
        val core = getCoreCatalog()
        val cacheKey = "zk_labels_v1"
        val raw = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)
            ?: httpGet("$BASE_URL/feeds/posts/summary?alt=json&max-results=1")?.also {
                LiterateCache.putCachedApiResponse(cacheKey, it)
            }
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: return@withContext core

        val out = ArrayList<Novel>(core)
        val existingIds = core.map { it.id }.toHashSet()
        try {
            val cats = JSONObject(raw).optJSONObject("feed")?.optJSONArray("category") ?: return@withContext core
            for (i in 0 until cats.length()) {
                val term = cats.optJSONObject(i)?.optString("term", "")?.trim().orEmpty()
                if (term.isBlank()) continue
                if (term.lowercase() in excludedMetaLabels) continue
                if (curatedByLabel.containsKey(term.lowercase())) continue
                val id = encodeNovelId(term)
                if (!existingIds.add(id)) continue
                out.add(
                    Novel(
                        id = id,
                        title = term,
                        coverUrl = "",
                        rating = 0.0,
                        totalVotes = 0,
                        status = "Ongoing",
                        chapters = 1,
                        genres = listOf("Light Novel", "Romance"),
                        author = "ZeroKaito",
                        originalLanguage = "Japanese (ZeroKaito ID)",
                        releaseYear = 2024,
                        synopsis = "Light Novel $term Bahasa Indonesia di ZeroKaito.",
                        chaptersList = emptyList(),
                        reviews = emptyList(),
                        readingProgress = null,
                        bookshelf = null
                    )
                )
            }
        } catch (_: Exception) {
        }
        out
    }

    suspend fun findMoreCompleteMatch(title: String, currentCount: Int): Pair<List<ChapterItem>, String?>? {
        val aliases = SearchAliasHelper.getCuratedAliases(title)
        val matched = curatedEntries.firstOrNull { entry ->
            SearchAliasHelper.scoreTitleMatch(entry.title, aliases) >= 200 ||
                SearchAliasHelper.scoreTitleMatch(entry.label, aliases) >= 200
        } ?: return null
        if (matched.chapters <= currentCount) return null
        val (chs, thumb) = fetchChapters(encodeNovelId(matched.label))
        return if (chs.size > currentCount) (chs to (matched.coverUrl.ifBlank { thumb.orEmpty() })) else null
    }

    suspend fun fetchChapters(
        novelId: String,
        onPartial: ((List<ChapterItem>, String?) -> Unit)? = null
    ): Pair<List<ChapterItem>, String?> = withContext(Dispatchers.IO) {
        val label = decodeLabel(novelId)
        val encLabel = URLEncoder.encode(label, "UTF-8").replace("+", "%20")
        val cacheKey = "zk_ch_v3_${label.hashCode()}"
        LiterateCache.getCachedApiResponse(cacheKey, allowExpired = false)?.let { cachedJson ->
            val parsed = parseCachedChapterList(cachedJson)
            if (parsed.first.isNotEmpty()) return@withContext parsed
        }

        val firstRaw = httpGet("$BASE_URL/feeds/posts/summary/-/$encLabel?alt=json&start-index=1&max-results=150")
            ?: LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)?.let {
                return@withContext parseCachedChapterList(it)
            }
            ?: return@withContext emptyList<ChapterItem>() to null

        val items = ArrayList<Pair<String, String>>()
        var firstThumb: String? = null
        var totalResults = 0
        var pageSize = 14
        try {
            val feedObj = JSONObject(firstRaw).optJSONObject("feed")
            totalResults = feedObj?.optJSONObject("openSearch\$totalResults")?.optString("\$t", "0")?.toIntOrNull() ?: 0
            val firstEntries = feedObj?.optJSONArray("entry")
            if (firstEntries != null) {
                pageSize = firstEntries.length().coerceAtLeast(1)
                firstThumb = extractEntriesFromFeedArray(firstEntries, items) ?: firstThumb
            }
        } catch (_: Exception) {
        }

        if (items.isNotEmpty() && onPartial != null) {
            val partial = items.reversed().mapIndexed { idx, (title, url) ->
                ChapterItem(number = idx + 1, title = title, reads = "", readTime = "LN", externalUrl = url)
            }
            onPartial(partial, firstThumb)
        }

        if (totalResults > pageSize && pageSize > 0) {
            val starts = ArrayList<Int>()
            var idx = 1 + pageSize
            while (idx <= totalResults) {
                starts.add(idx)
                idx += pageSize
            }
            val pages = coroutineScope {
                starts.map { startIdx ->
                    async {
                        httpGet("$BASE_URL/feeds/posts/summary/-/$encLabel?alt=json&start-index=$startIdx&max-results=150")
                    }
                }.awaitAll()
            }
            for (rawPage in pages) {
                if (rawPage.isNullOrBlank()) continue
                try {
                    val entries = JSONObject(rawPage).optJSONObject("feed")?.optJSONArray("entry") ?: continue
                    val pageThumb = extractEntriesFromFeedArray(entries, items)
                    if (firstThumb == null) firstThumb = pageThumb
                } catch (_: Exception) {
                }
            }
        }

        if (items.isNotEmpty()) {
            val cacheArr = JSONArray()
            for ((t, u) in items) {
                cacheArr.put(JSONObject().apply {
                    put("t", t)
                    put("u", u)
                })
            }
            val cacheObj = JSONObject().apply {
                put("thumb", firstThumb ?: "")
                put("items", cacheArr)
            }
            LiterateCache.putCachedApiResponse(cacheKey, cacheObj.toString())
        }

        val chapters = items.reversed().mapIndexed { idx, (title, url) ->
            ChapterItem(
                number = idx + 1,
                title = title,
                reads = "",
                readTime = "LN",
                externalUrl = url
            )
        }
        chapters to firstThumb
    }

    private fun extractEntriesFromFeedArray(
        entries: JSONArray,
        out: MutableList<Pair<String, String>>
    ): String? {
        var foundThumb: String? = null
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val title = entry.optJSONObject("title")?.optString("\$t", "")?.trim().orEmpty()
            if (title.isBlank()) continue
            val links = entry.optJSONArray("link")
            var postUrl = ""
            if (links != null) {
                for (j in 0 until links.length()) {
                    val lObj = links.optJSONObject(j) ?: continue
                    if (lObj.optString("rel") == "alternate") {
                        postUrl = lObj.optString("href", "").trim()
                        break
                    }
                }
            }
            if (postUrl.isBlank()) continue
            if (foundThumb == null) {
                val thumb = entry.optJSONObject("media\$thumbnail")?.optString("url", "")?.trim().orEmpty()
                if (thumb.startsWith("http")) {
                    foundThumb = thumb.replace(Regex("""/s\d+[^/]*/"""), "/s640/")
                }
            }
            out.add(title to postUrl)
        }
        return foundThumb
    }

    private fun parseCachedChapterList(raw: String): Pair<List<ChapterItem>, String?> {
        return try {
            val obj = JSONObject(raw)
            val thumb = obj.optString("thumb", "").takeIf { it.startsWith("http") }
            val arr = obj.optJSONArray("items") ?: return emptyList<ChapterItem>() to thumb
            val items = ArrayList<Pair<String, String>>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val t = item.optString("t", "")
                val u = item.optString("u", "")
                if (t.isNotBlank() && u.isNotBlank()) items.add(t to u)
            }
            val chapters = items.reversed().mapIndexed { idx, (title, url) ->
                ChapterItem(number = idx + 1, title = title, reads = "", readTime = "LN", externalUrl = url)
            }
            chapters to thumb
        } catch (_: Exception) {
            emptyList<ChapterItem>() to null
        }
    }

    suspend fun fetchChapterContent(postUrl: String): String? = withContext(Dispatchers.IO) {
        val cacheKey = "zk_body_v1_${postUrl.hashCode()}"
        val html = LiterateCache.getCachedApiResponse(cacheKey, allowExpired = true)
            ?: httpGet(postUrl)?.also { LiterateCache.putCachedApiResponse(cacheKey, it) }
            ?: return@withContext null

        val startMarkers = listOf("id='post-body'", """id="post-body"""", "post-body entry-content")
        val startIdx = startMarkers.map { html.indexOf(it) }.firstOrNull { it >= 0 } ?: return@withContext null
        val openEnd = html.indexOf(">", startIdx)
        if (openEnd < 0) return@withContext null

        val endIdx = listOf(
            html.indexOf("<div class='post-footer", openEnd),
            html.indexOf("""<div class="post-footer""", openEnd),
            html.indexOf("id='comments'", openEnd),
            html.indexOf("""id="comments"""", openEnd),
            html.indexOf("<div class='blog-pager", openEnd)
        ).filter { it > openEnd }.minOrNull() ?: (openEnd + 120000).coerceAtMost(html.length)

        val cleaned = AutoTranslator.preserveInlineImages(
            html.substring(openEnd + 1, endIdx)
                .replace(Regex("""<noscript>[\s\S]*?</noscript>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE), ""),
            BASE_URL
        )

        val paragraphs = Regex("""<(?:p|h[1-6]|div)[^>]*>([\s\S]*?)</(?:p|h[1-6]|div)>|\[\[IMG:[^\]]+\]\]""", RegexOption.IGNORE_CASE)
            .findAll(cleaned)
            .flatMap { m ->
                val raw = m.value
                if (raw.startsWith("[[IMG:")) sequenceOf(raw)
                else {
                    val inner = m.groupValues[1]
                    if (inner.contains("[[IMG:")) {
                        inner.split(Regex("""(?=\[\[IMG:)|(?<=\]\])"""))
                            .asSequence()
                            .map { part ->
                                if (part.startsWith("[[IMG:")) part
                                else decodeHtml(part.replace(Regex("<[^>]+>"), " "))
                            }
                    } else {
                        sequenceOf(decodeHtml(inner.replace(Regex("<[^>]+>"), " ")))
                    }
                }
            }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()

        paragraphs.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun decodeHtml(raw: String): String {
        return raw
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&#8212;", "—")
            .replace("&#8211;", "–")
            .replace("&#8230;", "…")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
