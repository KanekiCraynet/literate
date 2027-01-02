package com.literate.novel.data.source

import com.literate.novel.data.BacaKomikApi
import com.literate.novel.data.DoujinDesuApi
import com.literate.novel.data.KeiyoushiComicApi
import com.literate.novel.data.IkiruApi
import com.literate.novel.data.KiryuuApi
import com.literate.novel.data.KomikIndoApi
import com.literate.novel.data.MangaPillApi
import com.literate.novel.data.MangaSusukuApi
import com.literate.novel.data.NHentaiApi
import com.literate.novel.data.ShinigamiApi
import com.literate.novel.data.WebtoonsIdApi
import com.literate.novel.data.WeebCentralApi
import com.literate.novel.data.WurmzApi
import com.literate.novel.data.isAllowedHost

/**
 * Single registry of comic providers. Routing by comic id prefix, chapter
 * path prefix, or exact chapter host all resolve here; unknown ids and
 * hosts resolve to null and are refused by callers.
 */
object ComicSourceRegistry {
    val sources: List<ComicSource> = listOf(
        ComicSourceAdapter(
            id = "shinigami", displayName = "Shinigami", idPrefix = "sg_",
            chapterPathPrefix = "sg_ch_", allowedHosts = ShinigamiApi.ALLOWED_HOSTS,
            priority = 50,
            detail = ShinigamiApi::fetchComicDetail,
            chapterPages = ShinigamiApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "komikindo", displayName = "KomikIndo", idPrefix = "ki_",
            allowedHosts = KomikIndoApi.ALLOWED_HOSTS, priority = 48,
            detail = KomikIndoApi::fetchComicDetail,
            chapterPages = KomikIndoApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "kiryuu", displayName = "Kiryuu", idPrefix = "ky_",
            chapterPathPrefix = "ky_ch_", allowedHosts = KiryuuApi.ALLOWED_HOSTS,
            priority = 46,
            detail = KiryuuApi::fetchComicDetail,
            chapterPages = KiryuuApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "ikiru", displayName = "Ikiru", idPrefix = "ik_",
            chapterPathPrefix = "ik_ch_", allowedHosts = IkiruApi.ALLOWED_HOSTS,
            priority = 42,
            detail = IkiruApi::fetchComicDetail,
            chapterPages = IkiruApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "bacakomik", displayName = "BacaKomik", idPrefix = "bk_",
            allowedHosts = BacaKomikApi.ALLOWED_HOSTS,
            detail = BacaKomikApi::fetchComicDetail,
            chapterPages = BacaKomikApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "wurmz", displayName = "Wurmz", idPrefix = "wz_",
            allowedHosts = WurmzApi.ALLOWED_HOSTS, priority = 44,
            detail = WurmzApi::fetchComicDetail,
            chapterPages = WurmzApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "komiku", displayName = "Komiku", idPrefix = "km_",
            allowedHosts = KeiyoushiComicApi.ALLOWED_HOSTS, priority = 40,
            detail = KeiyoushiComicApi::fetchKomikuDetail,
            chapterPages = KeiyoushiComicApi::fetchKomikuChapterPages
        ),
        ComicSourceAdapter(
            id = "webtoons-id", displayName = "Webtoons ID", idPrefix = "wt_",
            allowedHosts = WebtoonsIdApi.ALLOWED_HOSTS, priority = 20,
            detail = WebtoonsIdApi::fetchComicDetail,
            chapterPages = WebtoonsIdApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "weebcentral", displayName = "WeebCentral", idPrefix = "wc_",
            allowedHosts = WeebCentralApi.ALLOWED_HOSTS, priority = 18,
            detail = WeebCentralApi::fetchComicDetail,
            chapterPages = WeebCentralApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "mangapill", displayName = "MangaPill", idPrefix = "mp_",
            chapterPathPrefix = "mp_ch_", allowedHosts = MangaPillApi.ALLOWED_HOSTS,
            // MangaPill chapter paths are bare site paths ("/chapters/..."),
            // indistinguishable from legacy Komiku relative paths. Tag them
            // at this boundary and untag before the fetcher sees them.
            detail = { comic ->
                val loaded = MangaPillApi.fetchComicDetail(comic)
                loaded.copy(
                    chapters = loaded.chapters.map { chapter ->
                        if (chapter.path.startsWith("/")) {
                            chapter.copy(path = "mp_ch_" + chapter.path)
                        } else {
                            chapter
                        }
                    }
                )
            },
            chapterPages = { path ->
                MangaPillApi.fetchChapterPages(path.removePrefix("mp_ch_"))
            }
        ),
        ComicSourceAdapter(
            id = "mangasusuku", displayName = "MangaSusuku", idPrefix = "ms_",
            chapterPathPrefix = "ms_ch_", allowedHosts = MangaSusukuApi.ALLOWED_HOSTS,
            adultOnly = true, priority = 16,
            detail = MangaSusukuApi::fetchComicDetail,
            chapterPages = MangaSusukuApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "doujindesu", displayName = "DoujinDesu", idPrefix = "dd_",
            chapterPathPrefix = "dd_ch_", allowedHosts = DoujinDesuApi.ALLOWED_HOSTS,
            adultOnly = true, priority = 15,
            detail = DoujinDesuApi::fetchComicDetail,
            chapterPages = DoujinDesuApi::fetchChapterPages
        ),
        ComicSourceAdapter(
            id = "nhentai", displayName = "nhentai", idPrefix = "nh_",
            chapterPathPrefix = "nh_ch_",
            adultOnly = true, priority = 14,
            detail = NHentaiApi::fetchComicDetail,
            chapterPages = NHentaiApi::fetchChapterPages
        )
    )

    fun forComicId(comicId: String): ComicSource? =
        sources.firstOrNull { comicId.startsWith(it.idPrefix) }

    fun forChapterPath(chapterPath: String): ComicSource? =
        sources.firstOrNull { source ->
            source.chapterPathPrefix?.let { chapterPath.startsWith(it) } == true
        } ?: sources.firstOrNull { source ->
            source.allowedHosts.isNotEmpty() && isAllowedHost(chapterPath, source.allowedHosts)
        }

    fun priorityFor(comicId: String): Int = forComicId(comicId)?.priority ?: 12
}
