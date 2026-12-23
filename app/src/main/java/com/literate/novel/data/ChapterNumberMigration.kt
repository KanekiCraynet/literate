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

    /** Old positional slot -> new source number, for every
     * slot the new list can name. */
    fun mappingFor(chapters: List<ChapterItem>): Map<Int, Int> =
        chapters.mapIndexed { index, chapter ->
            (index + 1) to chapter.number
        }.toMap()

    /** Migrated progress, or null when there is nothing to do. */
    fun migrateProgress(
        progress: ReadingProgress?,
        detail: Novel
    ): ReadingProgress? {
        if (progress == null || detail.chaptersList.isEmpty()) {
            return null
        }
        val mapping = mappingFor(detail.chaptersList)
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
