package com.literate.novel.data

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Bookshelf + reading-progress persistence (JSON fallback, dirty
 * generation markers, Room mirror queueing), extracted from
 * GuestStorage (1,114 LOC god object, review 23 Dec 2026). A plain
 * class, not a new singleton: GuestStorage owns the one instance
 * and delegates, so every call site, prefs key, generation rule,
 * and the source-number progress key stay identical. The Room
 * mirrors themselves stay in GuestStorage and arrive as callbacks;
 * the read caches and generation counters live here so hydration
 * and the logout clear share exactly one copy.
 */
class GuestShelfProgressStore(
    private val prefsProvider: () -> SharedPreferences?,
    private val cacheLock: Any,
    private val commitLock: Any,
    private val roomScope: CoroutineScope,
    private val roomMutex: Mutex,
    private val mirrorBookshelves:
        (String, Map<String, BookshelfType>, Int) -> Unit,
    private val mirrorBookshelvesLocked:
        suspend (String, Map<String, BookshelfType>, Int) -> Unit,
    private val mirrorProgress:
        (Map<String, ReadingProgress>, Int) -> Unit,
    private val mirrorProgressLocked:
        suspend (Map<String, ReadingProgress>, Int) -> Unit
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

    // Room is the read source for progress/bookshelves; these caches
    // hold the hydrated Room state for the synchronous load APIs.
    // Null until hydration lands, when loads fall back to the legacy
    // JSON blob. Every save updates its cache synchronously, writes
    // JSON as fallback, and mirrors the full state to Room.
    @Volatile internal var progressCache: Map<String, ReadingProgress>? = null
    @Volatile internal var novelShelfCache: Map<String, BookshelfType>? = null
    @Volatile internal var comicShelfCache: Map<String, BookshelfType>? = null
    internal val progressGen = java.util.concurrent.atomic.AtomicInteger(0)
    internal val novelShelfGen = java.util.concurrent.atomic.AtomicInteger(0)
    internal val comicShelfGen = java.util.concurrent.atomic.AtomicInteger(0)

    // JSON fallback and its dirty marker commit together, before the
    // Room mirror is queued: if the process dies in between, the next
    // hydration sees the marker and trusts JSON instead of stale Room
    // rows (which would resurrect cleared shelves).
    private fun serializeShelfMap(
        map: Map<String, BookshelfType>
    ): String {
        val obj = JSONObject()
        for ((id, shelf) in map) {
            obj.put(id, shelf.name)
        }
        return obj.toString()
    }

    /** Caller holds [commitLock] and has validated [gen]. */
    private fun commitShelfMap(
        key: String,
        json: String,
        dirtyGenKey: String,
        gen: Int
    ) {
        prefs?.edit()
            ?.putString(key, json)
            ?.putLong(dirtyGenKey, gen.toLong())
            ?.commit()
    }

    internal fun loadShelfMap(key: String): Map<String, BookshelfType> {
        val raw = prefs?.getString(key, null) ?: return emptyMap()
        val result = mutableMapOf<String, BookshelfType>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val shelfName = obj.optString(id, "")
                val shelf = BookshelfType.entries.find { it.name == shelfName }
                if (shelf != null) result[id] = shelf
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return result
    }

    fun saveBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            novelShelfCache = snapshot
            novelShelfGen.incrementAndGet()
        }
        // JSON serialize + commit + Room mirror run on the serial
        // writer, never the caller's (main) thread: a synchronous
        // commit on every progress update froze the reader (ANR,
        // 22 Dec 2026). Order is preserved: dirty marker commits
        // with the JSON before the mirror, inside the same queued
        // job, so process death mid-queue leaves the previous
        // consistent JSON+Room pair instead of stale Room trusted.
        // Durable saves (library removal) commit synchronously
        // before returning, as before the ANR change, so a removal
        // the UI already showed cannot resurrect after process
        // death; only their Room mirror stays queued.
        if (durable) {
            val json = serializeShelfMap(snapshot)
            synchronized(commitLock) {
                if (novelShelfGen.get() == gen) {
                    commitShelfMap(
                        "bookshelves_json", json,
                        "room_bookshelves_dirty_gen_novel", gen
                    )
                }
            }
            mirrorBookshelves("novel", snapshot, gen)
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                val json = serializeShelfMap(snapshot)
                // Superseded (newer save or logout clear) while
                // queued: writing now would resurrect stale data
                // over the clear's synchronous JSON removal. The
                // check and commit hold commitLock so logout
                // cannot slip its removal between them.
                val admitted = synchronized(commitLock) {
                    if (novelShelfGen.get() != gen) {
                        false
                    } else {
                        commitShelfMap(
                            "bookshelves_json", json,
                            "room_bookshelves_dirty_gen_novel", gen
                        )
                        true
                    }
                }
                if (admitted) {
                    mirrorBookshelvesLocked("novel", snapshot, gen)
                }
            }
        }
    }

    /** Room-hydrated state once available; legacy JSON before that. */
    fun loadBookshelves(): Map<String, BookshelfType> {
        return novelShelfCache ?: loadShelfMap("bookshelves_json")
    }

    fun saveComicBookshelves(
        map: Map<String, BookshelfType>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            comicShelfCache = snapshot
            comicShelfGen.incrementAndGet()
        }
        if (durable) {
            val json = serializeShelfMap(snapshot)
            synchronized(commitLock) {
                if (comicShelfGen.get() == gen) {
                    commitShelfMap(
                        "comic_bookshelves_json", json,
                        "room_bookshelves_dirty_gen_comic", gen
                    )
                }
            }
            mirrorBookshelves("comic", snapshot, gen)
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                val json = serializeShelfMap(snapshot)
                val admitted = synchronized(commitLock) {
                    if (comicShelfGen.get() != gen) {
                        false
                    } else {
                        commitShelfMap(
                            "comic_bookshelves_json", json,
                            "room_bookshelves_dirty_gen_comic", gen
                        )
                        true
                    }
                }
                if (admitted) {
                    mirrorBookshelvesLocked("comic", snapshot, gen)
                }
            }
        }
    }

    fun loadComicBookshelves(): Map<String, BookshelfType> {
        return comicShelfCache ?: loadShelfMap("comic_bookshelves_json")
    }

    fun saveReadingProgress(
        map: Map<String, ReadingProgress>,
        durable: Boolean = false
    ) {
        val snapshot = map.toMap()
        val gen = synchronized(cacheLock) {
            progressCache = snapshot
            progressGen.incrementAndGet()
        }
        // Serialize + commit + mirror on the serial writer, never
        // the caller's (main) thread (ANR, 22 Dec 2026). The dirty
        // marker still commits with the JSON before the mirror,
        // inside the same queued job, so process death mid-queue
        // leaves the previous consistent JSON+Room pair trusted
        // instead of stale Room; only the newest progress update
        // can be lost, like apply(). Durable saves (library
        // removal) commit synchronously before returning instead.
        fun serialize(): String {
            val obj = JSONObject()
            for ((id, prog) in snapshot) {
                obj.put(
                    id,
                    JSONObject().apply {
                        put("currentChapter", prog.currentChapter)
                        put("totalChapters", prog.totalChapters)
                        put("lastReadText", prog.lastReadText)
                        put("updatedAtMs", prog.updatedAtMs)
                    }
                )
            }
            return obj.toString()
        }
        // Generation check + commit under commitLock, serialized
        // against the logout clear: an admitted save either
        // commits before the clear's removal or is superseded.
        fun commitIfCurrent(json: String): Boolean =
            synchronized(commitLock) {
                if (progressGen.get() != gen) {
                    false
                } else {
                    prefs?.edit()
                        ?.putString("reading_progress_json", json)
                        ?.putLong("room_progress_dirty_gen", gen.toLong())
                        ?.commit()
                    true
                }
            }
        if (durable) {
            if (commitIfCurrent(serialize())) {
                mirrorProgress(snapshot, gen)
            }
            return
        }
        roomScope.launch {
            roomMutex.withLock {
                if (commitIfCurrent(serialize())) {
                    mirrorProgressLocked(snapshot, gen)
                }
            }
        }
    }

    /** Room-hydrated state once available; legacy JSON before that. */
    fun loadReadingProgress(): Map<String, ReadingProgress> =
        progressCache ?: loadReadingProgressJson()

    internal fun loadReadingProgressJson(): Map<String, ReadingProgress> {
        val raw = prefs?.getString("reading_progress_json", null) ?: return emptyMap()
        val result = mutableMapOf<String, ReadingProgress>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = obj.optJSONObject(id) ?: continue
                result[id] = ReadingProgress(
                    currentChapter = item.optInt("currentChapter", 1),
                    totalChapters = item.optInt("totalChapters", 1),
                    lastReadText = item.optString("lastReadText", "Terakhir dibaca"),
                    updatedAtMs = item.optLong("updatedAtMs", 0L)
                )
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return result
    }
}
