package com.literate.novel.data

import android.content.Context
import android.net.Uri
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import com.literate.novel.core.AppLog

object DownloadManager {
    private val chapterFiles = DownloadChapterFiles()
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
    internal val WORK_TAG: String
        get() = DownloadWorkScheduler.WORK_TAG

    internal val PAYLOAD_TAG_PREFIX: String
        get() = DownloadWorkScheduler.PAYLOAD_TAG_PREFIX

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

    private val dmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null

    // SAF export to the user-picked folder, extracted from this
    // god object (review 23 Dec 2026); delegation keeps every
    // existing call site identical.
    private val exporter = DownloadExporter(
        contextProvider = { appContext },
        downloadsRootProvider = { downloadsRoot }
    )

    val exportError: String?
        get() = exporter.exportError

    val isRetryingExport: Boolean
        get() = exporter.isRetryingExport

    fun exportTreeUri(): Uri? = exporter.exportTreeUri()

    fun setExportTree(uri: Uri): Boolean = exporter.setExportTree(uri)

    suspend fun retryExports(): Boolean = exporter.retryExports()

    internal fun adultExportBlocked(relativePath: String): Boolean =
        exporter.adultExportBlocked(relativePath)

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
        workScheduler.observe(context.applicationContext)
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

    // WorkManager queue (enqueue/cancel/observer), extracted to
    // DownloadWorkScheduler; delegation keeps call sites identical.
    private val workScheduler = DownloadWorkScheduler(
        contextProvider = { appContext },
        scope = dmScope,
        cancellingKeys = cancellingKeys,
        activeDownloads = activeDownloads,
        downloadProgress = downloadProgress,
        setDownloadError = { downloadError = it },
        onDownloadSucceeded = {
            dmScope.launch { scanExistingDownloads() }
        }
    )

    internal fun reduceWorkSnapshots(
        snapshots: List<DownloadWorkScheduler.WorkSnapshot>,
        cancelling: Set<String>
    ): DownloadWorkScheduler.WorkReduction =
        workScheduler.reduceWorkSnapshots(snapshots, cancelling)

    internal fun chapterWorkRequest(
        key: String,
        input: androidx.work.Data,
        payloadId: String? = null
    ): OneTimeWorkRequest =
        workScheduler.chapterWorkRequest(key, input, payloadId)

    private suspend fun enqueueChapterDownload(
        key: String,
        request: OneTimeWorkRequest
    ): Boolean = workScheduler.enqueue(key, request)

    /** Cancel a queued/running novel chapter download from the UI. */
    fun cancelNovelDownload(novelId: String, chapterNumber: Int) {
        cancelWorkKey(novelWorkKey(novelId, chapterNumber))
    }

    /** Cancel a queued/running comic chapter download from the UI. */
    fun cancelComicDownload(comicId: String, chapterPath: String) {
        cancelWorkKey(comicWorkKey(comicId, chapterPath))
    }

    /** True while [key]'s cancel is still in flight. */
    internal fun isCancelling(key: String): Boolean =
        workScheduler.isCancelling(key)

    internal fun cancelWorkKey(
        key: String
    ): androidx.work.Operation? = workScheduler.cancelWorkKey(key)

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

    // Staging/swap recovery and page validation live in
    // DownloadChapterFiles; delegation keeps call sites identical.
    internal fun isTempChapterDirName(name: String): Boolean =
        chapterFiles.isTempChapterDirName(name)

    internal fun stagingDirName(chapterId: String): String =
        chapterFiles.stagingDirName(chapterId)

    internal fun isResumeStaging(dir: File): Boolean =
        chapterFiles.isResumeStaging(dir)

