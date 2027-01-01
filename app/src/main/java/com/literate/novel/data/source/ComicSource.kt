package com.literate.novel.data.source

import com.literate.novel.data.ComicItem

/**
 * Contract every comic provider is registered under.
 *
 * Existing providers are singleton objects with their own fetch functions;
 * [ComicSourceAdapter] wraps them without changing their internals. A new
 * provider (Kiryuu, Ikiru, ...) implements this contract or registers an
 * adapter, and detail/chapter routing picks it up from
 * [ComicSourceRegistry] with no new conditional branches elsewhere.
 */
interface ComicSource {
    /** Stable source id, e.g. "shinigami". */
    val id: String
    val displayName: String

    /** Comic id prefix owned by this source, e.g. "sg_". */
    val idPrefix: String

    /** Chapter path prefix owned by this source, e.g. "sg_ch_", if any. */
    val chapterPathPrefix: String?

    /** Exact hosts whose chapter URLs belong to this source. */
    val allowedHosts: Set<String>

    /** Whole-source adult catalog (metadata only). */
    val adultOnly: Boolean

    /** Search ranking weight; higher wins ties. */
    val priority: Int

    suspend fun fetchDetail(comic: ComicItem): ComicItem
    suspend fun fetchChapterPages(chapterPath: String): List<String>
}

class ComicSourceAdapter(
    override val id: String,
    override val displayName: String,
    override val idPrefix: String,
    override val chapterPathPrefix: String? = null,
    override val allowedHosts: Set<String> = emptySet(),
    override val adultOnly: Boolean = false,
    override val priority: Int = 12,
    private val detail: suspend (ComicItem) -> ComicItem,
    private val chapterPages: suspend (String) -> List<String>
) : ComicSource {
    override suspend fun fetchDetail(comic: ComicItem): ComicItem = detail(comic)
    override suspend fun fetchChapterPages(chapterPath: String): List<String> =
        chapterPages(chapterPath)
}
