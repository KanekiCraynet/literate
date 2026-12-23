package com.literate.novel.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * SAF export of downloaded chapters into the user-picked folder,
 * extracted from DownloadManager (1786 LOC god object, review
 * 23 Dec 2026). DownloadManager delegates to this; context and
 * downloads root come through providers so init order and the
 * single owners of that state stay unchanged.
 */
class DownloadExporter(
    private val contextProvider: () -> Context?,
    private val downloadsRootProvider: () -> File?
) {
    /**
     * Last SAF export failure, shown in Profil under the download
     * folder. The internal copy still downloads fine, but a failed
     * copy into the user's folder must never be silent. Cleared by
     * the next fully successful export or a new folder pick.
     */
    var exportError by mutableStateOf<String?>(null)
        private set

    /** True while [retryExports] re-copies internal downloads. */
    var isRetryingExport by mutableStateOf(false)
        private set

    /** DownloadManager reports adult-export blocks through here. */
    fun reportExportError(message: String?) {
        exportError = message
    }

    /** User-picked download folder (SAF tree URI), persisted. */
    fun exportTreeUri(): Uri? {
        val ctx = contextProvider() ?: return null
        val raw = ctx.getSharedPreferences("literate_downloads", Context.MODE_PRIVATE)
            .getString("export_tree_uri", null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    /**
     * Persist a newly picked export folder. Returns false (and keeps
     * the old folder) when the persistable grant cannot be taken, so
     * the UI never claims a folder exports would silently fail into.
     */
    fun setExportTree(uri: Uri): Boolean {
        val ctx = contextProvider() ?: return false
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val taken = runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
        }.isSuccess
        if (!taken) {
            exportError = "Izin folder download tidak bisa disimpan. " +
                "Pilih folder lain, atau download hanya tersimpan di aplikasi."
            return false
        }
        val previous = exportTreeUri()
        if (previous != null && previous != uri) {
            runCatching {
                ctx.contentResolver.releasePersistableUriPermission(previous, flags)
            }
        }
        ctx.getSharedPreferences("literate_downloads", Context.MODE_PRIVATE)
            .edit().putString("export_tree_uri", uri.toString()).apply()
        exportError = null
        return true
    }

    enum class ExportOutcome { SKIPPED, SUCCESS, FAILED }

    /** Record the aggregate export result of one download for the UI. */
    fun reportExport(failed: Int, total: Int) {
        exportError = if (failed == 0) {
            null
        } else {
            "Download tersimpan di aplikasi, tapi $failed dari $total file " +
                "gagal disalin ke folder download. Cek izin folder di Profil, " +
                "lalu coba salin ulang dari sana."
        }
    }

    /**
     * Re-copy every internal download into the export folder. This is
     * the recovery path for a failed export: the chapter stays marked
     * downloaded (its internal copy is fine), so re-downloading is
     * blocked by the UI guards and cannot retry the copy. A
     * byte-identical copy already in the folder counts as exported,
     * which makes the retry idempotent without overwriting anything.
     * Returns true when every
     * file copied (or no folder is set).
     */
    suspend fun retryExports(): Boolean {
        if (isRetryingExport) return false
        val root = downloadsRootProvider() ?: return false
        if (exportTreeUri() == null) return false
        isRetryingExport = true
        return try {
            withContext(Dispatchers.IO) {
                var failed = 0
                var total = 0
                fun export(relativePath: String, file: File) {
                    when (exportToUserFolder(relativePath, file)) {
                        ExportOutcome.FAILED -> { failed++; total++ }
                        ExportOutcome.SUCCESS -> total++
                        ExportOutcome.SKIPPED -> Unit
                    }
                }
                File(root, "novels").listFiles()?.filter { it.isDirectory }
                    ?.forEach { novelDir ->
                        novelDir.listFiles()
                            ?.filter { it.isFile && it.extension.equals("txt", true) }
                            ?.forEach { export("novels/${novelDir.name}/${it.name}", it) }
                    }
                File(root, "comics").listFiles()?.filter { it.isDirectory }
                    // Adult downloads are never copied out to
                    // the user's folder (see adultExportBlocked).
                    ?.filter { !AgeGate.isAdultItem(it.name) }
                    ?.forEach { comicDir ->
                        comicDir.listFiles()
                            ?.filter { it.isDirectory && !DownloadManager.isTempChapterDirName(it.name) }
                            ?.forEach { chapterDir ->
                                val manifest = File(chapterDir, "manifest.json")
                                if (!manifest.exists()) return@forEach
                                val names = runCatching {
                                    JSONArray(manifest.readText(Charsets.UTF_8))
                                }.getOrNull() ?: return@forEach
                                for (i in 0 until names.length()) {
                                    val fname = names.optString(i)
                                    val file = File(chapterDir, fname)
                                    if (file.exists() && file.length() > 0) {
                                        export(
                                            "comics/${comicDir.name}/${chapterDir.name}/$fname",
                                            file
                                        )
                                    }
                                }
                            }
                    }
                if (total > 0) reportExport(failed, total)
                failed == 0
            }
        } finally {
            isRetryingExport = false
        }
    }

    /**
     * Copy a finished download into the user's folder so the files are
     * theirs and visible in a file manager, Mihon-style. The internal
     * copy stays as the reader's working copy, so a revoked folder
     * grant never fails the download itself — but the failure is
     * reported via [reportExport] instead of swallowed. An existing
     * child is never overwritten or deleted: a byte-identical copy
     * (same name, provider-renamed duplicate, or old-extension
     * export) already counts as exported, and a same-named file
     * with different content keeps its name while this copy is
     * written under a unique name. The exported name/MIME follow
     * the real bytes (see [SafExport]).
     */
    /**
     * Adult downloads never export to the user's SAF folder,
     * locked or unlocked. A copy in a user folder sits outside
     * the age gate: after logout/lock it stayed readable in any
     * file manager while the internal copy was access-locked
     * (21 Dec 2026 re-check). Adult chapters live only in
     * internal storage, where the gate controls access; the
     * export retry and the per-file check here share this rule.
     * Copies exported by older versions cannot be told apart
     * from the user's own files and are not deleted.
     */
    internal fun adultExportBlocked(relativePath: String): Boolean {
        val parts = relativePath.split('/')
        return parts.size >= 2 && parts[0] == "comics" &&
            AgeGate.isAdultItem(parts[1])
    }

    fun exportToUserFolder(relativePath: String, source: File): ExportOutcome {
        if (adultExportBlocked(relativePath)) {
            return ExportOutcome.SKIPPED
        }
        val ctx = contextProvider() ?: return ExportOutcome.SKIPPED
        val tree = exportTreeUri() ?: return ExportOutcome.SKIPPED
        return try {
            val resolver = ctx.contentResolver
            var parentDocId = DocumentsContract.getTreeDocumentId(tree)
            val parts = relativePath.split('/')

            // (documentId, displayName, mimeType)
            fun childrenOf(docId: String): List<Triple<String, String, String>> {
                val childrenUri =
                    DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                // A null cursor is a provider failure, not an empty
                // folder: treating it as empty created duplicate dirs.
                val cursor = resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    ),
                    null, null, null
                ) ?: throw IllegalStateException("SAF query returned no cursor")
                return cursor.use {
                    buildList {
                        while (it.moveToNext()) {
                            val id = it.getString(0) ?: continue
                            add(Triple(id, it.getString(1) ?: "", it.getString(2) ?: ""))
                        }
                    }
                }
            }

            // Stable directory mapping: when a user file occupies a
            // required folder name, the provider creates e.g.
            // "comics (1)" instead. Remembering that document id per
            // tree+path keeps every page and every retry in the same
            // folder instead of minting "comics (2)", "(3)", ...
            val dirPrefs = ctx.getSharedPreferences(
                "literate_downloads", Context.MODE_PRIVATE
            )
            var dirPath = ""
            for (dir in parts.dropLast(1)) {
                dirPath = if (dirPath.isEmpty()) dir else "$dirPath/$dir"
                val mapKey = "export_dir:${tree.toString().hashCode()}:$dirPath"
                val children = childrenOf(parentDocId)
                val dirs = children.filter {
                    it.third == DocumentsContract.Document.MIME_TYPE_DIR
                }
                // Only a real directory can be descended into; a
                // user file with the same name is left alone.
                // Preference: exact name, then the remembered
                // provider-renamed directory, then any renamed
                // variant (mapping lost, e.g. prefs cleared).
                val existing = dirs.firstOrNull { it.second == dir }
                    ?: dirs.firstOrNull { it.first == dirPrefs.getString(mapKey, null) }
                    ?: dirs.filter { SafExport.isDuplicateName(it.second, dir) }
                        .minByOrNull { it.second }
                parentDocId = existing?.first ?: run {
                    val parentUri =
                        DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
                    val created = DocumentsContract.createDocument(
                        resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, dir
                    ) ?: throw IllegalStateException("SAF createDocument(dir) returned null")
                    DocumentsContract.getDocumentId(created)
                }
                dirPrefs.edit().putString(mapKey, parentDocId).apply()
            }

            val header = source.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read <= 0) ByteArray(0) else buf.copyOf(read)
            }
            val format = SafExport.formatFor(parts.last(), header)
            val displayName = SafExport.displayName(parts.last(), format)

            val siblings = childrenOf(parentDocId)
                .filter { it.third != DocumentsContract.Document.MIME_TYPE_DIR }
            // A byte-identical copy under the target name, a
            // provider-renamed duplicate, or the old blanket-.jpg
            // name already is this export: nothing to write, and
            // nothing of the user's is touched. Content is compared,
            // never assumed from the name alone.
            val candidates = siblings.filter {
                it.second == displayName ||
                    SafExport.isSameBaseExport(it.second, displayName)
            }
            val alreadyExported = candidates.any { (docId, _, _) ->
                val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                runCatching {
                    resolver.openInputStream(docUri)?.use { input ->
                        source.inputStream().use { expected ->
                            SafExport.streamsEqual(input, expected)
                        }
                    } ?: false
                }.getOrDefault(false)
            }
            if (alreadyExported) return ExportOutcome.SUCCESS

            // Same name but different content (or unreadable): that
            // file is not proven ours, so it is never overwritten.
            // Write under the first free unique name instead.
            val targetName = SafExport.uniqueName(
                displayName, siblings.map { it.second }
            )
            val parentUri =
                DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
            val doc = DocumentsContract.createDocument(
                resolver, parentUri, format.mimeType, targetName
            ) ?: throw IllegalStateException("SAF createDocument(file) returned null")
            // "wt" truncates the just-created empty document: plain
            // "w" appends on some providers.
            val out = resolver.openOutputStream(doc, "wt")
                ?: throw IllegalStateException("SAF openOutputStream returned null")
            val written = out.use { stream ->
                source.inputStream().use { it.copyTo(stream) }
            }
            check(written == source.length()) {
                "SAF export wrote $written of ${source.length()} bytes"
            }
            ExportOutcome.SUCCESS
        } catch (e: Exception) {
            android.util.Log.w("LITERATE_SAF", "export $relativePath failed", e)
            ExportOutcome.FAILED
        }
    }

}
