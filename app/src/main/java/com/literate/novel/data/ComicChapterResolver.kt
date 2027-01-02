package com.literate.novel.data

/**
 * Pure comic chapter identity/numbering rules, extracted from
 * ComicRepository (1,203 LOC). No state, no I/O: source chapter
 * numbers stay the progress key, positions stay positional, and
 * identity-vs-position resolution is unchanged.
 */
internal class ComicChapterResolver {

    internal fun chapterNum(title: String): Double? {
        // Prefer the number attached to a chapter keyword: the first
        // number in "Vol 2 Chapter 5" is the volume, not the chapter.
        Regex("""(?i)\b(?:chapter|ch|episode|ep)\.?\s*(\d+(?:\.\d+)?)""")
            .find(title)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return it }
        return Regex("""(\d+(?:\.\d+)?)""").find(title)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    fun sanitizeChapters(list: List<ComicChapter>): List<ComicChapter> {
        if (list.size < 3) {
            return list.mapIndexed { idx, ch -> ch.copy(position = idx + 1) }
        }
        // DoujinDesu (dd_ch_ paths) assigns stable identities and
        // provider order itself (numeric chapter_number order;
        // titles are independent, e.g. "Prolog" for chapter 1).
        // Preserve both: title-based sorting below would move a
        // numberless title last and renumbering would break saved
        // identity when a decimal/duplicate chapter appears.
        if (list.all { it.path.startsWith("dd_ch_") } &&
            list.map { it.number }.let { numbers ->
                numbers.distinct().size == numbers.size &&
                    numbers.all { it > 0 }
            }
        ) {
            return list.mapIndexed { idx, ch ->
                ch.copy(position = idx + 1)
            }
        }
        val keyed = list.map { ch -> ch to chapterNum(ch.title) }
            .sortedBy { it.second ?: Double.MAX_VALUE }
        // Keep the provider's real chapter numbers when they parse
        // uniquely: renumbering 1..N made chapter 10.5 / gaps /
        // a list starting at chapter 50 indistinguishable from a
        // different numbering scheme, and cross-provider chapter
        // identity checks compared invented numbers. Only fall back
        // to positional numbers when parsing is ambiguous.
        val parsed = keyed.mapNotNull { it.second }
        val usable = parsed.size == keyed.size &&
            parsed.distinct().size == parsed.size &&
            parsed.all { it == it.toInt().toDouble() && it >= 0 }
        // Ambiguous titles (37 a / 37 b) with provider numbers
        // forming a 1..N permutation carry legacy identities
        // that may differ from display position only under the
        // MangaSusuku identity contract (ms_ch_ paths, saved
        // resume). A bare permutation proves nothing for other
        // providers: Keiyoushi/KomikIndo sort volume-prefixed
        // labels by volume before numbering 1..N, so preserving
        // those numbers would silently retarget saved progress
        // to a different chapter. They keep the historical
        // positional renumbering in chapter-label order.
        val legacyPermutation =
            keyed.all { it.first.path.startsWith("ms_ch_") } &&
                keyed.map { it.first.number }.sorted() ==
                (1..keyed.size).toList()
        return if (usable) {
            keyed.mapIndexed { idx, (ch, num) ->
                ch.copy(number = num!!.toInt(), position = idx + 1)
            }
        } else if (legacyPermutation) {
            // Retained numbers may be raw provider numbers
            // (sorted by the first title number, e.g. volume).
            // Saved identities are the historical sanitized
            // rank: stable chapter-keyword order over that raw
            // provider order. This keeps 37 b = 1, 37 a = 2
            // and makes saved 1 select Vol 2 Chapter 1, not
            // Vol 1 Chapter 2.
            val historicalIdentity = HashMap<String, Int>()
            list.sortedBy { it.number }
                .sortedBy {
                    chapterNum(it.title) ?: Double.MAX_VALUE
                }
                .forEachIndexed { idx, ch ->
                    historicalIdentity[ch.path] = idx + 1
                }
            keyed.mapIndexed { idx, (ch, _) ->
                ch.copy(
                    number = historicalIdentity[ch.path]
                        ?: ch.number,
                    position = idx + 1
                )
            }
        } else {
            keyed.mapIndexed { idx, (ch, _) ->
                ch.copy(number = idx + 1, position = idx + 1)
            }
        }
    }

