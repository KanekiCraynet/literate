package com.literate.novel.data

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Bookmarked comic meta, comic reading progress, and word-replacement persistence. Cap drops are reported back to GuestStorage, which owns the user-visible notice.
 * Extracted from GuestStorage (1,566 LOC god object); owns no
 * state of its own and reads the SharedPreferences GuestStorage
 * initialized, through the provider so init order stays exactly
 * as before. Prefs keys and JSON shapes are unchanged.
 */
class GuestComicLibraryStore(
    private val prefsProvider: () -> SharedPreferences?,
    private val recordCapDrop: (category: String, dropped: Int) -> Unit
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

    fun saveBookmarkedComicMeta(comic: ComicItem) =
        saveBookmarkedComicMetas(listOf(comic))

    /**
     * Bulk meta save for cloud imports: one read/rebuild/write
     * for the whole batch instead of one per comic on the main
     * thread. Incoming order is newest-first and wins dedupe;
     * existing metas not in the batch keep their order after it.
     */
    fun saveBookmarkedComicMetas(comics: List<ComicItem>) {
        if (comics.isEmpty()) return
        val p = prefs ?: return
        val incomingIds = comics.map { it.id }.toSet()
        val existing = loadBookmarkedComicMetas()
            .filter { it.id !in incomingIds }
        val updated = GuestStorage.cappedBookmarkedMetas(comics + existing)
        recordCapDrop(
            "meta",
            (comics + existing).distinctBy { it.id }.size - updated.size
        )
        val arr = JSONArray()
        for (c in updated) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("title", c.title)
                    put("type", c.type.name)
                    put("path", c.path)
                    put("coverUrl", c.coverUrl)
                    put("status", c.status)
                    // Genres/adult/author must survive the meta
                    // round-trip so the adult metadata flag and
                    // author are not lost on reload.
                    put("genres", JSONArray(c.genres))
                    put("isAdult", c.isAdult)
                    put("author", c.author)
                    put("estimatedChapters", c.chapters.size.coerceAtLeast(c.estimatedChapters))
                }
            )
        }
        p.edit().putString("comic_bookmarked_meta_json", arr.toString()).apply()
    }

    fun loadBookmarkedComicMetas(): List<ComicItem> {
        val raw = prefs?.getString("comic_bookmarked_meta_json", null) ?: return emptyList()
        val list = ArrayList<ComicItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val title = obj.optString("title", "")
                if (id.isBlank() || title.isBlank()) continue
                val type = ComicType.entries.find { it.name == obj.optString("type", "") } ?: ComicType.MANGA
                val genresArr = obj.optJSONArray("genres")
                val genres = if (genresArr == null) {
                    // Legacy metas stored no genres.
                    listOf(type.label)
                } else {
                    (0 until genresArr.length())
                        .map { genresArr.optString(it) }
                        .filter { it.isNotBlank() }
                }
                list.add(
                    ComicItem(
                        id = id,
                        title = title,
                        type = type,
                        path = obj.optString("path", ""),
                        coverUrl = obj.optString("coverUrl", ""),
                        status = obj.optString("status", "Ongoing"),
                        genres = genres,
                        estimatedChapters = obj.optInt("estimatedChapters", 0),
                        // Derive from id/genres too: a legacy
                        // meta written before isAdult persisted
                        // keeps its adult metadata flag.
                        isAdult = obj.optBoolean("isAdult", false) ||
                            isAdultSourceId(id) ||
                            hasAdultGenre(genres),
                        author = obj.optString("author", "")
                    )
                )
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return list
    }

    fun saveComicProgressEntry(entry: GuestStorage.ComicProgressEntry) {
        val p = prefs ?: return
        val existing = loadAllComicProgress().filter { it.comicId != entry.comicId }
        val updated = GuestStorage.cappedComicProgress(listOf(entry) + existing)
        recordCapDrop(
            "progress",
            existing.size + 1 - updated.size
        )
        val arr = JSONArray()
        for (e in updated) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("chapterPath", e.chapterPath)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun replaceAllComicProgress(entries: List<GuestStorage.ComicProgressEntry>) {
        val p = prefs ?: return
        val capped = GuestStorage.cappedComicProgress(entries)
        recordCapDrop(
            "progress",
            entries.distinctBy { it.comicId }.size - capped.size
        )
        val arr = JSONArray()
        for (e in capped) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("chapterPath", e.chapterPath)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun removeComicProgressEntry(comicId: String) {
        val p = prefs ?: return
        val remaining = loadAllComicProgress().filter { it.comicId != comicId }
        val arr = JSONArray()
        for (e in remaining) {
            arr.put(
                JSONObject().apply {
                    put("comicId", e.comicId)
                    put("title", e.title)
                    put("coverUrl", e.coverUrl)
                    put("currentChapter", e.currentChapter)
                    put("currentPosition", e.currentPosition)
                    put("identityResolved", e.identityResolved)
                    put("chapterPath", e.chapterPath)
                    put("totalChapters", e.totalChapters)
                    put("path", e.path)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        p.edit().putString("comic_library_progress_json", arr.toString()).apply()
    }

    fun loadAllComicProgress(): List<GuestStorage.ComicProgressEntry> {
        val raw = prefs?.getString("comic_library_progress_json", null) ?: return emptyList()
        val list = ArrayList<GuestStorage.ComicProgressEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("comicId", "")
                val title = obj.optString("title", "")
                if (id.isBlank() || title.isBlank()) continue
                list.add(
                    GuestStorage.ComicProgressEntry(
                        comicId = id,
                        title = title,
                        coverUrl = obj.optString("coverUrl", ""),
                        currentChapter = obj.optInt("currentChapter", 1),
                        currentPosition = obj.optInt("currentPosition", 0),
                        // Rows written before the flag existed stored
                        // the cloud position as currentChapter when
                        // both match; positional resume is correct
                        // for those and for sequential numbering.
                        identityResolved = if (obj.has("identityResolved")) {
                            obj.optBoolean("identityResolved", true)
                        } else {
                            !(obj.optInt("currentPosition", 0) > 0 &&
                                obj.optInt("currentChapter", 1) ==
                                obj.optInt("currentPosition", 0))
                        },
                        totalChapters = obj.optInt("totalChapters", 1).coerceAtLeast(1),
                        path = obj.optString("path", ""),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        // Legacy rows predate the field.
                        chapterPath = obj.optString("chapterPath", "")
                    )
                )
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun saveWordReplacements(novelId: String, rules: List<WordReplaceRule>) {
        val p = prefs ?: return
        val arr = JSONArray()
        for (rule in rules) {
            arr.put(
                JSONObject().apply {
                    put("from", rule.from)
                    put("to", rule.to)
                    put("wholeWord", rule.wholeWord)
                }
            )
        }
        p.edit().putString("word_replace_$novelId", arr.toString()).apply()
    }

    fun loadWordReplacements(novelId: String): List<WordReplaceRule> {
        val raw = prefs?.getString("word_replace_$novelId", null) ?: return emptyList()
        val result = mutableListOf<WordReplaceRule>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val from = obj.optString("from", "")
                val to = obj.optString("to", "")
                if (from.isNotEmpty()) {
                    result.add(
                        WordReplaceRule(
                            from = from,
                            to = to,
                            wholeWord = obj.optBoolean("wholeWord", true)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return result
    }
}
