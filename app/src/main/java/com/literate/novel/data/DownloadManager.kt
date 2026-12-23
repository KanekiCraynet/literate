package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.data.source.ComicSourceRegistry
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
    // Identity+body snapshot lock: reader and writer replacement
    // sequence must not interleave.
    private val novelDownloadLock = Any()

    /**
     * Why a download body ended. The worker retries only
     * [TRANSIENT_FAILURE] (network, 5xx, write error); a
     * [PERMANENT_FAILURE] (no source route, adult source locked,
     * page 404/410) fails at once instead of re-downloading the
     * whole chapter three times on metered data.
     */
    enum class DownloadOutcome {
        SUCCESS, TRANSIENT_FAILURE, PERMANENT_FAILURE
    }

    /**
     * Last terminal download failure, shown in Profil next to the
     * export error. A download that ultimately fails must never be
     * silent: the user would believe the chapter is saved. Cleared
     * by the next enqueue or success.
     */
    var downloadError by mutableStateOf<String?>(null)
        private set

    /**
     * Keys whose cancel is in flight (cancelUniqueWork is async).
     * While a key is here the observer must not resurrect its
     * active state from a stale RUNNING snapshot, and a fresh
     * download of the same chapter must REPLACE the cancelling
     * work instead of being swallowed by KEEP.
     */
    private val cancellingKeys =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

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

    /**
     * Work keys double as unique-work names and tags, so they
     * must stay small even for a pathological id/path: past the
     * bound the variable part is hashed. Short keys keep the
     * readable legacy format, so queued work from before this
     * change still matches cancel/observer keys.
     */
    internal fun novelWorkKey(novelId: String, chapterNumber: Int): String {
        val plain = "novel_${safeKey(novelId)}_$chapterNumber"
        return if (plain.length <= MAX_WORK_KEY_LENGTH) plain
        else "novel_${LiterateCache.sha256Hex(novelId).take(32)}_$chapterNumber"
    }

    internal fun comicWorkKey(comicId: String, chapterPath: String): String {
        val plain = "comic_${safeKey(comicId)}_${safeKey(chapterPath)}"
        return if (plain.length <= MAX_WORK_KEY_LENGTH) plain
        else "comic_${safeKey(comicId).take(48)}_" +
            LiterateCache.sha256Hex(chapterPath).take(32)
    }

    private const val MAX_WORK_KEY_LENGTH = 180

    /** Length of a hashed comic work key for [comicId]. */
    private fun comicWorkKeyLength(comicId: String): Int =
        "comic_".length + comicId.take(48).length + 1 + 32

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
     * blocked by the UI guards and cannot retry the copy. A
     * byte-identical copy already in the folder counts as exported,
     * which makes the retry idempotent without overwriting anything.
     * Returns true when every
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
                    // Adult downloads are never copied out to
                    // the user's folder (see adultExportBlocked).
                    ?.filter { !AgeGate.isAdultItem(it.name) }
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

    private fun exportToUserFolder(relativePath: String, source: File): ExportOutcome {
        if (adultExportBlocked(relativePath)) {
            return ExportOutcome.SKIPPED
        }
        val ctx = appContext ?: return ExportOutcome.SKIPPED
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

    fun init(context: Context) {
        appContext = context.applicationContext
        if (downloadsRoot != null) return
        val root = File(context.applicationContext.filesDir, "literate_downloads")
        downloadsRoot = root
        dmScope.launch {
            root.mkdirs()
            pruneStalePayloads(context.applicationContext)
            scanExistingDownloads()
        }
        observeDownloadWork(context.applicationContext)
    }

    /**
     * Prune orphan payload files, keeping every payload an
     * unfinished work request still references (payload id tag).
     * If the work query fails, prune nothing.
     */
    private fun pruneStalePayloads(context: Context) {
        val keep = runCatching {
            WorkManager.getInstance(context)
                .getWorkInfosByTag(WORK_TAG).get()
                .filter { !it.state.isFinished }
                .flatMap { it.tags }
                .mapNotNull { tag ->
                    tag.removePrefix(PAYLOAD_TAG_PREFIX)
                        .takeIf { it != tag }
                }
                .toSet()
        }.getOrNull() ?: return
        DownloadWorkPayloadStore.pruneStale(context, keep)
    }

    internal const val PAYLOAD_TAG_PREFIX = "payload_"

    /** One WorkInfo flattened for the pure observer reducer. */
    internal data class WorkSnapshot(
        val key: String,
        val id: java.util.UUID,
        val state: WorkInfo.State,
        val done: Int = 0,
        val total: Int = 0,
        val error: String? = null
    )

    internal data class WorkReduction(
        /** key -> progress fraction (-1f indeterminate). */
        val active: Map<String, Float>,
        /** Keys whose work is all terminal in this snapshot. */
        val terminalKeys: Set<String>,
        val succeededIds: Set<java.util.UUID>,
        val failed: List<WorkSnapshot>
    )

    /**
     * Fold one WorkManager snapshot into UI state. WorkInfos for a
     * unique name accumulate (old CANCELLED beside the fresh
     * ENQUEUED after cancel -> re-download), so state is decided
     * per key, never per info: any non-terminal work keeps the key
     * active, and terminal events (success rescan, failure
     * message) fire only when every work for the key is terminal.
     * A key in [cancelling] stays inactive even if a stale
     * RUNNING snapshot arrives after the user cancelled.
     */
    internal fun reduceWorkSnapshots(
        snapshots: List<WorkSnapshot>,
        cancelling: Set<String>
    ): WorkReduction {
        val active = mutableMapOf<String, Float>()
        val terminalKeys = mutableSetOf<String>()
        val succeeded = mutableSetOf<java.util.UUID>()
        val failed = mutableListOf<WorkSnapshot>()
        for ((key, infos) in snapshots.groupBy { it.key }) {
            val live = infos.filter {
                it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.BLOCKED
            }
            if (live.isNotEmpty()) {
                if (key !in cancelling) {
                    val current = live.firstOrNull {
                        it.state == WorkInfo.State.RUNNING
                    } ?: live.first()
                    active[key] = if (current.total > 0) {
                        current.done.toFloat() / current.total
                    } else {
                        -1f
                    }
                }
            } else {
                terminalKeys += key
                infos.forEach { info ->
                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> succeeded += info.id
                        WorkInfo.State.FAILED -> failed += info
                        else -> Unit
                    }
                }
            }
        }
        return WorkReduction(active, terminalKeys, succeeded, failed)
    }

    /**
     * Mirror WorkManager state into [activeDownloads] /
     * [downloadProgress]. WorkManager is the source of truth: it
     * persists the queue across process death, so a download
     * enqueued before a kill reappears here as active on the next
     * launch and its spinner/cancel affordance comes back with it.
     * Terminal states clear the entry; success rescans the disk so
     * the downloaded marker lands even when the worker finished in
     * a process the UI never saw; terminal failure surfaces
     * [downloadError] instead of vanishing silently.
     */
    private fun observeDownloadWork(context: Context) {
        dmScope.launch {
            // WorkInfos stay in the list after finishing, so
            // success/failure side effects run once per work id;
            // the first emission after a restart still rescans
            // once, which restores downloaded markers.
            val knownSucceeded = mutableSetOf<java.util.UUID>()
            val knownFailed = mutableSetOf<java.util.UUID>()
            runCatching {
                WorkManager.getInstance(context)
                    .getWorkInfosByTagFlow(WORK_TAG)
                    .collect { infos ->
                        val snapshots = infos.mapNotNull { info ->
                            val key = info.tags.firstOrNull {
                                it.startsWith("novel_") ||
                                    it.startsWith("comic_")
                            } ?: return@mapNotNull null
                            WorkSnapshot(
                                key = key,
                                id = info.id,
                                state = info.state,
                                done = info.progress.getInt(
                                    ChapterDownloadWorker.KEY_DONE, 0
                                ),
                                total = info.progress.getInt(
                                    ChapterDownloadWorker.KEY_TOTAL, 0
                                ),
                                error = info.outputData.getString(
                                    ChapterDownloadWorker.KEY_ERROR
                                )
                            )
                        }
                        withContext(Dispatchers.Main) {
                            val reduction = reduceWorkSnapshots(
                                snapshots, cancellingKeys.toSet()
                            )
                            // Only keys present in this snapshot are
                            // touched: an optimistic enqueue not yet
                            // visible to WorkManager keeps its entry.
                            for (key in snapshots.map { it.key }.toSet()) {
                                val progress = reduction.active[key]
                                if (progress != null) {
                                    activeDownloads[key] = true
                                    downloadProgress[key] = progress
                                } else {
                                    activeDownloads.remove(key)
                                    downloadProgress.remove(key)
                                }
                            }
                            cancellingKeys.removeAll(
                                reduction.terminalKeys
                            )
                            var succeeded = false
                            for (id in reduction.succeededIds) {
                                if (knownSucceeded.add(id)) {
                                    succeeded = true
                                }
                            }
                            for (failure in reduction.failed) {
                                if (knownFailed.add(failure.id)) {
                                    downloadError = failure.error
                                        ?: "Download chapter gagal. " +
                                        "Cek koneksi lalu coba lagi."
                                }
                            }
                            if (succeeded) {
                                // Historical successes (first
                                // emission after restart) must not
                                // erase a current failure message;
                                // enqueue clears it instead.
                                dmScope.launch {
                                    scanExistingDownloads()
                                }
                            }
                            val currentIds =
                                snapshots.map { it.id }.toSet()
                            knownSucceeded.retainAll(currentIds)
                            knownFailed.retainAll(currentIds)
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
        input: androidx.work.Data,
        payloadId: String? = null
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
            .apply {
                if (payloadId != null) {
                    addTag(PAYLOAD_TAG_PREFIX + payloadId)
                }
            }
            .build()

    /**
     * Enqueue [request] as unique work named [key]. Returns false
     * only when there is no context yet (download cannot start);
     * an already-queued chapter returns true because the download
     * the user asked for is already on its way. KEEP makes a
     * second tap a no-op, except right after a cancel: the old
     * work is still cancelling, KEEP would swallow the fresh
     * request and the UI would claim a download that never runs,
     * so that one case REPLACEs the cancelling work.
     */
    private suspend fun enqueueChapterDownload(
        key: String,
        request: OneTimeWorkRequest
    ): Boolean {
        val ctx = appContext ?: return false
        val policy = if (cancellingKeys.remove(key)) {
            ExistingWorkPolicy.REPLACE
        } else {
            ExistingWorkPolicy.KEEP
        }
        withContext(Dispatchers.Main) {
            activeDownloads[key] = true
            if (key !in downloadProgress) downloadProgress[key] = -1f
            downloadError = null
        }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            key, policy, request
        )
        return true
    }

    /** Cancel a queued/running novel chapter download from the UI. */
    fun cancelNovelDownload(novelId: String, chapterNumber: Int) {
        cancelWorkKey(novelWorkKey(novelId, chapterNumber))
    }

    /** Cancel a queued/running comic chapter download from the UI. */
    fun cancelComicDownload(comicId: String, chapterPath: String) {
        cancelWorkKey(comicWorkKey(comicId, chapterPath))
    }

    /** True while [key]'s cancel is still in flight (see [cancellingKeys]). */
    internal fun isCancelling(key: String): Boolean = key in cancellingKeys

    /**
     * Cancel by work key: the one path every cancel affordance
     * (UI button, notification Batal) must take, because it marks
     * [cancellingKeys] before cancelling. WorkManager's own
     * createCancelPendingIntent bypassed the mark, so an immediate
     * re-download after a notification cancel was swallowed by
     * KEEP and the observer could resurrect the stale RUNNING
     * state (21 Dec 2026 re-check).
     */
    internal fun cancelWorkKey(
        key: String
    ): androidx.work.Operation? {
        val ctx = appContext ?: return null
        // Mark before cancelling: the observer may still deliver
        // a RUNNING snapshot, and an immediate re-download must
        // REPLACE instead of being kept-away (see enqueue).
        cancellingKeys += key
        val operation =
            WorkManager.getInstance(ctx).cancelUniqueWork(key)
        // Clear optimistically; the observer confirms on CANCELLED.
        // A worker mid-swap keeps its integrity guarantees: staging
        // is discarded, any previous good copy stays untouched.
        activeDownloads.remove(key)
        downloadProgress.remove(key)
        return operation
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
                    // Legacy English files without identity stay
                    // in the map for the separate offline path;
                    // catalog identity checks below keep them from
                    // being bound to a current chapter URL.
                    ?.toSet()
                    .orEmpty()
                if (nums.isNotEmpty()) foundNovels[nd.name] = nums
            }
        }
        val comicsDir = File(root, "comics")
        if (comicsDir.exists()) {
            recoverInterruptedComicSwaps(comicsDir) { comicId, chapterId ->
                // Dir names are safeKey(id)/safeKey(path); a long
                // path's work key is hashed and cannot be rebuilt
                // from the dir name, so any active key for this
                // comic conservatively counts (skipping recovery
                // is safe, touching a live download is not).
                activeDownloads.keys.any { key ->
                    key == "comic_${comicId}_$chapterId" ||
                        key.startsWith(
                            "comic_${comicId.take(48)}_"
                        ) && key.length == comicWorkKeyLength(comicId)
                }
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

    internal fun isEnglishNovelId(novelId: String): Boolean {
        val base = baseNovelId(novelId)
        return base.startsWith("nv_") || base.startsWith("lnt_") ||
            base.startsWith("lnai_")
    }

    fun isNovelChapterDownloaded(
        novelId: String,
        chapterNumber: Int,
        externalUrl: String? = null
    ): Boolean = synchronized(novelDownloadLock) {
        if (downloadedNovelChapters[safeKey(baseNovelId(novelId))]
                ?.contains(chapterNumber) != true
        ) return@synchronized false
        if (!isEnglishNovelId(novelId)) return true
        val identity = downloadedChapterIdentity(novelId, chapterNumber)
        if (externalUrl.isNullOrBlank()) {
            true // offline path, legacy copies included
        } else {
            identity == externalUrl &&
                downloadedChapterHashValid(novelId, chapterNumber)
        }
    }

    fun downloadedChapterIdentity(
        novelId: String,
        chapterNumber: Int
    ): String? {
        val root = downloadsRoot ?: return null
        val file = File(
            root,
            "novels/${safeKey(baseNovelId(novelId))}/ch_$chapterNumber.url"
        )
        return try {
            file.readText(Charsets.UTF_8).lineSequence().firstOrNull()
                ?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** Body still matches the hash bound in its sidecar (or the
     * sidecar predates hashes). Same validity decision as read. */
    // Verdict memo per chapter+binding so main-thread status
    // reloads do not re-read/re-hash bodies. Every in-app write
    // or delete of the chapter invalidates its entry.
    private val hashValidityCache = mutableMapOf<String, Boolean>()
    private val fingerprintCache = mutableMapOf<String, String>()

    private fun invalidateHashValidity(novelId: String, chapterNumber: Int) {
        synchronized(novelDownloadLock) {
            val prefix = "${safeKey(baseNovelId(novelId))}#$chapterNumber#"
            hashValidityCache.keys.removeAll { it.startsWith(prefix) }
            fingerprintCache.remove(
                "${safeKey(baseNovelId(novelId))}#$chapterNumber"
            )
        }
    }

    fun downloadedChapterHashValid(
        novelId: String,
        chapterNumber: Int
    ): Boolean = synchronized(novelDownloadLock) {
        val root = downloadsRoot ?: return@synchronized false
        val dir = File(root, "novels/${safeKey(baseNovelId(novelId))}")
        val boundHash = try {
            File(dir, "ch_$chapterNumber.url").readText(Charsets.UTF_8)
                .lineSequence().drop(1).firstOrNull()?.trim()
        } catch (_: Exception) {
            null
        }
        if (boundHash.isNullOrBlank()) return@synchronized true
        val cacheKey = "${safeKey(baseNovelId(novelId))}" +
            "#$chapterNumber#$boundHash"
        hashValidityCache[cacheKey]?.let { return@synchronized it }
        val body = try {
            File(dir, "ch_$chapterNumber.txt").readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return@synchronized false
        }
        val valid = boundHash == LiterateCache.sha256Hex(body)
        hashValidityCache[cacheKey] = valid
        valid
    }

    /** SHA-256 of the saved body, distinguishing URL-free
     * recovery copies that share a numbered slot over time. */
    fun downloadedChapterFingerprint(
        novelId: String,
        chapterNumber: Int
    ): String? = synchronized(novelDownloadLock) {
        val root = downloadsRoot ?: return@synchronized null
        val cacheKey = "${safeKey(baseNovelId(novelId))}#$chapterNumber"
        fingerprintCache[cacheKey]?.let { return@synchronized it }
        try {
            val body = File(
                root,
                "novels/${safeKey(baseNovelId(novelId))}/" +
                    "ch_$chapterNumber.txt"
            ).readText(Charsets.UTF_8)
            LiterateCache.sha256Hex(body).also {
                fingerprintCache[cacheKey] = it
            }
        } catch (_: Exception) {
            null
        }
    }

    data class RecoveryMeta(
        val identity: String?,
        val hashValid: Boolean,
        val fingerprint: String?
    )

    /** Identity, hash validity and fingerprint for every slot,
     * read under one lock as a consistent snapshot. */
    fun recoverySnapshot(
        novelId: String,
        chapters: Set<Int>
    ): Map<Int, RecoveryMeta> = synchronized(novelDownloadLock) {
        chapters.associateWith { number ->
            RecoveryMeta(
                identity = downloadedChapterIdentity(novelId, number),
                hashValid = downloadedChapterHashValid(novelId, number),
                fingerprint = downloadedChapterFingerprint(
                    novelId, number
                )
            )
        }
    }

    fun isNovelChapterDownloading(novelId: String, chapterNumber: Int): Boolean =
        activeDownloads[novelWorkKey(novelId, chapterNumber)] == true

    fun getDownloadedNovelChapterText(
        novelId: String,
        chapterNumber: Int,
        externalUrl: String? = null
    ): String? = synchronized(novelDownloadLock) {
        if (isEnglishNovelId(novelId) && !externalUrl.isNullOrBlank()) {
            // Catalog request: only an identity-bound copy for
            // exactly this source chapter may serve. Legacy
            // unidentified copies stay readable through the
            // offline path (no URL), never bound to a catalog URL.
            if (downloadedChapterIdentity(novelId, chapterNumber) !=
                externalUrl
            ) return@synchronized null
        }
        val root = downloadsRoot ?: return@synchronized null
        val file = File(
            root,
            "novels/${safeKey(baseNovelId(novelId))}/ch_$chapterNumber.txt"
        )
        if (!file.exists()) return@synchronized null
        try {
            val body = file.readText(Charsets.UTF_8)
                .takeIf { it.isNotBlank() } ?: return@synchronized null
            // Rollback guard: sidecar carries the body hash; an
            // older build replacing the body leaves a stale
            // binding whose hash no longer matches.
            val boundHash = File(
                root,
                "novels/${safeKey(baseNovelId(novelId))}/ch_$chapterNumber.url"
            ).let { sidecar ->
                try {
                    sidecar.readText(Charsets.UTF_8).lineSequence()
                        .drop(1).firstOrNull()?.trim()
                } catch (_: Exception) {
                    null
                }
            }
            if (isEnglishNovelId(novelId) &&
                !boundHash.isNullOrBlank() &&
                boundHash != LiterateCache.sha256Hex(body)
            ) {
                // Stale binding: catalog requests reject, offline
                // path (no URL) may still read the copy.
                if (!externalUrl.isNullOrBlank()) return@synchronized null
            }
            body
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
        return enqueueWithPayload(
            key,
            DownloadWorkPayload(
                kind = ChapterDownloadWorker.KIND_NOVEL,
                id = novelId,
                title = chapter.title,
                number = chapter.number,
                postId = chapter.postId,
                externalUrl = chapter.externalUrl,
                path = ""
            )
        )
    }

    /**
     * Persist the payload to a file, then enqueue work whose
     * input Data carries only kind + work key (both small and
     * bounded). A long title/path/URL in input Data used to
     * throw past WorkManager's 10 KB Data cap and crash.
     */
    private suspend fun enqueueWithPayload(
        key: String,
        payload: DownloadWorkPayload
    ): Boolean {
        val ctx = appContext ?: return false
        // Already queued (KEEP would discard this request): do
        // not write a payload file no worker will ever delete.
        // A cancelling key REPLACEs instead, so it still writes.
        if (key !in cancellingKeys) {
            val alreadyQueued = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(ctx)
                        .getWorkInfosForUniqueWork(key).get()
                        .any { !it.state.isFinished }
                }.getOrDefault(false)
            }
            if (alreadyQueued) {
                withContext(Dispatchers.Main) {
                    activeDownloads[key] = true
                    if (key !in downloadProgress) {
                        downloadProgress[key] = -1f
                    }
                }
                return true
            }
        }
        // Per-request payload file: a finishing worker deletes
        // only its own, never a re-enqueue's fresh payload.
        val payloadId = java.util.UUID.randomUUID().toString()
        val written = withContext(Dispatchers.IO) {
            DownloadWorkPayloadStore.write(ctx, payloadId, payload)
        }
        if (!written) {
            withContext(Dispatchers.Main) {
                downloadError =
                    "Download gagal dimulai: data chapter tidak bisa disimpan."
            }
            return false
        }
        return enqueueChapterDownload(
            key,
            chapterWorkRequest(
                key,
                workDataOf(
                    ChapterDownloadWorker.KEY_KIND to payload.kind,
                    ChapterDownloadWorker.KEY_WORK_KEY to key,
                    ChapterDownloadWorker.KEY_PAYLOAD_ID to payloadId
                ),
                payloadId = payloadId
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
    ): DownloadOutcome {
        val sId = safeKey(novelId)
        val key = novelWorkKey(novelId, chapter.number)
        withContext(Dispatchers.Main) { activeDownloads[key] = true }
        onProgress(0, 0)
        return try {
            val content = NovelRepository.loadChapterContent(novelId, chapter)
            if (content.isNullOrBlank()) {
                // No route to content at all (unknown novel, no
                // post/external source) cannot heal by retrying;
                // a known source returning blank is a fetch
                // failure and may.
                val noRoute = chapter.externalUrl.isNullOrBlank() &&
                    chapter.postId == null &&
                    !novelId.startsWith("sn_") &&
                    novelId.toIntOrNull() == null &&
                    NovelRepository.getNovelById(novelId) == null
                return if (noRoute) {
                    DownloadOutcome.PERMANENT_FAILURE
                } else {
                    DownloadOutcome.TRANSIENT_FAILURE
                }
            }
            // Cancelled while fetching: do not save/export.
            currentCoroutineContext().ensureActive()
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "novels/$sId").apply { mkdirs() }
                val out = File(dir, "ch_${chapter.number}.txt")
                val identity = File(dir, "ch_${chapter.number}.url")
                var identityFailed = false
                val written = synchronized(novelDownloadLock) {
                invalidateHashValidity(novelId, chapter.number)
                // Replacing text for a different source chapter:
                // invalidate the old binding first (verified), so
                // a failed text write can never certify the old
                // chapter as the new one. Same-URL replacement
                // keeps its binding and previous valid copy.
                val previousIdentity = try {
                    identity.readText(Charsets.UTF_8).lineSequence()
                        .firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
                if (isEnglishNovelId(novelId) && identity.exists() &&
                    previousIdentity != chapter.externalUrl &&
                    !identity.delete()
                ) {
                    // Binding is for another chapter, or empty/
                    // unreadable (previousIdentity null): remove
                    // it (verified) before writing, so new text is
                    // never certified under the old identity and a
                    // corrupt sidecar cannot block re-download
                    // forever. Same-URL replacement keeps binding.
                    return@withContext false
                }
                // Atomic staging+rename: a crash/full disk mid-write
                // must not leave a truncated chapter that the scan
                // later counts as downloaded, nor destroy the good
                // copy a re-download was replacing.
                if (!LiterateCache.writeTextAtomically(out, content)) {
                    return@withContext false
                }
                // Publish identity only after the text it binds.
                // It is an authorization prerequisite only for
                // English providers; other chapters must not fail
                // the worker/export over a sidecar they never use.
                if (!chapter.externalUrl.isNullOrBlank() &&
                    !LiterateCache.writeTextAtomically(
                        identity,
                        chapter.externalUrl + "\n" +
                            LiterateCache.sha256Hex(content)
                    ) && isEnglishNovelId(novelId)
                ) {
                    // Body is durable: still index/export below so
                    // it is discoverable offline; worker retry
                    // republishes identity. Not a success yet.
                    identityFailed = true
                }
                true
                }
                if (!written) return@withContext false
                val outcome =
                    exportToUserFolder("novels/$sId/ch_${chapter.number}.txt", out)
                if (outcome != ExportOutcome.SKIPPED) {
                    reportExport(if (outcome == ExportOutcome.FAILED) 1 else 0, 1)
                }
                !identityFailed
            }
            // Index even when identity publication failed: the
            // durable body must be discoverable for recovery.
            val bodyOnDisk = withContext(Dispatchers.IO) {
                val root = downloadsRoot
                root != null && File(
                    root, "novels/$sId/ch_${chapter.number}.txt"
                ).exists()
            }
            if (savedOk || bodyOnDisk) {
                withContext(Dispatchers.Main) {
                    val cur = downloadedNovelChapters[sId].orEmpty()
                    downloadedNovelChapters[sId] = cur + chapter.number
                }
            }
            if (savedOk) onProgress(1, 1)
            if (savedOk) {
                DownloadOutcome.SUCCESS
            } else {
                DownloadOutcome.TRANSIENT_FAILURE
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download
            // (the worker retries, then fails), not crash the
            // worker. The atomic write never touched a previous
            // good copy, so there is nothing to clean up and the
            // chapter stays marked downloaded if it already was.
            DownloadOutcome.TRANSIENT_FAILURE
        }
        // activeDownloads cleanup is owned by the WorkManager
        // observer on the terminal state: removing it here would
        // hide a download that is only waiting out its retry
        // backoff (ENQUEUED again) and block its cancel affordance.
    }

    /**
     * Rename downloaded chapter files from old positional
     * numbers to source numbers (23 Dec 2026 migration).
     * Identity sidecars move with the body. A target that
     * already exists is never overwritten and the old file is
     * kept: user data is not deleted to force a mapping.
     * Returns the old numbers actually renamed.
     */
    fun migrateNovelDownloads(
        novelId: String,
        mapping: Map<Int, Int>
    ): Set<Int> = synchronized(novelDownloadLock) {
        val root = downloadsRoot ?: return@synchronized emptySet()
        val dir = File(root, "novels/${safeKey(baseNovelId(novelId))}")
        if (!dir.isDirectory) return@synchronized emptySet()
        val renamed = HashSet<Int>()
        // Two-phase via temp names: mappings can chain
        // (old 29 -> new 57 while old 57 -> new 85).
        val staged = ArrayList<Pair<Int, Int>>()
        for ((old, new) in mapping) {
            if (old == new) continue
            val body = File(dir, "ch_$old.txt")
            val stagedBody = File(dir, "ch_mig_$old.txt")
            // Process death mid-migration leaves the staged
            // file behind: complete it on retry instead of
            // stranding the download.
            if (!body.exists() && stagedBody.exists()) {
                staged.add(old to new)
                continue
            }
            if (!body.exists()) continue
            if (File(dir, "ch_$new.txt").exists() &&
                mapping.values.count { it == new } == 1 &&
                new !in mapping.keys
            ) continue
            val tmpBody = stagedBody
            val tmpSide = File(dir, "ch_mig_$old.url")
            if (tmpBody.exists()) {
                // Both slots exist (re-download after staging):
                // identical copies drop the staged duplicate,
                // differing copies migrate the staged one and
                // keep the old slot file untouched.
                val same = runCatching {
                    LiterateCache.sha256Hex(
                        body.readText(Charsets.UTF_8)
                    ) == LiterateCache.sha256Hex(
                        tmpBody.readText(Charsets.UTF_8)
                    )
                }.getOrDefault(false)
                if (same) {
                    tmpBody.delete()
                    tmpSide.delete()
                } else {
                    staged.add(old to new)
                    continue
                }
            }
            if (body.renameTo(tmpBody)) {
                File(dir, "ch_$old.url").renameTo(tmpSide)
                staged.add(old to new)
            }
        }
        for ((old, new) in staged) {
            val tmpBody = File(dir, "ch_mig_$old.txt")
            val tmpSide = File(dir, "ch_mig_$old.url")
            val target = File(dir, "ch_$new.txt")
            if (!target.exists() && tmpBody.renameTo(target)) {
                tmpSide.renameTo(File(dir, "ch_$new.url"))
                renamed.add(old)
                invalidateHashValidity(novelId, old)
                invalidateHashValidity(novelId, new)
            } else {
                // Target appeared meanwhile: restore the old
                // slot rather than losing the copy.
                // Restore the old slot unless a re-download
                // already occupies it (rename overwrites on
                // Android).
                val oldBody = File(dir, "ch_$old.txt")
                if (!oldBody.exists()) {
                    tmpBody.renameTo(oldBody)
                    tmpSide.renameTo(File(dir, "ch_$old.url"))
                }
            }
        }
        if (renamed.isNotEmpty()) {
            val key = safeKey(baseNovelId(novelId))
            val cur = downloadedNovelChapters[key].orEmpty()
            downloadedNovelChapters[key] =
                (cur - renamed) + renamed.mapNotNull { mapping[it] }
        }
        renamed
    }

    fun deleteNovelChapterDownload(novelId: String, chapterNumber: Int) {
        val root = downloadsRoot ?: return
        // Same lock as the download writer publishing body and
        // identity, so a concurrent write cannot interleave.
        synchronized(novelDownloadLock) {
            // Same base ID as the readers: a legacy_offline__
            // alias deletes the underlying copy, not a ghost dir.
            invalidateHashValidity(novelId, chapterNumber)
            val sId = safeKey(baseNovelId(novelId))
            File(root, "novels/$sId/ch_$chapterNumber.txt").delete()
            File(root, "novels/$sId/ch_$chapterNumber.url").delete()
            val cur = downloadedNovelChapters[sId].orEmpty() - chapterNumber
            downloadedNovelChapters[sId] = cur
        }
    }

    private fun safeKey(id: String): String = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")

    /** Separate offline entry for legacy unidentified English
     * copies of a still-listed novel: selectable without binding
     * them to an unverified catalog URL. */
    internal fun baseNovelId(novelId: String): String =
        novelId.removePrefix("legacy_offline__")

    /**
     * Adult downloads are kept on disk across logout (they are
     * user data, re-downloading costs data) but access is locked
     * while the age gate is locked: not reported as downloaded,
     * pages not served, export retry skips them. Unlocking the
     * gate restores access without a re-download.
     */
    internal fun adultDownloadLocked(
        comicId: String,
        adultUnlocked: Boolean
    ): Boolean = AgeGate.isAdultItem(comicId) && !adultUnlocked

    fun isComicChapterDownloaded(comicId: String, chapterKey: String): Boolean =
        !adultDownloadLocked(comicId, AgeGate.isAdult()) &&
            downloadedComicChapters[safeKey(comicId)]
                ?.contains(safeKey(chapterKey)) == true

    fun isComicChapterDownloading(comicId: String, chapterKey: String): Boolean =
        activeDownloads[comicWorkKey(comicId, chapterKey)] == true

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
        if (adultDownloadLocked(comicId, AgeGate.isAdult())) return null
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
        return enqueueWithPayload(
            key,
            DownloadWorkPayload(
                kind = ChapterDownloadWorker.KIND_COMIC,
                id = comicId,
                title = chapter.title,
                number = chapter.number,
                postId = null,
                externalUrl = null,
                path = chapter.path
            )
        )
    }

    /**
     * The download itself, run by [ChapterDownloadWorker]. The
     * staging/swap/validation integrity rules are unchanged from
     * the pre-WorkManager implementation. [onProgress] receives
     * (pages done, pages total) after each validated page.
     */
    /**
     * Page-fetch failure class from ResilientHttp's last failure
     * note: 404/410 means the page is gone for good; everything
     * else (5xx, 403 hotlink/block, DNS, timeout) may heal.
     */
    internal fun classifyPageFailure(
        lastBytesFailure: String?
    ): DownloadOutcome =
        if (lastBytesFailure == "HTTP 404" ||
            lastBytesFailure == "HTTP 410" ||
            // Malformed/overlong page URL and legal takedown do
            // not heal by retrying the same request either.
            lastBytesFailure == "HTTP 400" ||
            lastBytesFailure == "HTTP 414" ||
            lastBytesFailure == "HTTP 451" ||
            // A page past the 10 MB cap will never fit it;
            // retrying re-downloads 10 MB per attempt for nothing.
            lastBytesFailure == "BODY_TOO_LARGE"
        ) {
            DownloadOutcome.PERMANENT_FAILURE
        } else {
            DownloadOutcome.TRANSIENT_FAILURE
        }

    /**
     * Make [stagingFile] a validated page without network when
     * possible: already-staged valid page from an earlier attempt
     * (resume), else the previous copy's page when [bound] to the
     * same page list. Returns true when staging holds the page.
     */
    internal fun stagePageFrom(
        stagingFile: File,
        previousFile: File,
        bound: Boolean
    ): Boolean {
        if (isValidImageFile(stagingFile)) return true
        if (!bound || !isValidImageFile(previousFile)) return false
        return runCatching {
            previousFile.copyTo(stagingFile, overwrite = true)
            isValidImageFile(stagingFile)
        }.getOrDefault(false)
    }

    /**
     * Page loop driver: runs [block] per page and stops after the
     * first page whose block reports a permanent failure. A
     * permanently gone page means the chapter can never complete,
     * so the remaining pages must not spend metered data on a
     * download already known to fail terminally (21 Dec 2026
     * re-check). Split out so the early exit is testable without
     * a network fetch seam.
     */
    internal inline fun forEachPageUntilPermanent(
        pageUrls: List<String>,
        block: (idx: Int, imgUrl: String) -> Boolean
    ) {
        for ((idx, imgUrl) in pageUrls.withIndex()) {
            if (block(idx, imgUrl)) break
        }
    }

    internal suspend fun runComicDownload(
        comicId: String,
        chapter: ComicChapter,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): DownloadOutcome {
        val cId = safeKey(comicId)
        val chId = safeKey(chapter.path)
        val dlKey = comicWorkKey(comicId, chapter.path)
        withContext(Dispatchers.Main) { activeDownloads[dlKey] = true }
        onProgress(0, 0)
        // No source route / locked adult source cannot heal by
        // retrying; fail permanently before spending data.
        val source = ComicSourceRegistry.forChapterPath(chapter.path)
        if ((AgeGate.isAdultItem(comicId) || source?.adultOnly == true) &&
            !AgeGate.isAdult()
        ) {
            return DownloadOutcome.PERMANENT_FAILURE
        }
        if (source == null && !chapter.path.startsWith("/")) {
            return DownloadOutcome.PERMANENT_FAILURE
        }
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) {
                return DownloadOutcome.TRANSIENT_FAILURE
            }
            val outcome = withContext(Dispatchers.IO) {
                val root = downloadsRoot
                    ?: return@withContext (DownloadOutcome.TRANSIENT_FAILURE)
                // The page loop below is blocking (sync HTTP per
                // page), so WorkManager cancellation cannot
                // interrupt it by itself: check between pages,
                // before the swap, and during export. Waste after
                // a cancel is bounded to the page in flight;
                // validated staging pages stay for resume.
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
                // Build in deterministic staging and swap only when
                // every page validated: a failed re-download never
                // destroys the previous good copy, a partial
                // chapter never gets a manifest (downloaded
                // marker), and validated pages survive the attempt
                // so a retry fetches only what is missing.
                val staging = File(parent, stagingDirName(chId))
                try {
                    val sourceJson = JSONArray(pageUrls).toString()
                    val stagingBound = runCatching {
                        File(staging, "source.json")
                            .readText(Charsets.UTF_8)
                    }.getOrNull() == sourceJson
                    if (staging.exists() && !stagingBound) {
                        // Bound to a different page list: its pages
                        // prove nothing about this one.
                        staging.deleteRecursively()
                    }
                    staging.mkdirs()
                    // Bind before the loop so an interrupted attempt
                    // is recognizable as resume staging.
                    if (!stagingBound &&
                        !LiterateCache.writeTextAtomically(
                            File(staging, "source.json"), sourceJson
                        )
                    ) {
                        return@withContext (DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    // Reuse pages from the previous copy only when
                    // they were bound to this exact page list and
                    // still validate as images.
                    val bound = runCatching {
                        File(dir, "source.json").readText(Charsets.UTF_8)
                    }.getOrNull() == sourceJson
                    val fileNames = JSONArray()
                    var complete = true
                    var sawPermanent = false
                    forEachPageUntilPermanent(pageUrls) { idx, imgUrl ->
                        jobContext.ensureActive()
                        val fname =
                            "page_${idx.toString().padStart(3, '0')}.jpg"
                        val outFile = File(staging, fname)
                        val reused = stagePageFrom(
                            outFile, File(dir, fname), bound
                        )
                        if (!reused) {
                            // DoH-capable fetch (ISP-blocked CDNs)
                            // with the same public-URL SSRF guard
                            // the reader image loader uses.
                            if (!ResilientHttp.isPublicHttpsUrl(imgUrl)) {
                                // A non-public page URL will never
                                // become fetchable.
                                sawPermanent = true
                                complete = false
                            } else {
                                val fetched =
                                    ResilientHttp.getBytesPublicResult(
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
                                val bytes = fetched.bytes
                                val ok = bytes != null &&
                                    isValidImageBytes(bytes) &&
                                    LiterateCache.writeFileAtomically(
                                        outFile, bytes
                                    )
                                if (!ok) {
                                    complete = false
                                    // Invalid bytes (block page) or
                                    // a failed write may heal; a
                                    // gone page (404/410) will not.
                                    if (bytes == null &&
                                        classifyPageFailure(
                                            fetched.failure
                                        ) ==
                                        DownloadOutcome.PERMANENT_FAILURE
                                    ) {
                                        sawPermanent = true
                                    }
                                    // else transient: retry may heal
                                }
                            }
                        }
                        if (isValidImageFile(outFile)) {
                            fileNames.put(fname)
                        } else {
                            complete = false
                        }
                        onProgress(idx + 1, pageUrls.size)
                        sawPermanent
                    }
                    if (!complete || fileNames.length() != pageUrls.size) {
                        // Staging keeps its validated pages. Any
                        // permanently gone page means the chapter
                        // can never complete: stop retrying even
                        // if another page also failed transiently.
                        return@withContext if (sawPermanent) {
                            DownloadOutcome.PERMANENT_FAILURE
                        } else {
                            DownloadOutcome.TRANSIENT_FAILURE
                        }
                    }
                    if (!LiterateCache.writeTextAtomically(
                            File(staging, "manifest.json"),
                            fileNames.toString()
                        )
                    ) {
                        return@withContext (DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    jobContext.ensureActive()
                    // Swap staging into place; keep the old copy
                    // until the new one is fully in position.
                    val trash =
                        File(parent, "$chId.old-${System.nanoTime()}")
                    val hadOld = dir.exists()
                    if (hadOld && !dir.renameTo(trash)) {
                        return@withContext (DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    if (!staging.renameTo(dir)) {
                        if (hadOld) trash.renameTo(dir)
                        return@withContext (DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    if (hadOld) trash.deleteRecursively()
                    var exportFailed = 0
                    var exportTotal = 0
                    for (i in 0 until fileNames.length()) {
                        jobContext.ensureActive()
                        val fname = fileNames.optString(i)
                        when (exportToUserFolder(
                            "comics/$cId/$chId/$fname",
                            File(dir, fname)
                        )) {
                            ExportOutcome.FAILED -> {
                                exportFailed++; exportTotal++
                            }
                            ExportOutcome.SUCCESS -> exportTotal++
                            ExportOutcome.SKIPPED -> Unit
                        }
                    }
                    if (exportTotal > 0) {
                        reportExport(exportFailed, exportTotal)
                    } else if (AgeGate.isAdultItem(comicId) &&
                        exportTreeUri() != null
                    ) {
                        // Not silent: the chapter is in the app
                        // only, by policy, not by a failed copy.
                        exportError = "Chapter dewasa hanya " +
                            "tersimpan di aplikasi, tidak disalin " +
                            "ke folder download, supaya tetap di " +
                            "dalam gerbang usia."
                    }
                    DownloadOutcome.SUCCESS
                } finally {
                    cancelHandle.dispose()
                    // Staging is deliberately kept: validated pages
                    // are the resume cache for the next attempt.
                    // After a successful swap it no longer exists.
                }
            }
            withContext(Dispatchers.Main) {
                if (outcome == DownloadOutcome.SUCCESS) {
                    val cur = downloadedComicChapters[cId].orEmpty()
                    downloadedComicChapters[cId] = cur + chId
                }
                // On failure the previous copy (if any) is untouched,
                // so its downloaded marker stays truthful.
            }
            outcome
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. surface as a failed download, not a
            // crash; staging kept its validated pages and any
            // previous good copy is intact.
            DownloadOutcome.TRANSIENT_FAILURE
        }
        // activeDownloads cleanup: observer-owned, as in
        // runNovelDownload (retry backoff must stay visible).
    }

}
