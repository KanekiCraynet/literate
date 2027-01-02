package com.literate.novel.data

import com.literate.novel.data.db.CatalogCacheDao
import com.literate.novel.data.db.CatalogCacheEntity
import com.literate.novel.data.db.CatalogCacheDatabase
import org.json.JSONArray

/**
 * Room-backed catalog cache (phase 5). The network stays authoritative:
 * cached rows render instantly on a cold start (stale-while-revalidate)
 * and remain as the fallback when every provider fails.
 */
object CatalogCache {
    private const val MAX_ROWS_PER_KEY = 300
    private const val PRUNE_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private fun dao(): CatalogCacheDao? =
        GuestStorage.appContextOrNull()?.let { CatalogCacheDatabase.get(it).catalogCacheDao() }

    suspend fun load(cacheKey: String): List<ComicItem> {
        val dao = dao() ?: return emptyList()
        return runCatching { loadFrom(dao, cacheKey) }
            .getOrDefault(emptyList())
    }

    suspend fun store(cacheKey: String, items: List<ComicItem>) {
        val dao = dao() ?: return
        runCatching { storeTo(dao, cacheKey, items) }
    }

    internal suspend fun loadFrom(
        dao: CatalogCacheDao,
        cacheKey: String
    ): List<ComicItem> {
        // isAdult is re-derived from the persisted genres and the
        // source id prefix (the cache entity has no adult/author
        // columns; author is restored by the next detail refresh).
        return dao.getByKey(cacheKey).map { row ->
            ComicItem(
                id = row.itemId,
                title = row.title,
                type = ComicType.entries.find { it.name == row.type } ?: ComicType.MANGA,
                path = row.path,
                coverUrl = row.coverUrl,
                status = row.status,
                genres = parseGenres(row.genresJson),
                estimatedChapters = row.estimatedChapters
            ).let {
                it.copy(
                    isAdult = isAdultSourceId(it.id) ||
                        comicAdultSignal(it.genres)
                )
            }
        }
    }

    internal suspend fun storeTo(
        dao: CatalogCacheDao,
        cacheKey: String,
        items: List<ComicItem>
    ) {
        val now = System.currentTimeMillis()
        // Preserve stated genres verbatim; only the adult
        // metadata flag is derived here.
        val normalized = items.map {
            it.copy(
                isAdult = it.isAdult || isAdultSourceId(it.id) ||
                    comicAdultSignal(it.genres)
            )
        }
        dao.replaceByKey(
            cacheKey,
            normalized.take(MAX_ROWS_PER_KEY).mapIndexed { index, item ->
                CatalogCacheEntity(
                    cacheKey = cacheKey,
                    position = index,
                    itemId = item.id,
                    title = item.title,
                    type = item.type.name,
                    path = item.path,
                    coverUrl = item.coverUrl,
                    status = item.status,
                    genresJson = JSONArray(item.genres).toString(),
                    estimatedChapters = item.estimatedChapters,
                    updatedAtMs = now
                )
            }
        )
        dao.deleteOlderThan(now - PRUNE_AGE_MS)
    }

    private fun parseGenres(json: String): List<String> = runCatching {
        val arr = JSONArray(json)
        List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())
}
