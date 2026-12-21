package com.literate.novel.data

/**
 * Pure decisions for exporting a finished download into the user's SAF
 * folder: what MIME type / extension the exported copy carries, and
 * which existing children count as the same file. An export never
 * overwrites or deletes an existing child: a byte-identical copy
 * already counts as exported, and a same-named file with different
 * content (the user's own file, or an older export we cannot prove
 * we own) keeps its name while the new copy gets a unique one.
 *
 * Comic pages are stored internally as `page_NNN.jpg` whatever bytes
 * the provider actually sent, so the exported name and MIME type must
 * come from the file's magic bytes, not its internal extension.
 */
internal object SafExport {

    data class Format(val mimeType: String, val extension: String)

    /** Sniff an image format from its leading bytes; null if unknown. */
    fun sniffImageFormat(header: ByteArray): Format? {
        fun startsWith(vararg bytes: Int): Boolean =
            header.size >= bytes.size &&
                bytes.indices.all { header[it] == bytes[it].toByte() }

        fun asciiAt(offset: Int, text: String): Boolean =
            header.size >= offset + text.length &&
                text.indices.all { header[offset + it] == text[it].code.toByte() }

        return when {
            startsWith(0xFF, 0xD8, 0xFF) -> Format("image/jpeg", "jpg")
            startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ->
                Format("image/png", "png")
            asciiAt(0, "GIF8") -> Format("image/gif", "gif")
            asciiAt(0, "RIFF") && asciiAt(8, "WEBP") -> Format("image/webp", "webp")
            asciiAt(4, "ftyp") && (asciiAt(8, "avif") || asciiAt(8, "avis")) ->
                Format("image/avif", "avif")
            startsWith(0x42, 0x4D) -> Format("image/bmp", "bmp")
            else -> null
        }
    }

    /**
     * Format for the exported copy of [fileName] whose first bytes are
     * [header]. Text stays text; images follow the sniffed format and
     * only fall back to the extension when the bytes are unrecognised.
     */
    fun formatFor(fileName: String, header: ByteArray): Format {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "txt" -> Format("text/plain", "txt")
            "json" -> Format("application/json", "json")
            else -> sniffImageFormat(header) ?: when (ext) {
                "jpg", "jpeg" -> Format("image/jpeg", "jpg")
                "png" -> Format("image/png", "png")
                "webp" -> Format("image/webp", "webp")
                "gif" -> Format("image/gif", "gif")
                "avif" -> Format("image/avif", "avif")
                "bmp" -> Format("image/bmp", "bmp")
                else -> Format("application/octet-stream", ext)
            }
        }
    }

    /** Exported display name: same base name, extension of [format]. */
    fun displayName(fileName: String, format: Format): String {
        val base = fileName.substringBeforeLast('.', fileName)
        return if (format.extension.isEmpty()) base else "$base.${format.extension}"
    }

    /**
     * True when [candidate] is a provider-renamed copy of [target],
     * e.g. `page_000 (1).jpg` for `page_000.jpg`. Providers create
     * these when createDocument is called for a name that exists.
     */
    fun isDuplicateName(candidate: String, target: String): Boolean {
        if (candidate == target) return false
        val base = target.substringBeforeLast('.', target)
        val ext = target.substringAfterLast('.', "")
        val pattern = if (ext.isEmpty()) {
            Regex("^${Regex.escape(base)} \\(\\d+\\)$")
        } else {
            Regex("^${Regex.escape(base)} \\(\\d+\\)\\.${Regex.escape(ext)}$")
        }
        return pattern.matches(candidate)
    }

    /**
     * Byte equality of two streams regardless of the chunk sizes each
     * side returns per read (SAF providers may return smaller chunks
     * than a local file for identical content).
     */
    fun streamsEqual(a: java.io.InputStream, b: java.io.InputStream): Boolean {
        val ba = java.io.BufferedInputStream(a)
        val bb = java.io.BufferedInputStream(b)
        while (true) {
            val x = ba.read()
            val y = bb.read()
            if (x != y) return false
            if (x == -1) return true
        }
    }

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")

    /**
     * True when [candidate] may be an earlier export of the same file
     * as [target]: same base name with another image extension (older
     * versions exported every page as .jpg), or a numbered duplicate
     * of either. Callers must still verify identical content before
     * deleting — a same-named file the user edited is theirs.
     */
    fun isSameBaseExport(candidate: String, target: String): Boolean {
        if (candidate == target) return false
        val targetBase = target.substringBeforeLast('.', target)
        val targetExt = target.substringAfterLast('.', "").lowercase()
        val candidateExt = candidate.substringAfterLast('.', "").lowercase()
        val extMatches = candidateExt == targetExt ||
            (candidateExt in imageExtensions && targetExt in imageExtensions)
        if (!extMatches) return false
        val candidateBase = candidate.substringBeforeLast('.', candidate)
        return candidateBase == targetBase ||
            Regex("^${Regex.escape(targetBase)} \\(\\d+\\)$").matches(candidateBase)
    }

    /**
     * First free variant of [displayName] given [existingNames]:
     * the name itself when free, otherwise `base (1).ext`,
     * `base (2).ext`, ... Existing files are never renamed or
     * overwritten to make room.
     */
    fun uniqueName(displayName: String, existingNames: Collection<String>): String {
        if (displayName !in existingNames) return displayName
        val base = displayName.substringBeforeLast('.', displayName)
        val ext = displayName.substringAfterLast('.', "")
        var n = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
            if (candidate !in existingNames) return candidate
            n++
        }
    }
}
