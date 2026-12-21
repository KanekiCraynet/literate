package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object DownloadManager {
    private var downloadsRoot: File? = null

    val downloadedNovelChapters = mutableStateMapOf<String, Set<Int>>()
    val downloadedComicChapters = mutableStateMapOf<String, Set<String>>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()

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

    private val dmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null

    /** User-picked download folder (SAF tree URI), persisted. */
    fun exportTreeUri(): Uri? {
        val ctx = appContext ?: return null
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
        val ctx = appContext ?: return false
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

    private enum class ExportOutcome { SKIPPED, SUCCESS, FAILED }

    /** Record the aggregate export result of one download for the UI. */
    private fun reportExport(failed: Int, total: Int) {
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
     * blocked by the UI guards and cannot retry the copy. Overwrite
     * semantics make the retry idempotent. Returns true when every
     * file copied (or no folder is set).
     */
    suspend fun retryExports(): Boolean {
        if (isRetryingExport) return false
        val root = downloadsRoot ?: return false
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
                    ?.forEach { comicDir ->
                        comicDir.listFiles()?.filter { it.isDirectory }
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
     * export of the same file is overwritten in place (provider
     * duplicates from older versions are removed), and the exported
     * name/MIME follow the real bytes (see [SafExport]).
     */
    private fun exportToUserFolder(relativePath: String, source: File): ExportOutcome {
        val ctx = appContext ?: return ExportOutcome.SKIPPED
        val tree = exportTreeUri() ?: return ExportOutcome.SKIPPED
        return try {
            val resolver = ctx.contentResolver
            var parentDocId = DocumentsContract.getTreeDocumentId(tree)
            val parts = relativePath.split('/')

            fun childrenOf(docId: String): List<Pair<String, String>> {
                val childrenUri =
                    DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                // A null cursor is a provider failure, not an empty
                // folder: treating it as empty created duplicate dirs.
                val cursor = resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ),
                    null, null, null
                ) ?: throw IllegalStateException("SAF query returned no cursor")
                return cursor.use {
                    buildList {
                        while (it.moveToNext()) {
                            val id = it.getString(0) ?: continue
                            add(id to (it.getString(1) ?: ""))
                        }
                    }
                }
            }

            for (dir in parts.dropLast(1)) {
                val existing = childrenOf(parentDocId).firstOrNull { it.second == dir }
                parentDocId = existing?.first ?: run {
                    val parentUri =
                        DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
                    val created = DocumentsContract.createDocument(
                        resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, dir
                    ) ?: throw IllegalStateException("SAF createDocument(dir) returned null")
                    DocumentsContract.getDocumentId(created)
                }
            }

            val header = source.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read <= 0) ByteArray(0) else buf.copyOf(read)
            }
            val format = SafExport.formatFor(parts.last(), header)
            val displayName = SafExport.displayName(parts.last(), format)

            val siblings = childrenOf(parentDocId)
            val sameName = siblings.filter { it.second == displayName }
            // Earlier exports of this file under a provider-renamed
            // " (1)" name or the old blanket .jpg extension. Only a
            // byte-identical copy is deleted: a same-named file the
            // user edited or kept themselves is never touched.
            val staleCopies = sameName.drop(1) + siblings.filter {
                SafExport.isSameBaseExport(it.second, displayName)
            }
            var cleanupFailed = false
            staleCopies.forEach { (docId, _) ->
                val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                val identical = runCatching {
                    resolver.openInputStream(docUri)?.use { input ->
                        source.inputStream().use { expected ->
                            val a = ByteArray(8192)
                            val b = ByteArray(8192)
                            while (true) {
                                val na = input.read(a)
                                val nb = expected.read(b)
                                if (na != nb) return@use false
                                if (na == -1) return@use true
                                for (i in 0 until na) {
                                    if (a[i] != b[i]) return@use false
                                }
                            }
                            @Suppress("UNREACHABLE_CODE")
                            true
                        }
                    } ?: false
                }.getOrDefault(false)
                if (identical) {
                    val deleted = runCatching {
                        DocumentsContract.deleteDocument(resolver, docUri)
                    }.getOrDefault(false)
                    if (!deleted) cleanupFailed = true
                }
            }
            val doc = sameName.firstOrNull()?.let { (docId, _) ->
                DocumentsContract.buildDocumentUriUsingTree(tree, docId)
            } ?: run {
                val parentUri =
                    DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
                DocumentsContract.createDocument(
                    resolver, parentUri, format.mimeType, displayName
                ) ?: throw IllegalStateException("SAF createDocument(file) returned null")
            }
            // "wt" truncates: plain "w" appends on some providers,
            // which would corrupt an overwritten export.
            val out = resolver.openOutputStream(doc, "wt")
                ?: throw IllegalStateException("SAF openOutputStream returned null")
            val written = out.use { stream ->
                source.inputStream().use { it.copyTo(stream) }
            }
            check(written == source.length()) {
                "SAF export wrote $written of ${source.length()} bytes"
            }
            // A byte-identical duplicate that could not be deleted
            // means the export is not clean yet; surface it instead
            // of clearing the error state.
            if (cleanupFailed) ExportOutcome.FAILED else ExportOutcome.SUCCESS
        } catch (e: Exception) {
            android.util.Log.w("LITERATE_SAF", "export $relativePath failed", e)
            ExportOutcome.FAILED
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (downloadsRoot != null) return
        val root = File(context.applicationContext.filesDir, "literate_downloads")
        downloadsRoot = root
        dmScope.launch {
            root.mkdirs()
            scanExistingDownloads()
        }
    }

    private suspend fun scanExistingDownloads() {
        val root = downloadsRoot ?: return
        val foundNovels = mutableMapOf<String, Set<Int>>()
        val foundComics = mutableMapOf<String, Set<String>>()
        val novelsDir = File(root, "novels")
        if (novelsDir.exists()) {
            novelsDir.listFiles()?.filter { it.isDirectory }?.forEach { nd ->
                val nums = nd.listFiles()
                    ?.mapNotNull { f ->
                        Regex("^ch_(\\d+)\\.txt$").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    ?.toSet()
                    .orEmpty()
                if (nums.isNotEmpty()) foundNovels[nd.name] = nums
            }
        }
        val comicsDir = File(root, "comics")
        if (comicsDir.exists()) {
            comicsDir.listFiles()?.filter { it.isDirectory }?.forEach { cd ->
                val chIds = cd.listFiles()
                    ?.filter { it.isDirectory && File(it, "manifest.json").exists() }
                    ?.map { it.name }
                    ?.toSet()
                    .orEmpty()
                if (chIds.isNotEmpty()) foundComics[cd.name] = chIds
            }
        }
        withContext(Dispatchers.Main) {
            downloadedNovelChapters.putAll(foundNovels)
            downloadedComicChapters.putAll(foundComics)
        }
    }

    fun isNovelChapterDownloaded(novelId: String, chapterNumber: Int): Boolean =
        downloadedNovelChapters[safeKey(novelId)]?.contains(chapterNumber) == true

    fun isNovelChapterDownloading(novelId: String, chapterNumber: Int): Boolean =
        activeDownloads["novel_${safeKey(novelId)}_$chapterNumber"] == true

    fun getDownloadedNovelChapterText(novelId: String, chapterNumber: Int): String? {
        val root = downloadsRoot ?: return null
        val file = File(root, "novels/${safeKey(novelId)}/ch_$chapterNumber.txt")
        if (!file.exists()) return null
        return try {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadNovelChapter(novelId: String, chapter: ChapterItem): Boolean {
        val sId = safeKey(novelId)
        val key = "novel_${sId}_${chapter.number}"
        val alreadyActive = withContext(Dispatchers.Main) {
            if (activeDownloads[key] == true) true else {
                activeDownloads[key] = true
                false
            }
        }
        if (alreadyActive) return false
        var saveStarted = false
        return try {
            val content = NovelRepository.loadChapterContent(novelId, chapter)
            if (content.isNullOrBlank()) return false
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "novels/$sId").apply { mkdirs() }
                val out = File(dir, "ch_${chapter.number}.txt")
                saveStarted = true
                out.writeText(content, Charsets.UTF_8)
                val outcome =
                    exportToUserFolder("novels/$sId/ch_${chapter.number}.txt", out)
                if (outcome != ExportOutcome.SKIPPED) {
                    reportExport(if (outcome == ExportOutcome.FAILED) 1 else 0, 1)
                }
                true
            }
            if (savedOk) {
                withContext(Dispatchers.Main) {
                    val cur = downloadedNovelChapters[sId].orEmpty()
                    downloadedNovelChapters[sId] = cur + chapter.number
                }
            }
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download (the
            // caller shows the failure message), not crash the
            // launching scope. Drop any partial file so the chapter
            // is not later scanned as downloaded.
            if (saveStarted) {
                downloadsRoot?.let { root ->
                    runCatching {
                        File(root, "novels/$sId/ch_${chapter.number}.txt").delete()
                    }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    val cur = downloadedNovelChapters[sId].orEmpty()
                    downloadedNovelChapters[sId] = cur - chapter.number
                }
            }
            false
        } finally {
            // NonCancellable: on a cancelled coroutine plain
            // withContext throws before remove runs, leaking the
            // active entry and blocking re-download all session.
            withContext(NonCancellable + Dispatchers.Main) {
                activeDownloads.remove(key)
            }
        }
    }

    fun deleteNovelChapterDownload(novelId: String, chapterNumber: Int) {
        val root = downloadsRoot ?: return
        val sId = safeKey(novelId)
        File(root, "novels/$sId/ch_$chapterNumber.txt").delete()
        val cur = downloadedNovelChapters[sId].orEmpty() - chapterNumber
        downloadedNovelChapters[sId] = cur
    }

    private fun safeKey(id: String): String = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")

    fun isComicChapterDownloaded(comicId: String, chapterKey: String): Boolean =
        downloadedComicChapters[safeKey(comicId)]?.contains(safeKey(chapterKey)) == true

    fun isComicChapterDownloading(comicId: String, chapterKey: String): Boolean =
        activeDownloads["comic_${safeKey(comicId)}_${safeKey(chapterKey)}"] == true

    fun getDownloadedComicPages(comicId: String, chapterKey: String): List<String>? {
        val root = downloadsRoot ?: return null
        val dir = File(root, "comics/${safeKey(comicId)}/${safeKey(chapterKey)}")
        val manifest = File(dir, "manifest.json")
        if (!manifest.exists()) return null
        return try {
            val arr = JSONArray(manifest.readText(Charsets.UTF_8))
            val paths = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val f = File(dir, arr.optString(i))
                if (f.exists() && f.length() > 0) {
                    paths.add("file://${f.absolutePath}")
                }
            }
            paths.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadComicChapter(comicId: String, chapter: ComicChapter): Boolean {
        val cId = safeKey(comicId)
        val chId = safeKey(chapter.path)
        val dlKey = "comic_${cId}_$chId"
        val alreadyActive = withContext(Dispatchers.Main) {
            if (activeDownloads[dlKey] == true) true else {
                activeDownloads[dlKey] = true
                false
            }
        }
        if (alreadyActive) return false
        var saveStarted = false
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) return false
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                saveStarted = true
                val dir = File(root, "comics/$cId/$chId").apply { mkdirs() }
                // Bind reusable page files to the exact page list they
                // came from: if this attempt's list differs from the
                // stored one (or none was stored), prior files cannot
                // be trusted by position and are fetched again.
                val sourceFile = File(dir, "source.json")
                val sourceJson = JSONArray(pageUrls).toString()
                val bound = runCatching {
                    sourceFile.readText(Charsets.UTF_8)
                }.getOrNull() == sourceJson
                if (!bound) {
                    dir.listFiles()
                        ?.filter { it.name.startsWith("page_") }
                        ?.forEach { it.delete() }
                    sourceFile.writeText(sourceJson, Charsets.UTF_8)
                }
                val fileNames = JSONArray()
                pageUrls.forEachIndexed { idx, imgUrl ->
                    if (!SafeHttps.isSafeExternalHttpsUrl(imgUrl)) return@forEachIndexed
                    val fname = "page_${idx.toString().padStart(3, '0')}.jpg"
                    val outFile = File(dir, fname)
                    if (!outFile.exists() || outFile.length() == 0L) {
                        val conn = SafeHttps.openSafeHttpsConnection(imgUrl) { c ->
                            c.connectTimeout = 9000
                            c.readTimeout = 12000
                            c.setRequestProperty("User-Agent", "Mozilla/5.0")
                            if (imgUrl.contains("shinigami")) {
                                c.setRequestProperty("Referer", "https://s1.shinigami.mx/")
                            } else if (imgUrl.contains("komiku")) {
                                c.setRequestProperty("Referer", "https://komiku.org/")
                            } else if (imgUrl.contains("pstatic.net") || imgUrl.contains("webtoons.com")) {
                                c.setRequestProperty("Referer", "https://www.webtoons.com/")
                            } else if (imgUrl.contains("weebcentral.com") || imgUrl.contains("compsci88.com") || imgUrl.contains("lastation.us")) {
                                c.setRequestProperty("Referer", "https://weebcentral.com/")
                            } else if (imgUrl.contains("komikindo") || imgUrl.contains(".lol/")) {
                                c.setRequestProperty("Referer", "https://komikindo.ch/")
                            } else if (imgUrl.contains("wurmz.net") || imgUrl.contains("klikcdn.com") || imgUrl.contains("uqni.net")) {
                                c.setRequestProperty("Referer", "https://wurmz.net/")
                            } else {
                                c.setRequestProperty("Referer", "https://mangapill.com/")
                            }
                        } ?: return@forEachIndexed
                        // Write via a temp file + rename so a failed
                        // write (e.g. storage full) never leaves a
                        // nonempty truncated page a retry would count
                        // as complete.
                        val tmpFile = File(dir, "$fname.tmp")
                        try {
                            if (conn.responseCode in 200..299) {
                                val bytes = conn.inputStream.use { it.readCappedBytes() }
                                tmpFile.writeBytes(bytes)
                                if (outFile.exists() && outFile.length() == 0L) {
                                    outFile.delete()
                                }
                                if (!tmpFile.renameTo(outFile)) tmpFile.delete()
                            }
                        } finally {
                            conn.disconnect()
                            if (tmpFile.exists()) tmpFile.delete()
                        }
                    }
                    if (outFile.exists() && outFile.length() > 0) {
                        fileNames.put(fname)
                    }
                }
                // Partial downloads are failures: only a chapter with
                // every page on disk gets a manifest (the downloaded
                // marker). Pages already fetched stay for the retry.
                if (fileNames.length() != pageUrls.size) {
                    runCatching { File(dir, "manifest.json").delete() }
                    return@withContext false
                }
                File(dir, "manifest.json").writeText(fileNames.toString(), Charsets.UTF_8)
                var exportFailed = 0
                var exportTotal = 0
                for (i in 0 until fileNames.length()) {
                    val fname = fileNames.optString(i)
                    when (exportToUserFolder("comics/$cId/$chId/$fname", File(dir, fname))) {
                        ExportOutcome.FAILED -> { exportFailed++; exportTotal++ }
                        ExportOutcome.SUCCESS -> exportTotal++
                        ExportOutcome.SKIPPED -> Unit
                    }
                }
                if (exportTotal > 0) reportExport(exportFailed, exportTotal)
                true
            }
            withContext(Dispatchers.Main) {
                val cur = downloadedComicChapters[cId].orEmpty()
                downloadedComicChapters[cId] = when {
                    savedOk -> cur + chId
                    saveStarted -> cur - chId
                    else -> cur
                }
            }
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download (the
            // caller shows the failure message), not crash the
            // launching scope, and must not leave the chapter marked
            // downloaded.
            if (saveStarted) {
                downloadsRoot?.let { root ->
                    runCatching {
                        File(root, "comics/$cId/$chId/manifest.json").delete()
                    }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    val cur = downloadedComicChapters[cId].orEmpty()
                    downloadedComicChapters[cId] = cur - chId
                }
            }
            false
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                activeDownloads.remove(dlKey)
            }
        }
    }
}
