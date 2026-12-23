package com.literate.novel.data

import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.data.source.ComicSourceRegistry
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * Comic chapter downloads (lookup, queue, page fetch/staging/swap),
 * extracted from DownloadManager (1,189 LOC god object, review
 * 23 Dec 2026). A plain class, not a new singleton: DownloadManager
 * owns the one instance and delegates, so every existing call site,
 * work key, on-disk layout, and the adult age-gate lock stay
 * identical. Shared state (downloaded/active maps, exporter, work
 * queue) is passed in, never duplicated.
 */
internal class ComicDownloadStore(
    private val downloadsRootProvider: () -> File?,
    private val downloadedComicChapters: SnapshotStateMap<String, Set<String>>,
    private val activeDownloads: SnapshotStateMap<String, Boolean>,
    private val exporter: DownloadExporter,
    private val safeKey: (String) -> String,
    private val comicWorkKey: (String, String) -> String,
    private val enqueueWithPayload:
        suspend (String, DownloadWorkPayload) -> Boolean
) {
    private val downloadsRoot: File?
        get() = downloadsRootProvider()
    private val chapterFiles = DownloadChapterFiles()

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

    internal fun isValidImageBytes(bytes: ByteArray): Boolean =
        chapterFiles.isValidImageBytes(bytes)

    internal fun isValidImageFile(file: File): Boolean =
        chapterFiles.isValidImageFile(file)

    internal fun manifestPageNames(dir: File): List<String>? =
        chapterFiles.manifestPageNames(dir)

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
    ): DownloadManager.DownloadOutcome =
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
            DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        } else {
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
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
    ): DownloadManager.DownloadOutcome {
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
            return DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        }
        if (source == null && !chapter.path.startsWith("/")) {
            return DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        }
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) {
                return DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
            }
            val outcome = withContext(Dispatchers.IO) {
                val root = downloadsRoot
                    ?: return@withContext (DownloadManager.DownloadOutcome.TRANSIENT_FAILURE)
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
                val staging = File(parent, chapterFiles.stagingDirName(chId))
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
                        return@withContext (DownloadManager.DownloadOutcome.TRANSIENT_FAILURE)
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
                                        DownloadManager.DownloadOutcome.PERMANENT_FAILURE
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
                            DownloadManager.DownloadOutcome.PERMANENT_FAILURE
                        } else {
                            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
                        }
                    }
                    if (!LiterateCache.writeTextAtomically(
                            File(staging, "manifest.json"),
                            fileNames.toString()
                        )
                    ) {
                        return@withContext (DownloadManager.DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    jobContext.ensureActive()
                    // Swap staging into place; keep the old copy
                    // until the new one is fully in position.
                    val trash =
                        File(parent, "$chId.old-${System.nanoTime()}")
                    val hadOld = dir.exists()
                    if (hadOld && !dir.renameTo(trash)) {
                        return@withContext (DownloadManager.DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    if (!staging.renameTo(dir)) {
                        if (hadOld) trash.renameTo(dir)
                        return@withContext (DownloadManager.DownloadOutcome.TRANSIENT_FAILURE)
                    }
                    if (hadOld) trash.deleteRecursively()
                    var exportFailed = 0
                    var exportTotal = 0
                    for (i in 0 until fileNames.length()) {
                        jobContext.ensureActive()
                        val fname = fileNames.optString(i)
                        when (exporter.exportToUserFolder(
                            "comics/$cId/$chId/$fname",
                            File(dir, fname)
                        )) {
                            DownloadExporter.ExportOutcome.FAILED -> {
                                exportFailed++; exportTotal++
                            }
                            DownloadExporter.ExportOutcome.SUCCESS -> exportTotal++
                            DownloadExporter.ExportOutcome.SKIPPED -> Unit
                        }
                    }
                    if (exportTotal > 0) {
                        exporter.reportExport(exportFailed, exportTotal)
                    } else if (AgeGate.isAdultItem(comicId) &&
                        exporter.exportTreeUri() != null
                    ) {
                        // Not silent: the chapter is in the app
                        // only, by policy, not by a failed copy.
                        exporter.reportExportError(
                            "Chapter dewasa hanya " +
                                "tersimpan di aplikasi, tidak disalin " +
                                "ke folder download, supaya tetap di " +
                                "dalam gerbang usia."
                        )
                    }
                    DownloadManager.DownloadOutcome.SUCCESS
                } finally {
                    cancelHandle.dispose()
                    // Staging is deliberately kept: validated pages
                    // are the resume cache for the next attempt.
                    // After a successful swap it no longer exists.
                }
            }
            withContext(Dispatchers.Main) {
                if (outcome == DownloadManager.DownloadOutcome.SUCCESS) {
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
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
        }
        // activeDownloads cleanup: observer-owned, as in
        // runNovelDownload (retry backoff must stay visible).
    }
}