    internal fun recoverInterruptedComicSwaps(
        comicsDir: File,
        isActive: (comicId: String, chapterId: String) -> Boolean =
            { _, _ -> false }
    ) = chapterFiles.recoverInterruptedComicSwaps(comicsDir, isActive)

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
        } catch (e: Exception) {
            AppLog.swallowed("DownloadManager", e)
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
        } catch (e: Exception) {
            AppLog.swallowed("DownloadManager", e)
            null
        }
        if (boundHash.isNullOrBlank()) return@synchronized true
        val cacheKey = "${safeKey(baseNovelId(novelId))}" +
            "#$chapterNumber#$boundHash"
        hashValidityCache[cacheKey]?.let { return@synchronized it }
        val body = try {
            File(dir, "ch_$chapterNumber.txt").readText(Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.swallowed("DownloadManager", e)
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
        } catch (e: Exception) {
            AppLog.swallowed("DownloadManager", e)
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

    /**
     * Translation provenance of a downloaded chapter: "vox"
     * (VoxNexus), "original" (saved untranslated), or null for
     * legacy downloads whose engine was never recorded (they
     * may hold a removed fallback engine's translation).
     */
    fun getDownloadedChapterEngine(
        novelId: String,
        chapterNumber: Int
    ): String? = synchronized(novelDownloadLock) {
        val root = downloadsRoot ?: return@synchronized null
        val dir = File(
            root, "novels/${safeKey(baseNovelId(novelId))}"
        )
        try {
            // Marker is hash-bound to the body it labels
            // ("vox\n<sha256>"): a stale marker left over a
            // replaced body, or a plain unbound marker, reads
            // as unknown provenance, never as a translation.
            val lines = File(dir, "ch_$chapterNumber.engine")
                .readText(Charsets.UTF_8).lines()
                .map { it.trim() }
            val engine = lines.firstOrNull()
                ?.takeIf { it == "vox" || it == "original" }
                ?: return@synchronized null
            val boundHash = lines.getOrNull(1)
                ?.takeIf { it.isNotBlank() }
                ?: return@synchronized null
            val body = File(dir, "ch_$chapterNumber.txt")
                .readText(Charsets.UTF_8)
            engine.takeIf {
                LiterateCache.sha256Hex(body) == boundHash
            }
        } catch (e: Exception) {
            null
        }
    }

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
                } catch (e: Exception) {
                    AppLog.swallowed("DownloadManager", e)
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
        } catch (e: Exception) {
            AppLog.swallowed("DownloadManager", e)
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
            val loaded = NovelRepository.loadChapterContent(novelId, chapter)
            val content = loaded.text
            if (loaded.translationFailed && !content.isNullOrBlank()) {
                // Auto-translate is on but VoxNexus could not
                // translate (model missing/failed, or a legacy
                // download of unknown provenance): never store
                // the original as a finished translation. The
                // worker retry succeeds once the model exists.
                withContext(Dispatchers.Main) {
                    downloadError = loaded.notice
                        ?: "Terjemahan VoxNexus belum tersedia."
                }
                return DownloadOutcome.TRANSIENT_FAILURE
            }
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
                } catch (e: Exception) {
                    AppLog.swallowed("DownloadManager", e)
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
                // Drop the old provenance marker before the new
                // body lands: a crash or marker-write failure
                // then leaves provenance unknown (honest), never
                // a stale label over a different body.
                val engineFile =
                    File(dir, "ch_${chapter.number}.engine")
                if (engineFile.exists() && !engineFile.delete()) {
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
                // Provenance marker beside the body, so a later
                // open knows whether this is a VoxNexus
                // translation or the saved original.
                val engineValue = when (loaded.provenance) {
                    ChapterProvenance.VOX -> "vox"
                    ChapterProvenance.ORIGINAL -> "original"
                    ChapterProvenance.UNKNOWN -> null
                }
                if (engineValue != null) {
                    if (!LiterateCache.writeTextAtomically(
                            engineFile,
                            engineValue + "\n" +
                                LiterateCache.sha256Hex(content)
                        )
                    ) {
                        // Stale/missing marker would mislabel
                        // the new body; retry republishes it,
                        // same as the identity sidecar.
                        identityFailed = true
                    }
                } else if (engineFile.exists() &&
                    !engineFile.delete()
                ) {
                    identityFailed = true
                }
                true
                }
                if (!written) return@withContext false
                val outcome =
                    exporter.exportToUserFolder("novels/$sId/ch_${chapter.number}.txt", out)
                if (outcome != DownloadExporter.ExportOutcome.SKIPPED) {
                    exporter.reportExport(if (outcome == DownloadExporter.ExportOutcome.FAILED) 1 else 0, 1)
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
                    File(dir, "ch_mig_$old.engine").delete()
                } else {
                    staged.add(old to new)
                    continue
                }
            }
            if (body.renameTo(tmpBody)) {
                File(dir, "ch_$old.url").renameTo(tmpSide)
                File(dir, "ch_$old.engine")
                    .renameTo(File(dir, "ch_mig_$old.engine"))
                staged.add(old to new)
            }
        }
        for ((old, new) in staged) {
            val tmpBody = File(dir, "ch_mig_$old.txt")
            val tmpSide = File(dir, "ch_mig_$old.url")
            val target = File(dir, "ch_$new.txt")
            if (!target.exists() && tmpBody.renameTo(target)) {
                tmpSide.renameTo(File(dir, "ch_$new.url"))
                File(dir, "ch_mig_$old.engine")
                    .renameTo(File(dir, "ch_$new.engine"))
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
                    File(dir, "ch_mig_$old.engine")
                        .renameTo(File(dir, "ch_$old.engine"))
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
            File(root, "novels/$sId/ch_$chapterNumber.engine")
                .delete()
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

    // Comic downloads, extracted to ComicDownloadStore (plain
    // class, not a singleton); delegation keeps call sites and
    // the adult age-gate lock identical.
    private val comicStore = ComicDownloadStore(
        downloadsRootProvider = { downloadsRoot },
        downloadedComicChapters = downloadedComicChapters,
        activeDownloads = activeDownloads,
        exporter = exporter,
        safeKey = { safeKey(it) },
        comicWorkKey = { id, path -> comicWorkKey(id, path) },
        enqueueWithPayload = { key, payload ->
            enqueueWithPayload(key, payload)
        }
    )

    internal fun adultDownloadLocked(
        comicId: String,
        adultUnlocked: Boolean
    ): Boolean = comicStore.adultDownloadLocked(comicId, adultUnlocked)

    fun isComicChapterDownloaded(comicId: String, chapterKey: String): Boolean =
        comicStore.isComicChapterDownloaded(comicId, chapterKey)

    fun isComicChapterDownloading(comicId: String, chapterKey: String): Boolean =
        comicStore.isComicChapterDownloading(comicId, chapterKey)

    internal fun isValidImageBytes(bytes: ByteArray): Boolean =
        comicStore.isValidImageBytes(bytes)

    internal fun isValidImageFile(file: File): Boolean =
        comicStore.isValidImageFile(file)

    internal fun manifestPageNames(dir: File): List<String>? =
        comicStore.manifestPageNames(dir)

    fun getDownloadedComicPages(comicId: String, chapterKey: String): List<String>? =
        comicStore.getDownloadedComicPages(comicId, chapterKey)

    suspend fun downloadComicChapter(comicId: String, chapter: ComicChapter): Boolean =
        comicStore.downloadComicChapter(comicId, chapter)

    internal fun classifyPageFailure(
        lastBytesFailure: String?
    ): DownloadOutcome = comicStore.classifyPageFailure(lastBytesFailure)

    internal fun stagePageFrom(
        stagingFile: File,
        previousFile: File,
        bound: Boolean
    ): Boolean = comicStore.stagePageFrom(stagingFile, previousFile, bound)

    internal fun forEachPageUntilPermanent(
        pageUrls: List<String>,
        block: (idx: Int, imgUrl: String) -> Boolean
    ) = comicStore.forEachPageUntilPermanent(pageUrls, block)

    internal suspend fun runComicDownload(
        comicId: String,
        chapter: ComicChapter,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): DownloadOutcome =
        comicStore.runComicDownload(comicId, chapter, onProgress)

}
