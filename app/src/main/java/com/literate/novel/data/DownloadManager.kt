package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.ui.components.imageRefererFor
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import java.io.File

object DownloadManager {
    private var downloadsRoot: File? = null

    val downloadedNovelChapters = mutableStateMapOf<String, Set<Int>>()
    val downloadedComicChapters = mutableStateMapOf<String, Set<String>>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()

    /**
     * Download progress per active key, 0f..1f; -1f while the total
     * is unknown (novel chapter, or comic page list not fetched
     * yet). Fed by the WorkManager observer in [init] from the
     * worker's setProgress data, so it survives process death too.
     */
    val downloadProgress = mutableStateMapOf<String, Float>()

    /** Tag on every chapter download work request. */
    internal const val WORK_TAG = "literate_chapter_download"

    internal fun novelWorkKey(novelId: String, chapterNumber: Int): String =
        "novel_${safeKey(novelId)}_$chapterNumber"

    internal fun comicWorkKey(comicId: String, chapterPath: String): String =
        "comic_${safeKey(comicId)}_${safeKey(chapterPath)}"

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
                        comicDir.listFiles()
                            ?.filter { it.isDirectory && !isTempChapterDirName(it.name) }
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
                            SafExport.streamsEqual(input, expected)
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
        observeDownloadWork(context.applicationContext)
    }

    /**
     * Mirror WorkManager state into [activeDownloads] /
     * [downloadProgress]. WorkManager is the source of truth: it
     * persists the queue across process death, so a download
     * enqueued before a kill reappears here as active on the next
     * launch and its spinner/cancel affordance comes back with it.
     * Terminal states clear the entry; success rescans the disk so
     * the downloaded marker lands even when the worker finished in
     * a process the UI never saw.
     */
    private fun observeDownloadWork(context: Context) {
        dmScope.launch {
            // WorkInfos stay in the list after succeeding, so a
            // plain "any SUCCEEDED" check would rescan the whole
            // library on every later progress emission. Rescan
            // only for work ids not seen succeeded before; the
            // first emission after a restart still rescans once,
            // which is what restores downloaded markers.
            val knownSucceeded = mutableSetOf<java.util.UUID>()
            runCatching {
                WorkManager.getInstance(context)
                    .getWorkInfosByTagFlow(WORK_TAG)
                    .collect { infos ->
                        withContext(Dispatchers.Main) {
                            var succeeded = false
                            for (info in infos) {
                                val key = info.tags.firstOrNull {
                                    it.startsWith("novel_") ||
                                        it.startsWith("comic_")
                                } ?: continue
                                when (info.state) {
                                    WorkInfo.State.ENQUEUED,
                                    WorkInfo.State.RUNNING,
                                    WorkInfo.State.BLOCKED -> {
                                        activeDownloads[key] = true
                                        val done = info.progress.getInt(
                                            ChapterDownloadWorker.KEY_DONE, 0
                                        )
                                        val total = info.progress.getInt(
                                            ChapterDownloadWorker.KEY_TOTAL, 0
                                        )
                                        downloadProgress[key] =
                                            if (total > 0) {
                                                done.toFloat() / total
                                            } else {
                                                -1f
                                            }
                                    }
                                    WorkInfo.State.SUCCEEDED -> {
                                        activeDownloads.remove(key)
                                        downloadProgress.remove(key)
                                        if (knownSucceeded.add(info.id)) {
                                            succeeded = true
                                        }
                                    }
                                    WorkInfo.State.FAILED,
                                    WorkInfo.State.CANCELLED -> {
                                        activeDownloads.remove(key)
                                        downloadProgress.remove(key)
                                    }
                                }
                            }
                            knownSucceeded.retainAll(
                                infos.map { it.id }.toSet()
                            )
                            if (succeeded) {
                                dmScope.launch { scanExistingDownloads() }
                            }
                        }
                    }
            }
        }
    }

    /**
     * Build the unique work request for one chapter. KEEP policy at
     * enqueue time (see [enqueueChapterDownload]) is what makes a
     * second tap / second screen a no-op instead of a duplicate
     * download of the same chapter. Expedited so it starts now and
     * runs as a foreground service with a progress notification;
     * when the expedited quota is exhausted it degrades to regular
     * work instead of failing. Network constraint + exponential
     * backoff: a dead connection retries instead of dying.
     */
    internal fun chapterWorkRequest(
        key: String,
        input: androidx.work.Data
    ): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(input)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS
            )
            .setExpedited(
                OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST
            )
            .addTag(WORK_TAG)
            .addTag(key)
            .build()

    /**
     * Enqueue [request] as unique work named [key]. Returns false
     * only when there is no context yet (download cannot start);
     * an already-queued chapter returns true because the download
     * the user asked for is already on its way.
     */
    private suspend fun enqueueChapterDownload(
        key: String,
        request: OneTimeWorkRequest
    ): Boolean {
        val ctx = appContext ?: return false
        withContext(Dispatchers.Main) {
            activeDownloads[key] = true
            if (key !in downloadProgress) downloadProgress[key] = -1f
        }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            key, ExistingWorkPolicy.KEEP, request
        )
        return true
    }

    /** Cancel a queued/running novel chapter download from the UI. */
    fun cancelNovelDownload(novelId: String, chapterNumber: Int) {
        cancelChapterDownload(novelWorkKey(novelId, chapterNumber))
    }

    /** Cancel a queued/running comic chapter download from the UI. */
    fun cancelComicDownload(comicId: String, chapterPath: String) {
        cancelChapterDownload(comicWorkKey(comicId, chapterPath))
    }

    private fun cancelChapterDownload(key: String) {
        val ctx = appContext ?: return
        WorkManager.getInstance(ctx).cancelUniqueWork(key)
        // Clear optimistically; the observer confirms on CANCELLED.
        // A worker mid-swap keeps its integrity guarantees: staging
        // is discarded, any previous good copy stays untouched.
        activeDownloads.remove(key)
        downloadProgress.remove(key)
    }

    private suspend fun scanExistingDownloads() {
        val root = downloadsRoot ?: return
        val foundNovels = mutableMapOf<String, Set<Int>>()
        val foundComics = mutableMapOf<String, Set<String>>()
        val novelsDir = File(root, "novels")
        if (novelsDir.exists()) {
            novelsDir.listFiles()?.filter { it.isDirectory }?.forEach { nd ->
                val nums = nd.listFiles()
                    ?.filter { it.isFile && it.length() > 0 }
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
            recoverInterruptedComicSwaps(comicsDir) { comicId, chapterId ->
                activeDownloads["comic_${comicId}_$chapterId"] == true
            }
            comicsDir.listFiles()?.filter { it.isDirectory }?.forEach { cd ->
                val chIds = cd.listFiles()
                    ?.filter { dir ->
                        dir.isDirectory && !isTempChapterDirName(dir.name) &&
                            manifestPageNames(dir)?.all { name ->
                                isValidImageFile(File(dir, name))
                            } == true
                    }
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

    private val tempChapterDirRegex = Regex("""^(.+)\.(old|tmp)-(\d+)$""")

    internal fun isTempChapterDirName(name: String): Boolean =
        tempChapterDirRegex.matches(name)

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
                            dirs.filter { it != candidate }
                                .forEach { it.deleteRecursively() }
                        }
                        // Rename failed: keep every copy for the next
                        // startup instead of deleting the only one.
                        continue
                    }
                }
                // Chapter already in place (or only incomplete
                // staging): temp dirs must not linger as phantoms.
                dirs.forEach { it.deleteRecursively() }
            }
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

    /**
     * Queue a novel chapter download on WorkManager: it runs in the
     * background, survives process death, retries with backoff,
     * and shows a progress notification. Returns true when the
     * chapter is queued (or already was); completion lands in
     * [downloadedNovelChapters] via the worker/observer, not here.
     */
    suspend fun downloadNovelChapter(novelId: String, chapter: ChapterItem): Boolean {
        val key = novelWorkKey(novelId, chapter.number)
        return enqueueChapterDownload(
            key,
            chapterWorkRequest(
                key,
                workDataOf(
                    ChapterDownloadWorker.KEY_KIND to
                        ChapterDownloadWorker.KIND_NOVEL,
                    ChapterDownloadWorker.KEY_ID to novelId,
                    ChapterDownloadWorker.KEY_TITLE to chapter.title,
                    ChapterDownloadWorker.KEY_NUMBER to chapter.number,
                    ChapterDownloadWorker.KEY_POST_ID to
                        (chapter.postId ?: -1),
                    ChapterDownloadWorker.KEY_EXTERNAL_URL to
                        (chapter.externalUrl ?: "")
                )
            )
        )
    }

    /**
     * The download itself, run by [ChapterDownloadWorker]. The
     * staging/validation/export integrity rules are unchanged from
     * the pre-WorkManager implementation. [onProgress] receives
     * (done, total); a novel chapter is one unit, so it reports
     * (0, 0) indeterminate then (1, 1).
     */
    internal suspend fun runNovelDownload(
        novelId: String,
        chapter: ChapterItem,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Boolean {
        val sId = safeKey(novelId)
        val key = novelWorkKey(novelId, chapter.number)
        withContext(Dispatchers.Main) { activeDownloads[key] = true }
        onProgress(0, 0)
        return try {
            val content = NovelRepository.loadChapterContent(novelId, chapter)
            if (content.isNullOrBlank()) return false
            // Cancelled while fetching: do not save/export.
            currentCoroutineContext().ensureActive()
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "novels/$sId").apply { mkdirs() }
                val out = File(dir, "ch_${chapter.number}.txt")
                // Atomic staging+rename: a crash/full disk mid-write
                // must not leave a truncated chapter that the scan
                // later counts as downloaded, nor destroy the good
                // copy a re-download was replacing.
                if (!LiterateCache.writeTextAtomically(out, content)) {
                    return@withContext false
                }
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
            if (savedOk) onProgress(1, 1)
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download
            // (the worker retries, then fails), not crash the
            // worker. The atomic write never touched a previous
            // good copy, so there is nothing to clean up and the
            // chapter stays marked downloaded if it already was.
            false
        }
        // activeDownloads cleanup is owned by the WorkManager
        // observer on the terminal state: removing it here would
        // hide a download that is only waiting out its retry
        // backoff (ENQUEUED again) and block its cancel affordance.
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

    fun getDownloadedComicPages(comicId: String, chapterKey: String): List<String>? {
        val root = downloadsRoot ?: return null
        val dir = File(root, "comics/${safeKey(comicId)}/${safeKey(chapterKey)}")
        val names = manifestPageNames(dir) ?: return null
        // All-or-nothing: a chapter missing pages is not downloaded,
        // never a silently shortened page list.
        val files = names.map { File(dir, it) }
        if (files.any { !isValidImageFile(it) }) return null
        return files.map { "file://${it.absolutePath}" }
    }

    /**
     * Queue a comic chapter download on WorkManager (see
     * [downloadNovelChapter]). Returns true when queued or already
     * queued; completion lands in [downloadedComicChapters].
     */
    suspend fun downloadComicChapter(comicId: String, chapter: ComicChapter): Boolean {
        val key = comicWorkKey(comicId, chapter.path)
        return enqueueChapterDownload(
            key,
            chapterWorkRequest(
                key,
                workDataOf(
                    ChapterDownloadWorker.KEY_KIND to
                        ChapterDownloadWorker.KIND_COMIC,
                    ChapterDownloadWorker.KEY_ID to comicId,
                    ChapterDownloadWorker.KEY_TITLE to chapter.title,
                    ChapterDownloadWorker.KEY_NUMBER to chapter.number,
                    ChapterDownloadWorker.KEY_PATH to chapter.path
                )
            )
        )
    }

    /**
     * The download itself, run by [ChapterDownloadWorker]. The
     * staging/swap/validation integrity rules are unchanged from
     * the pre-WorkManager implementation. [onProgress] receives
     * (pages done, pages total) after each validated page.
     */
    internal suspend fun runComicDownload(
        comicId: String,
        chapter: ComicChapter,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Boolean {
        val cId = safeKey(comicId)
        val chId = safeKey(chapter.path)
        val dlKey = comicWorkKey(comicId, chapter.path)
        withContext(Dispatchers.Main) { activeDownloads[dlKey] = true }
        onProgress(0, 0)
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) return false
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                // The page loop below is blocking (sync HTTP per
                // page), so WorkManager cancellation cannot
                // interrupt it by itself: check between pages,
                // before the swap, and during export. Waste after
                // a cancel is bounded to the page in flight;
                // staging cleanup in finally discards the rest.
                val jobContext = currentCoroutineContext()
                // Cancel also aborts the page HTTP call in flight,
                // not just the next loop iteration: ResilientHttp
                // registers each OkHttp Call here and the job's
                // cancellation handler cancels it, so a user cancel
                // stops the socket read (and data spend) at once.
                val inFlightCall =
                    java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
                val cancelHandle = jobContext.job.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        inFlightCall.get()?.cancel()
                    }
                }
                val parent = File(root, "comics/$cId").apply { mkdirs() }
                val dir = File(parent, chId)
                // Build in a staging directory and swap only when
                // every page validated: a failed re-download never
                // destroys the previous good copy, and a partial
                // chapter never gets a manifest (downloaded marker).
                val staging = File(parent, "$chId.tmp-${System.nanoTime()}")
                staging.mkdirs()
                try {
                    // Reuse pages from the previous copy only when
                    // they were bound to this exact page list and
                    // still validate as images.
                    val sourceJson = JSONArray(pageUrls).toString()
                    val bound = runCatching {
                        File(dir, "source.json").readText(Charsets.UTF_8)
                    }.getOrNull() == sourceJson
                    val fileNames = JSONArray()
                    var complete = true
                    pageUrls.forEachIndexed { idx, imgUrl ->
                        jobContext.ensureActive()
                        val fname = "page_${idx.toString().padStart(3, '0')}.jpg"
                        val outFile = File(staging, fname)
                        val previous = File(dir, fname)
                        val reused = bound && isValidImageFile(previous) &&
                            runCatching {
                                previous.copyTo(outFile, overwrite = true)
                                isValidImageFile(outFile)
                            }.getOrDefault(false)
                        if (!reused) {
                            // DoH-capable fetch (ISP-blocked CDNs)
                            // with the same public-URL SSRF guard
                            // the reader image loader uses.
                            val bytes = if (ResilientHttp.isPublicHttpsUrl(imgUrl)) {
                                ResilientHttp.getBytesPublic(
                                    imgUrl,
                                    referer = imageRefererFor(imgUrl),
                                    isCancelled = {
                                        !jobContext.job.isActive
                                    },
                                    registerCall = { call ->
                                        inFlightCall.set(call)
                                        if (!jobContext.job.isActive) {
                                            call.cancel()
                                        }
                                    }
                                )
                            } else null
                            val ok = bytes != null && isValidImageBytes(bytes) &&
                                LiterateCache.writeFileAtomically(outFile, bytes)
                            if (!ok) complete = false
                        }
                        if (isValidImageFile(outFile)) {
                            fileNames.put(fname)
                        } else {
                            complete = false
                        }
                        onProgress(idx + 1, pageUrls.size)
                    }
                    if (!complete || fileNames.length() != pageUrls.size) {
                        return@withContext false
                    }
                    if (!LiterateCache.writeTextAtomically(
                            File(staging, "source.json"), sourceJson
                        ) ||
                        !LiterateCache.writeTextAtomically(
                            File(staging, "manifest.json"), fileNames.toString()
                        )
                    ) {
                        return@withContext false
                    }
                    jobContext.ensureActive()
                    // Swap staging into place; keep the old copy
                    // until the new one is fully in position.
                    val trash = File(parent, "$chId.old-${System.nanoTime()}")
                    val hadOld = dir.exists()
                    if (hadOld && !dir.renameTo(trash)) return@withContext false
                    if (!staging.renameTo(dir)) {
                        if (hadOld) trash.renameTo(dir)
                        return@withContext false
                    }
                    if (hadOld) trash.deleteRecursively()
                    var exportFailed = 0
                    var exportTotal = 0
                    for (i in 0 until fileNames.length()) {
                        jobContext.ensureActive()
                        val fname = fileNames.optString(i)
                        when (exportToUserFolder("comics/$cId/$chId/$fname", File(dir, fname))) {
                            ExportOutcome.FAILED -> { exportFailed++; exportTotal++ }
                            ExportOutcome.SUCCESS -> exportTotal++
                            ExportOutcome.SKIPPED -> Unit
                        }
                    }
                    if (exportTotal > 0) reportExport(exportFailed, exportTotal)
                    true
                } finally {
                    cancelHandle.dispose()
                    if (staging.exists()) staging.deleteRecursively()
                }
            }
            withContext(Dispatchers.Main) {
                if (savedOk) {
                    val cur = downloadedComicChapters[cId].orEmpty()
                    downloadedComicChapters[cId] = cur + chId
                }
                // On failure the previous copy (if any) is untouched,
                // so its downloaded marker stays truthful.
            }
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. surface as a failed download, not a
            // crash; staging cleanup in finally left any previous
            // good copy intact.
            false
        }
        // activeDownloads cleanup: observer-owned, as in
        // runNovelDownload (retry backoff must stay visible).
    }

}
