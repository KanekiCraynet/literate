package com.literate.novel.data

import com.literate.novel.data.db.CatalogCacheDao
import com.literate.novel.data.db.CatalogCacheEntity
import com.literate.novel.data.db.CatalogCacheDatabase
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Room-backed catalog cache (phase 5). The network stays authoritative:
 * cached rows render instantly on a cold start (stale-while-revalidate)
 * and remain as the fallback when every provider fails. Adult sources
 * are filtered on read, so a cache written while adult never leaks into
 * a locked session.
 */
object CatalogCache {
    // Serializes store vs purge: an adult catalog store already
    // in flight at logout must not insert after the purge delete.
    private val storePurgeMutex = kotlinx.coroutines.sync.Mutex()
    private val purgeScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            kotlinx.coroutines.Dispatchers.IO
    )
    private const val MAX_ROWS_PER_KEY = 300
    private const val PRUNE_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private fun dao(): CatalogCacheDao? =
        GuestStorage.appContextOrNull()?.let { CatalogCacheDatabase.get(it).catalogCacheDao() }

    suspend fun load(cacheKey: String): List<ComicItem> {
        val dao = dao() ?: return emptyList()
        return runCatching { loadFrom(dao, cacheKey, AgeGate.isAdult()) }
            .getOrDefault(emptyList())
    }

    /**
     * Logout / gate lock: adult catalog rows are deleted, not just
     * filtered on read, so titles/covers cannot resurface for the
     * next account or a locked guest session. Non-adult rows stay.
     */
    fun purgeAdultAsync() {
        val dao = dao() ?: return
        purgeScope.launch {
            runCatching {
                storePurgeMutex.lock()
                try {
                    purgeAdultFrom(dao)
                } finally {
                    storePurgeMutex.unlock()
                }
            }
        }
    }

    internal suspend fun purgeAdultFrom(dao: CatalogCacheDao) =
        dao.deleteAdultItems()

    suspend fun store(cacheKey: String, items: List<ComicItem>) {
        val dao = dao() ?: return
        runCatching {
            storePurgeMutex.lock()
            try {
                // Adult rows fetched by the previous session are
                // dropped when the gate has since locked.
                storeTo(dao, cacheKey, items, AgeGate.isAdult())
            } finally {
                storePurgeMutex.unlock()
            }
        }
    }

    internal suspend fun loadFrom(
        dao: CatalogCacheDao,
        cacheKey: String,
        adult: Boolean
    ): List<ComicItem> {
        // isAdult is re-derived from the persisted genres (the
        // cache entity has no adult/author columns; author is
        // restored by the next detail refresh).
        val items = dao.getByKey(cacheKey).map { row ->
            ComicItem(
                id = row.itemId,
                title = row.title,
                type = ComicType.entries.find { it.name == row.type } ?: ComicType.MANGA,
                path = row.path,
                coverUrl = row.coverUrl,
                status = row.status,
                genres = parseGenres(row.genresJson),
                estimatedChapters = row.estimatedChapters
            ).let { it.copy(isAdult = comicAdultSignal(it.genres)) }
        }
        AgeGate.rememberAdultItems(
            items.filter { it.isAdult }.map { it.id }
        )
        return if (adult) items
        else items.filterNot { it.isAdult || AgeGate.isAdultItem(it.id) }
    }

    internal suspend fun storeTo(
        dao: CatalogCacheDao,
        cacheKey: String,
        items: List<ComicItem>,
        adultAllowed: Boolean = true
    ) {
        val now = System.currentTimeMillis()
        val normalized = items.map {
            it.copy(isAdult = it.isAdult || comicAdultSignal(it.genres))
        }
        AgeGate.rememberAdultItems(
            normalized.filter { it.isAdult }.map { it.id }
        )
        val visible = if (adultAllowed) normalized
        else normalized.filterNot { it.isAdult || AgeGate.isAdultItem(it.id) }
        dao.replaceByKey(
            cacheKey,
            visible.take(MAX_ROWS_PER_KEY).mapIndexed { index, item ->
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
