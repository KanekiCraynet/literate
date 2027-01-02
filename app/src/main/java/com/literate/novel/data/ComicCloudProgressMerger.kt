package com.literate.novel.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Cloud reading-progress merge for comics, extracted from
 * ComicRepository. Per-item merge rules,
 * source-chapter-number identity resolution, and the Shinigami
 * metadata backfill are unchanged; repository state is reached
 * only through the constructor callbacks. Owned by
 * ComicRepository.
 */
internal class ComicCloudProgressMerger(
    private val repoScope: CoroutineScope,
    private val chapterResolver: ComicChapterResolver,
    private val getComicById: (String) -> ComicItem?,
    private val ensureComicRegistered: (GuestStorage.ComicProgressEntry) -> Unit,
    private val updateLookup: (String, (ComicItem) -> ComicItem) -> Unit
) {

    fun cleanComicTitle(raw: String): String = raw
        .replace(Regex("""^(?:Baca\s+(?:Komik|Manga|Manhwa|Manhua)\s+)""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*(?:Bahasa\s+Indonesia|Sub\s+Indo|Indonesia)\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    internal fun isUuidLike(text: String): Boolean {
        val clean = text.removePrefix("sg_").removePrefix("md_").trim()
        return Regex("""^[0-9a-fA-F]{8}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{4}[-\s][0-9a-fA-F]{12}$""")
            .matches(clean)
    }

    internal fun readableTitleFromId(id: String): String {
        val slug = id
            .removePrefix("wz_manga_")
            .removePrefix("wz_manhwa_")
            .removePrefix("wz_")
            .removePrefix("ki_")
            .removePrefix("km_")
            .removePrefix("sg_")
            .removePrefix("md_")
            .removePrefix("wt_")
        if (isUuidLike(slug)) return ""
        return cleanComicTitle(
            slug.replace('-', ' ').replace('_', ' ').trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
        ).ifBlank { id }
    }

    private val resolvingMetaIds = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Cloud rows carry no chapter path: an equal-timestamp echo
     * retaining the local identity must not wipe the stored path
     * that path-first resume relies on. A different resolved
     * chapter takes its own path.
     */
    internal fun mergedChapterPath(
        entry: GuestStorage.ComicProgressEntry,
        prev: GuestStorage.ComicProgressEntry?,
        identity: Int,
        cloudPosition: Int,
        resolved: Boolean,
        chapters: List<ComicChapter>
    ): String = when {
        entry.chapterPath.isNotBlank() &&
            entry.currentChapter == identity -> entry.chapterPath
        // Only an equal-timestamp echo retains the local path: a
        // newer cloud row may name a different chapter under the
        // same identity/position after a provider renumbering,
        // and path-first resume would open the older chapter.
        prev != null && identity > 0 &&
            entry.updatedAt == prev.updatedAt &&
            identity == prev.currentChapter &&
            prev.effectivePosition == cloudPosition -> prev.chapterPath
        resolved -> chapters.getOrNull(cloudPosition - 1)?.path.orEmpty()
        else -> ""
    }

    fun applyCloudReadingProgress(rawEntries: List<GuestStorage.ComicProgressEntry>) {
        val entries = rawEntries
        val existingById = GuestStorage.loadAllComicProgress().associateBy { it.comicId }
        // Per-item merge, never wholesale replace (21 Dec 2026
        // review): a cloud row applies only when it is at least as
        // new as the local entry and no local write/delete for the
        // item is still in flight. Local-only progress (guest
        // reading, a push that has not landed) survives the pull.
        val pendingPushIds = SupabaseSync.pendingProgressPushIds("comic")
        val pendingDeleteIds = SupabaseSync.pendingProgressDeleteIds("comic")
        val cloudWinners = entries.filter { entry ->
            entry.comicId !in pendingDeleteIds && cloudProgressWins(
                existingById[entry.comicId]?.updatedAt ?: 0L,
                entry.updatedAt,
                entry.comicId in pendingPushIds
            )
        }
        val toResolve = ArrayList<String>()
        val normalized = cloudWinners.map { entry ->
            val prev = existingById[entry.comicId]
            val mem = getComicById(entry.comicId)
            val rawTitle = when {
                entry.title.isNotBlank() && entry.title != entry.comicId && !isUuidLike(entry.title) -> entry.title
                mem != null && mem.title.isNotBlank() && mem.title != mem.id && !isUuidLike(mem.title) -> mem.title
                prev != null && prev.title.isNotBlank() && prev.title != prev.comicId && !isUuidLike(prev.title) -> prev.title
                else -> readableTitleFromId(entry.comicId)
            }
            val cleanTitle = cleanComicTitle(rawTitle).ifBlank { "Memuat komik..." }
            val cover = entry.coverUrl
                .ifBlank { mem?.coverUrl.orEmpty() }
                .ifBlank { prev?.coverUrl.orEmpty() }
            val path = entry.path
                .ifBlank { mem?.path.orEmpty() }
                .ifBlank { prev?.path.orEmpty() }

            if ((rawTitle.isBlank() || cover.isBlank()) && entry.comicId.startsWith("sg_")) {
                toResolve.add(entry.comicId)
            }

            // Cloud rows carry position, not provider identity. Keep
            // the local identity when it still matches that position;
            // otherwise resolve it from loaded chapters if possible.
            // Unresolved stays separate (identity 0 + flag): storing
            // the position as currentChapter made resume treat it as
            // an identity (position 3 of [3, 7, 9] opened chapter 3).
            val cloudPosition = entry.effectivePosition
            val (identity, resolved) = chapterResolver.cloudProgressIdentity(
                prev, mem?.chapters.orEmpty(), cloudPosition
            )
            val chapterPath = mergedChapterPath(
                entry, prev, identity, cloudPosition, resolved,
                mem?.chapters.orEmpty()
            )
            val fixed = entry.copy(
                title = cleanTitle,
                coverUrl = cover,
                path = path,
                currentChapter = identity,
                currentPosition = cloudPosition,
                identityResolved = resolved,
                chapterPath = chapterPath
            )
            ensureComicRegistered(fixed)
            fixed
        }
        val appliedIds = normalized.map { it.comicId }.toSet()
        val keptLocal = existingById.values.filter {
            it.comicId !in appliedIds && it.comicId !in pendingDeleteIds
        }
        val merged = (normalized + keptLocal)
            .sortedByDescending { it.updatedAt }
        GuestStorage.replaceAllComicProgress(merged)
        // Local entry beat a cloud row on stamp but its push is not
        // in flight (it failed, or predates login): re-push it so
        // cloud converges instead of re-litigating every pull.
        for (entry in entries) {
            val local = existingById[entry.comicId] ?: continue
            if (entry.comicId in appliedIds ||
                entry.comicId in pendingPushIds ||
                entry.comicId in pendingDeleteIds ||
                local.updatedAt <= entry.updatedAt
            ) continue
            SupabaseSync.pushReadingProgress(
                "comic", local.comicId, local.effectivePosition,
                local.totalChapters, clientUpdatedAtMs = local.updatedAt,
                isConvergenceRepush = true
            )
        }

        for (cid in toResolve.distinct()) {
            if (!resolvingMetaIds.add(cid)) continue
            repoScope.launch {
                try {
                    val meta = ShinigamiApi.fetchMetaById(cid) ?: return@launch
                    val (realTitle, realCover) = meta
                    val cleaned = cleanComicTitle(realTitle).ifBlank { realTitle }
                    val curList = GuestStorage.loadAllComicProgress()
                    val target = curList.find { it.comicId == cid } ?: return@launch
                    val updated = target.copy(
                        title = cleaned,
                        coverUrl = realCover.ifBlank { target.coverUrl }
                    )
                    GuestStorage.saveComicProgressEntry(updated)
                    updateLookup(cid) { old ->
                        old.copy(
                            title = cleaned,
                            coverUrl = realCover.ifBlank { old.coverUrl }
                        )
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        SupabaseSync.notifyCollectionChanged()
                    }
                } finally {
                    resolvingMetaIds.remove(cid)
                }
            }
        }
    }
}