    /**
     * Positional (1..size) progress for a chapter identity. Returns
     * position to total; identity is never clamped into the total.
     * Unknown identity / no chapter list falls back to treating
     * [chapterNumber] as a legacy positional value.
     */
    internal fun comicProgressPosition(
        chapters: List<ComicChapter>,
        chapterNumber: Int,
        totalChapters: Int
    ): Pair<Int, Int> {
        val total = maxOf(totalChapters, chapters.size).coerceAtLeast(1)
        val idx = chapters.indexOfFirst { it.number == chapterNumber }
        val position = when {
            idx >= 0 -> chapters[idx].position.takeIf { it in 1..total } ?: (idx + 1)
            else -> chapterNumber.coerceIn(1, total)
        }
        return position to total
    }

    /** Resolve a reader entry point: identity first, else position. */
    internal fun resolveComicChapter(
        chapters: List<ComicChapter>,
        chapterNumberOrPosition: Int
    ): ComicChapter? =
        chapters.firstOrNull { it.number == chapterNumberOrPosition }
            ?: chapters.getOrNull(chapterNumberOrPosition - 1)
            ?: chapters.firstOrNull()

    /**
     * Resume resolve with the kind known: an unresolved cloud
     * position must resolve by position only, never identity-first.
     * A stored chapter path wins over both: identities can be
     * renumbered when a provider adds a decimal/duplicate chapter,
     * but the path still names the chapter that was read. A path
     * that no longer exists falls back to identity/position.
     */
    internal fun resolveResumeChapter(
        chapters: List<ComicChapter>,
        chapterOrPosition: Int,
        isPosition: Boolean,
        chapterPath: String = ""
    ): ComicChapter? =
        chapters.firstOrNull {
            chapterPath.isNotBlank() && it.path == chapterPath
        } ?: if (isPosition) {
            chapters.getOrNull(chapterOrPosition - 1) ?: chapters.firstOrNull()
        } else {
            resolveComicChapter(chapters, chapterOrPosition)
        }

    /**
     * Identity for a cloud position: the local identity when it
     * still matches, else the loaded chapter at that position,
     * else unresolved (0 to false) until chapters load.
     */
    internal fun cloudProgressIdentity(
        prev: GuestStorage.ComicProgressEntry?,
        chapters: List<ComicChapter>,
        cloudPosition: Int
    ): Pair<Int, Boolean> = when {
        prev != null && !prev.resumeIsPosition &&
            prev.effectivePosition == cloudPosition ->
            prev.currentChapter to true
        else -> chapters.getOrNull(cloudPosition - 1)?.number
            ?.let { it to true } ?: (0 to false)
    }

    /**
     * A lending source's chapter list must agree with the chapters
     * already known: same work by title is not enough when its
     * numbering covers a different range (split parts, restarted
     * numbering). Empty base = nothing to contradict.
     */
    internal fun chapterNumbersAgree(
        base: List<ComicChapter>,
        candidate: List<ComicChapter>
    ): Boolean {
        if (base.isEmpty() || candidate.isEmpty()) return candidate.isNotEmpty()
        val baseNums = base.map { it.number }.toSet()
        val candNums = candidate.map { it.number }.toSet()
        val overlap = baseNums.intersect(candNums).size
        // Most known chapters must exist in the lender under the
        // same number; a near-disjoint set is a different numbering.
        return overlap >= (baseNums.size * 4 + 4) / 5
    }

    /**
     * Chapter-source identity check: a fallback source may only lend
     * chapters when its title is the same work (canonical key equal or
     * strong title score). No match means no chapters, never a guess.
     */
    internal fun pickChapterSourceMatch(
        loadedTitle: String,
        aliases: List<String>,
        candidates: List<ComicItem>,
        loadedType: ComicType? = null
    ): ComicItem? {
        val loadedKey = SearchAliasHelper.canonicalGroupKey(loadedTitle)
        val loadedParts = partNumbers(loadedTitle)
        return candidates.firstOrNull { c ->
            val candidateParts = partNumbers(c.title)
            // Episode/season/part numbers must agree when both sides
            // state them: Episode 1 never lends chapters to Episode 8,
            // even when an episode-free alias scores high.
            val partsAgree = loadedParts.all { (kind, num) ->
                candidateParts[kind]?.let { it == num } ?: true
            } && candidateParts.all { (kind, num) ->
                loadedParts[kind]?.let { it == num } ?: true
            }
            // A manga never lends chapters to the manhwa/novel of
            // the same name when both types are known.
            (loadedType == null || c.type == loadedType) &&
                partsAgree && (SearchAliasHelper.canonicalGroupKey(c.title) == loadedKey ||
                SearchAliasHelper.scoreTitleMatch(c.title, aliases) >= 820)
        }
    }

    internal fun partNumbers(title: String): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        for (kind in listOf("episode", "season", "part", "chapter")) {
            Regex("""(?i)\b$kind\s*(\d+)""").find(title)?.groupValues?.get(1)
                ?.toIntOrNull()?.let { out[kind] = it }
        }
        return out
    }
}
