package com.literate.novel.data

import org.json.JSONArray
import java.io.File

/**
 * On-disk comic chapter files: staging/swap recovery, page
 * image validation, and manifest parsing. Extracted from
 * DownloadManager (1,302 LOC); stateless, same file names and
 * validation rules as before.
 */
internal object DownloadChapterFiles {

    private val tempChapterDirRegex = Regex("""^(.+)\.(old|tmp)-(\d+)$""")

    internal fun isTempChapterDirName(name: String): Boolean =
        tempChapterDirRegex.matches(name)

    /**
     * Deterministic staging dir for one chapter (matches the temp
     * pattern, so scans/exports ignore it). Unlike the old
     * nanoTime staging it survives a failed/cancelled attempt:
     * pages already validated are reused on retry instead of
     * re-downloading a 100-page chapter from page one. The
     * source.json written before the page loop binds it to one
     * exact page list; a different list discards it.
     */
    internal fun stagingDirName(chapterId: String): String =
        "$chapterId.tmp-0"

    /** Resume staging worth keeping across restarts. */
    internal fun isResumeStaging(dir: File): Boolean =
        dir.name.endsWith(".tmp-0") &&
            File(dir, "source.json").isFile

    /**
     * Startup recovery for a comic download swap killed mid-flight.
     * The swap renames dir -> `<ch>.old-<ts>`, then staging -> dir,
     * then deletes the old copy; a kill between renames stranded the
     * only good copy under the temp name, invisible to the reader.
     * Restore the newest old copy when the chapter dir is missing,
     * promote a fully-written staging dir (valid manifest, all pages
     * present) the same way, and drop temp dirs whose chapter is
     * already in place. Chapters with a live download are untouched.
     */
    internal fun recoverInterruptedComicSwaps(
        comicsDir: File,
        isActive: (comicId: String, chapterId: String) -> Boolean = { _, _ -> false }
    ) {
        comicsDir.listFiles()?.filter { it.isDirectory }?.forEach { comicDir ->
            val temps = comicDir.listFiles()
                ?.filter { it.isDirectory && isTempChapterDirName(it.name) }
                .orEmpty()
            if (temps.isEmpty()) return@forEach
            val byChapter = temps.groupBy {
                tempChapterDirRegex.find(it.name)!!.groupValues[1]
            }
            for ((chapterId, dirs) in byChapter) {
                if (isActive(comicDir.name, chapterId)) continue
                val target = File(comicDir, chapterId)
                if (!target.exists()) {
                    val sorted = dirs.sortedByDescending {
                        tempChapterDirRegex.find(it.name)!!.groupValues[3]
                            .toLongOrNull() ?: 0L
                    }
                    // Prefer a restorable old copy; a staging dir is
                    // only promoted when its manifest proves it was
                    // fully written before the kill.
                    val candidate = sorted.firstOrNull {
                        it.name.contains(".old-")
                    } ?: sorted.firstOrNull { staging ->
                        manifestPageNames(staging)?.all { name ->
                            File(staging, name).let { f -> f.isFile && f.length() > 0 }
                        } == true
                    }
                    if (candidate != null) {
                        if (candidate.renameTo(target)) {
                            // Keep resume staging: its validated
                            // pages still serve the next attempt.
                            dirs.filter {
                                it != candidate && !isResumeStaging(it)
                            }.forEach { it.deleteRecursively() }
                        }
                        // Rename failed: keep every copy for the next
                        // startup instead of deleting the only one.
                        continue
                    }
                }
                // Chapter already in place (or only incomplete
                // staging): temp dirs must not linger as phantoms,
                // except resume staging bound to a page list.
                dirs.filter { !isResumeStaging(it) }
                    .forEach { it.deleteRecursively() }
            }
        }
    }

    /**
     * A downloaded page is only trusted when its magic bytes say
     * image AND the decoder can read real dimensions within a sane
     * pixel budget. An HTML block page or truncated write saved as
     * page_NNN.jpg used to count as a complete download forever.
     */
    internal fun isValidImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        if (SafExport.sniffImageFormat(bytes.copyOf(16)) == null) return false
        val opts = android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outWidth > 0 && opts.outHeight > 0 &&
            opts.outWidth.toLong() * opts.outHeight <= MAX_PAGE_PIXELS
    }

    internal fun isValidImageFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16) return false
        val header = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read <= 0) ByteArray(0) else buf.copyOf(read)
            }
        }.getOrNull() ?: return false
        if (SafExport.sniffImageFormat(header) == null) return false
        val opts = android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth > 0 && opts.outHeight > 0 &&
            opts.outWidth.toLong() * opts.outHeight <= MAX_PAGE_PIXELS
    }

    private const val MAX_PAGE_PIXELS = 64L * 1024 * 1024

    /** Manifest entries must be plain page file names inside [dir]. */
    internal fun manifestPageNames(dir: File): List<String>? {
        val manifest = File(dir, "manifest.json")
        if (!manifest.isFile) return null
        return runCatching {
            val arr = JSONArray(manifest.readText(Charsets.UTF_8))
            if (arr.length() == 0) return@runCatching null
            val names = (0 until arr.length()).map { arr.optString(it) }
            // Reject path traversal / foreign names outright: a
            // tampered manifest must not point the reader outside
            // the chapter directory.
            if (names.any { !Regex("^page_\\d+\\.jpg$").matches(it) }) {
                return@runCatching null
            }
            names
        }.getOrNull()
    }
}
