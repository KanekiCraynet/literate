package com.literate.novel.data

import org.json.JSONObject
import java.net.URLEncoder

/**
 * Kaori Translation (kaoritranslation.blogspot.com), Blogger fan
 * translation verified live 22 Dec 2026. Series are Blogger labels;
 * catalog/search group recent feed entries by label, detail reads
 * the label summary feed in 50-post chunks (full-content feed is
 * heavy; summary verified live 22 Dec 2026),
 * chapter body comes from the post page .post-body.
 */
internal object KaoriTranslationApi : NovelProvider {
    override val prefix = "kt_"
    override val displayName = "Kaori Translation"
    override val hosts = setOf("kaoritranslation.blogspot.com")
    private const val BASE = "https://kaoritranslation.blogspot.com"
    private const val LANG = "Bahasa Indonesia (Kaori Translation)"
    private const val CHUNK = 50

    override suspend fun fetchCatalog(page: Int, query: String): NovelPage {
        val p = page.coerceAtLeast(1)
        val start = (p - 1) * CHUNK + 1
        val url = buildString {
            append("$BASE/feeds/posts/summary?alt=json&max-results=$CHUNK")
            append("&start-index=$start")
            if (query.isNotBlank()) append("&q=${encodeQuery(query)}")
        }
        val raw = providerGet(
            "kt_cat_${p}_${query.hashCode()}", url, hosts
        ) { ProviderPayload.isJsonObjectField(it, "feed") }
            ?: return NovelPage(emptyList(), false)
        val novels = parseFeedNovels(raw)
        return NovelPage(novels, novels.isNotEmpty())
    }

    override suspend fun fetchDetail(slug: String): Novel? {
        // slug is the Blogger label (series name).
        if (slug.isBlank() || slug.length > 200) return null
        val encoded = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
        val entries = ArrayList<FeedEntry>()
        var total = Int.MAX_VALUE
        var start = 1
        while (entries.size < total && start <= 1000) {
            val url = "$BASE/feeds/posts/summary/-/$encoded" +
                "?alt=json&max-results=$CHUNK&start-index=$start"
            val raw = providerGet(
                "kt_detail_${slug.hashCode()}_$start", url, hosts
            ) { ProviderPayload.isJsonObjectField(it, "feed") }
                // A failed later page must not publish the newest
                // chunk renumbered from 1 as the complete list.
                ?: return null
            val parsed = parseFeed(raw)
            total = parsed.first
            if (parsed.second.isEmpty()) break
            entries.addAll(parsed.second)
            start += CHUNK
        }
        if (entries.isEmpty()) return null
        val ordered = entries.reversed()
        val chapters = ordered.mapIndexed { index, entry ->
            ChapterItem(
                number = index + 1,
                title = entry.title,
                externalUrl = entry.link
            )
        }
        return providerNovel(
            this, slug, slug,
            coverUrl = entries.firstNotNullOfOrNull { it.thumbnail } ?: "",
            chapters = chapters.size,
            language = LANG,
            chaptersList = chapters
        )
    }

    override suspend fun fetchContent(url: String): String? {
        val html = providerGet(
            "kt_content_${LiterateCache.sha256Hex(url)}", url, hosts,
            htmlValidator("post-body")
        ) ?: return null
        return parseContent(html)
    }

    internal data class FeedEntry(
        val title: String,
        val link: String,
        val labels: List<String>,
        val thumbnail: String?
    )

    internal fun parseFeed(raw: String): Pair<Int, List<FeedEntry>> {
        val feed = runCatching { JSONObject(raw).optJSONObject("feed") }
            .getOrNull() ?: return 0 to emptyList()
        val total = feed.optJSONObject("openSearch\$totalResults")
            ?.optString("\$t")?.toIntOrNull() ?: 0
        val arr = feed.optJSONArray("entry") ?: return total to emptyList()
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
            entries.add(FeedEntry(title, link, labels, thumb))
        }
        return total to entries
    }

    internal fun parseFeedNovels(raw: String): List<Novel> {
        val entries = parseFeed(raw).second
        val byLabel = LinkedHashMap<String, FeedEntry>()
        for (entry in entries) {
            for (label in entry.labels) {
                if (label.length < 3) continue
                if (!byLabel.containsKey(label)) byLabel[label] = entry
            }
        }
        return byLabel.map { (label, entry) ->
            providerNovel(
                this, label, label,
                coverUrl = entry.thumbnail ?: "",
                language = LANG
            )
        }
    }

    internal fun parseContent(html: String): String? {
        val body = scopedHtml(
            html,
            Regex("""<div class="post-body[^"]*"[^>]*>"""),
            "</div>"
        ) ?: return null
        return htmlParagraphs(body).takeIf { it.length > 40 }
    }
}
