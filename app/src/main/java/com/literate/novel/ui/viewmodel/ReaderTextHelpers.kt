package com.literate.novel.ui.viewmodel

import com.literate.novel.data.ChapterItem
import com.literate.novel.data.ReaderScrollPosition
import com.literate.novel.data.WordReplaceRule

/**
 * Pure reader text/chapter helpers, extracted from
 * ReaderViewModel (1,251 LOC). Same package, same internal
 * signatures; no behaviour change.
 */

/** Paragraph split, unchanged from the screen. */
internal fun splitParagraphs(text: String?): List<String> =
    text?.split(Regex("""\n+"""))
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() }
        ?: emptyList()

/**
 * Scroll restore decision, once per chapter: progressive
 * translation partials grow the paragraph list repeatedly, so
 * restoring on every size change yanked the reader back to the
 * saved position while they scrolled during streaming. Restore
 * only when not yet done for this chapter, paragraphs exist,
 * and either enough of them cover the saved index or the load
 * truly finished, so the index can be clamped. The loading UI
 * flag must not decide this: the first partial switches it off
 * while streaming continues, which clamped the restore to the
 * short partial and spent the once-per-chapter flag.
 */
internal fun shouldRestoreScroll(
    alreadyRestored: Boolean,
    saved: ReaderScrollPosition?,
    currentChapterNumber: Int,
    paragraphCount: Int,
    loadFinished: Boolean
): Boolean {
    if (alreadyRestored || saved == null) return false
    if (saved.chapterNumber != currentChapterNumber) return false
    if (saved.itemIndex <= 0 && saved.scrollOffset <= 0) return false
    if (paragraphCount == 0) return false
    return paragraphCount > saved.itemIndex || loadFinished
}

/** Word replacement with case preservation, unchanged. */
internal fun applyWordReplacements(
    text: String,
    rules: List<WordReplaceRule>
): String {
    var result = text
    for (rule in rules) {
        if (rule.from.isBlank()) continue
        val escaped = Regex.escape(rule.from)
        val pattern = if (rule.wholeWord) {
            Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE)
        } else {
            Regex(escaped, RegexOption.IGNORE_CASE)
        }
        result = pattern.replace(result) { match ->
            val matched = match.value
            when {
                matched.all { !it.isLetter() || it.isUpperCase() } &&
                    matched.any { it.isLetter() } ->
                    rule.to.uppercase()
                matched.firstOrNull()?.isUpperCase() == true ->
                    rule.to.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase()
                        else it.toString()
                    }
                else -> rule.to
            }
        }
    }
    return result
}

/** Chapter search in the list dialog: title or number substring. */
internal fun filterReaderChapters(
    chapters: List<ChapterItem>,
    query: String
): List<ChapterItem> {
    val q = query.trim()
    return if (q.isBlank()) chapters
    else chapters.filter {
        it.title.contains(q, ignoreCase = true) ||
            it.number.toString().contains(q)
    }
}

/**
 * Exact chapter index; a stored number that is now locked or
 * gone (source-number migration, wait-locked RanahNovel)
 * resumes at the nearest readable chapter at or before it,
 * never silently back at chapter 1.
 */
internal fun readerChapterIndex(
    chapters: List<ChapterItem>,
    chapterNumber: Int
): Int {
    val exact = chapters.indexOfFirst { it.number == chapterNumber }
    if (exact >= 0) return exact
    val before = chapters.indexOfLast { it.number < chapterNumber }
    return if (before >= 0) before else 0
}

/** Unknown stored theme names fall back to DARK, as before. */
internal fun normalizeReaderThemeName(name: String): String =
    if (name in setOf("DARK", "SEPIA", "LIGHT")) name else "DARK"
