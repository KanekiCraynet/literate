package com.literate.novel.data

/**
 * Positional -> source chapter number migration (owner
 * decision 23 Dec 2026). Before this change Kakuyomu,
 * IndoWebNovel, Kaori, RueNovel, NovelVibes,
 * LightNovelsTranslations and LightNovelsAI numbered chapters
 * by list position; Syosetsu/RanahNovel already used source
 * numbers and never migrate.
 *
 * Mapping: old progress N meant "the Nth readable chapter".
 * The new readable list is in source order, so N maps to the
 * source number of the chapter now at index N-1. Downloads
 * map the same way per old slot. Limits, documented:
 * - A list whose readable set changed (RanahNovel wait-locked
 *   chapters leaving, Kakuyomu growing past the old 7) maps
 *   by position in the new list; progress past the new end
 *   clamps to the last readable chapter. Nothing is deleted.
 * - Translation cache keys embed the old number and are not
 *   renamed; affected chapters re-translate once. Chapter
 *   body cache is keyed by URL hash and is unaffected.
 * - Runs once per novel, only against a complete detail
 *   list, so a partial fallback cannot bake in a wrong map.
 */
internal object ChapterNumberMigration {
    private val MIGRATING_PREFIXES = listOf(
        "kk_", "iw_", "kt_", "rue_", "nv_", "lnt_", "lnai_"
    )

    fun needsMigration(novelId: String): Boolean =
        MIGRATING_PREFIXES.any { novelId.startsWith(it) }

    /**
     * Old positional slot -> new source number.
     *
     * Old numbering differed per provider: NovelVibes,
     * LightNovelsAI and LightNovelsTranslations numbered by
     * full-list position with locked chapters occupying their
     * slot, so their old slot indexes the merged
     * readable+locked list (a locked slot maps to the nearest
     * readable chapter at or before it). The other migrating
     * providers numbered readable chapters only.
     */
    fun mappingFor(detail: Novel): Map<Int, Int> {
        val fullListOld = detail.id.startsWith("nv_") ||
            detail.id.startsWith("lnai_") ||
            detail.id.startsWith("lnt_")
        if (!fullListOld) {
            return detail.chaptersList.mapIndexed { index, chapter ->
                (index + 1) to chapter.number
            }.toMap()
        }
        // Duplicate-offset keys (100335) sort by their source
        // number so old positional slots keep their order.
        val merged = (detail.chaptersList + detail.lockedChapters)
            .sortedBy {
                if (it.number >= 100000) it.number - 100000
                else it.number
            }
        val out = HashMap<Int, Int>()
        var lastReadable: Int? = null
        for ((index, chapter) in merged.withIndex()) {
            if (!chapter.locked) lastReadable = chapter.number
            val target = if (chapter.locked) {
                lastReadable
            } else chapter.number
            if (target != null) out[index + 1] = target
        }
        return out
    }

    /** Migrated progress, or null when there is nothing to do. */
    fun migrateProgress(
        progress: ReadingProgress?,
        detail: Novel
    ): ReadingProgress? {
        if (progress == null || detail.chaptersList.isEmpty()) {
            return null
        }
        val mapping = mappingFor(detail)
        val old = progress.currentChapter
        val mapped = mapping[old]
            ?: detail.chaptersList.last().number
        val total = maxOf(
            detail.chapters,
            detail.chaptersList.last().number
        ).coerceAtLeast(1)
        if (mapped == old && total == progress.totalChapters) {
            return null
        }
        return progress.copy(
            currentChapter = mapped,
            totalChapters = total,
            updatedAtMs = System.currentTimeMillis()
        )
    }
}
