package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the WorkManager chapter download queue:
 * unique enqueue (no duplicate chapter), cancel, retry budget,
 * progress data, and the request spec (network constraint,
 * exponential backoff, expedited). Robolectric + work-testing:
 * the queue itself is the real WorkManager test instance.
 */
@RunWith(RobolectricTestRunner::class)
class DownloadWorkerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        // DownloadManager hops to Dispatchers.Main to mutate the
        // snapshot maps; under Robolectric's paused main looper a
        // runBlocking test on the main thread would deadlock
        // waiting for a Main dispatch that can never run. An
        // unconfined Main executes those hops inline instead.
        Dispatchers.setMain(Dispatchers.Unconfined)
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        DownloadManager.init(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun infosFor(key: String): List<WorkInfo> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(key).get()

    @Test
    fun `enqueue same chapter twice keeps one work`() = runBlocking {
        val chapter = ChapterItem(7, "Chapter 7")
        assertTrue(
            DownloadManager.downloadNovelChapter("novel-uniq", chapter)
        )
        assertTrue(
            DownloadManager.downloadNovelChapter("novel-uniq", chapter)
        )
        val key = DownloadManager.novelWorkKey("novel-uniq", 7)
        val infos = infosFor(key)
        assertEquals(1, infos.size)
        assertTrue(
            infos[0].state == WorkInfo.State.ENQUEUED ||
                infos[0].state == WorkInfo.State.RUNNING
        )
        assertTrue(DownloadManager.activeDownloads[key] == true)
    }

    @Test
    fun `cancel from UI cancels the unique work`() = runBlocking {
        val chapter = ComicChapter(3, "Chapter 3", "/ch-3")
        assertTrue(
            DownloadManager.downloadComicChapter("comic-cancel", chapter)
        )
        val key = DownloadManager.comicWorkKey("comic-cancel", "/ch-3")
        assertEquals(1, infosFor(key).size)

        DownloadManager.cancelComicDownload("comic-cancel", "/ch-3")

        // cancelUniqueWork is async; poll briefly for the terminal
        // state instead of sleeping a fixed interval.
        val deadline = System.currentTimeMillis() + 5_000
        var state = infosFor(key).firstOrNull()?.state
        while (state != WorkInfo.State.CANCELLED &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(50)
            state = infosFor(key).firstOrNull()?.state
        }
        assertEquals(WorkInfo.State.CANCELLED, state)
        assertFalse(DownloadManager.activeDownloads[key] == true)
    }

    @Test
    fun `request spec network backoff expedited tags`() {
        val key = DownloadManager.comicWorkKey("comic-spec", "/ch-1")
        val request = DownloadManager.chapterWorkRequest(
            key,
            workDataOf(
                ChapterDownloadWorker.KEY_KIND to
                    ChapterDownloadWorker.KIND_COMIC
            )
        )
        assertEquals(
            NetworkType.CONNECTED,
            request.workSpec.constraints.requiredNetworkType
        )
        assertEquals(
            BackoffPolicy.EXPONENTIAL, request.workSpec.backoffPolicy
        )
        assertTrue(request.workSpec.backoffDelayDuration >= 30_000)
        assertTrue(request.workSpec.expedited)
        assertTrue(DownloadManager.WORK_TAG in request.tags)
        assertTrue(key in request.tags)
    }

    @Test
    fun `retry budget is three attempts total`() {
        assertTrue(ChapterDownloadWorker.shouldRetry(0))
        assertTrue(ChapterDownloadWorker.shouldRetry(1))
        assertFalse(ChapterDownloadWorker.shouldRetry(2))
        assertFalse(ChapterDownloadWorker.shouldRetry(3))
    }

    @Test
    fun `worker fails permanent download without retry`() {
        // Unknown novel with no postId/externalUrl has no route to
        // content: permanent, so even the first attempt fails
        // terminally (with an error message) instead of retrying
        // a chapter that can never arrive.
        val input = workDataOf(
            ChapterDownloadWorker.KEY_KIND to
                ChapterDownloadWorker.KIND_NOVEL,
            ChapterDownloadWorker.KEY_ID to "novel-unknown-xyz",
            ChapterDownloadWorker.KEY_TITLE to "Chapter 1",
            ChapterDownloadWorker.KEY_NUMBER to 1,
            ChapterDownloadWorker.KEY_POST_ID to -1,
            ChapterDownloadWorker.KEY_EXTERNAL_URL to ""
        )
        val first = TestListenableWorkerBuilder<ChapterDownloadWorker>(
            context
        ).setInputData(input).setRunAttemptCount(0).build()
        val result = first.startWork().get()
        assertTrue(result is ListenableWorker.Result.Failure)
        val error = (result as ListenableWorker.Result.Failure)
            .outputData.getString(ChapterDownloadWorker.KEY_ERROR)
        assertTrue(!error.isNullOrBlank())
    }

    @Test
    fun `only transient failures retry within budget`() {
        val transient =
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
        val permanent =
            DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        assertTrue(ChapterDownloadWorker.shouldRetry(transient, 0))
        assertTrue(ChapterDownloadWorker.shouldRetry(transient, 1))
        assertFalse(ChapterDownloadWorker.shouldRetry(transient, 2))
        assertFalse(ChapterDownloadWorker.shouldRetry(permanent, 0))
        assertFalse(
            ChapterDownloadWorker.shouldRetry(
                DownloadManager.DownloadOutcome.SUCCESS, 0
            )
        )
        assertTrue(
            ChapterDownloadWorker.failureMessage(permanent, "Ch 1")
                .contains("tidak dicoba ulang")
        )
        assertTrue(
            ChapterDownloadWorker.failureMessage(transient, "Ch 1")
                .contains("Cek koneksi")
        )
    }

    @Test
    fun `setForeground failure falls back instead of failing`() =
        runBlocking {
            assertTrue(
                ChapterDownloadWorker.trySetForeground { }
            )
            assertFalse(
                ChapterDownloadWorker.trySetForeground {
                    throw IllegalStateException(
                        "ForegroundServiceStartNotAllowed"
                    )
                }
            )
        }

    @Test
    fun `page failure classification permanent only for gone pages`() {
        val permanent =
            DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        val transient =
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
        assertEquals(permanent, DownloadManager.classifyPageFailure("HTTP 404"))
        assertEquals(permanent, DownloadManager.classifyPageFailure("HTTP 410"))
        assertEquals(transient, DownloadManager.classifyPageFailure("HTTP 500"))
        assertEquals(transient, DownloadManager.classifyPageFailure("HTTP 403"))
        // Malformed/overlong URL and legal takedown never heal.
        assertEquals(permanent, DownloadManager.classifyPageFailure("HTTP 400"))
        assertEquals(permanent, DownloadManager.classifyPageFailure("HTTP 414"))
        assertEquals(permanent, DownloadManager.classifyPageFailure("HTTP 451"))
        assertEquals(transient, DownloadManager.classifyPageFailure("HTTP 429"))
        assertEquals(transient, DownloadManager.classifyPageFailure(null))
        // Over-cap page never fits: permanent, no 10 MB re-downloads.
        assertEquals(
            permanent,
            DownloadManager.classifyPageFailure("BODY_TOO_LARGE")
        )
    }

    @Test
    fun `observer reducer keeps key active beside old terminal work`() {
        val key = "comic_x_ch1"
        val old = java.util.UUID.randomUUID()
        val fresh = java.util.UUID.randomUUID()
        // Cancel -> re-download: old CANCELLED beside fresh
        // RUNNING must not erase the running download.
        val reduction = DownloadManager.reduceWorkSnapshots(
            listOf(
                DownloadWorkScheduler.WorkSnapshot(
                    key, old, WorkInfo.State.CANCELLED
                ),
                DownloadWorkScheduler.WorkSnapshot(
                    key, fresh, WorkInfo.State.RUNNING,
                    done = 3, total = 10
                )
            ),
            cancelling = emptySet()
        )
        assertEquals(0.3f, reduction.active[key]!!, 0.001f)
        assertTrue(reduction.terminalKeys.isEmpty())
        assertTrue(reduction.failed.isEmpty())

        // Stale RUNNING after cancel must not resurrect.
        val cancelling = DownloadManager.reduceWorkSnapshots(
            listOf(
                DownloadWorkScheduler.WorkSnapshot(
                    key, fresh, WorkInfo.State.RUNNING,
                    done = 3, total = 10
                )
            ),
            cancelling = setOf(key)
        )
        assertTrue(cancelling.active.isEmpty())
        assertTrue(cancelling.terminalKeys.isEmpty())

        // All terminal: failure surfaces once with its message.
        val failed = DownloadManager.reduceWorkSnapshots(
            listOf(
                DownloadWorkScheduler.WorkSnapshot(
                    key, old, WorkInfo.State.FAILED,
                    error = "Download gagal"
                )
            ),
            cancelling = setOf(key)
        )
        assertEquals(setOf(key), failed.terminalKeys)
        assertEquals("Download gagal", failed.failed.single().error)
    }

    @Test
    fun `cancel then immediate redownload is not swallowed by KEEP`() =
        runBlocking {
            val chapter = ComicChapter(3, "Chapter 3", "/ch-race")
            assertTrue(
                DownloadManager.downloadComicChapter(
                    "comic-race", chapter
                )
            )
            val key = DownloadManager.comicWorkKey(
                "comic-race", "/ch-race"
            )
            DownloadManager.cancelComicDownload("comic-race", "/ch-race")
            // Immediate re-download while cancel is in flight.
            assertTrue(
                DownloadManager.downloadComicChapter(
                    "comic-race", chapter
                )
            )
            val deadline = System.currentTimeMillis() + 5_000
            var live = false
            while (!live && System.currentTimeMillis() < deadline) {
                live = infosFor(key).any {
                    it.state == WorkInfo.State.ENQUEUED ||
                        it.state == WorkInfo.State.RUNNING ||
                        it.state == WorkInfo.State.BLOCKED
                }
                if (!live) Thread.sleep(50)
            }
            assertTrue("re-download must stay queued", live)
            assertTrue(DownloadManager.activeDownloads[key] == true)
            DownloadManager.cancelComicDownload("comic-race", "/ch-race")
        }

    @Test
    fun `notification id is stable per work and distinct across work`() {
        val a = java.util.UUID.fromString(
            "123e4567-e89b-12d3-a456-426614174000"
        )
        val b = java.util.UUID.fromString(
            "123e4567-e89b-12d3-a456-426614174001"
        )
        assertEquals(
            ChapterDownloadWorker.notificationIdFor(a),
            ChapterDownloadWorker.notificationIdFor(a)
        )
        assertTrue(
            ChapterDownloadWorker.notificationIdFor(a) !=
                ChapterDownloadWorker.notificationIdFor(b)
        )
        assertTrue(ChapterDownloadWorker.notificationIdFor(a) > 0)
    }

    @Test
    fun `notification ids do not collide on 16-bit hash prefix`() {
        // These UUIDs share the low 16 bits of hashCode: the old
        // 16-bit mask gave them the same notification id.
        val a = java.util.UUID(0L, 1L)
        val b = java.util.UUID(0L, 1L + 65536L)
        assertEquals(
            a.hashCode() and 0xFFFF, b.hashCode() and 0xFFFF
        )
        assertTrue(
            ChapterDownloadWorker.notificationIdFor(a) !=
                ChapterDownloadWorker.notificationIdFor(b)
        )
        assertTrue(
            ChapterDownloadWorker.failureNotificationIdFor(a) !=
                ChapterDownloadWorker.notificationIdFor(a)
        )
        assertTrue(ChapterDownloadWorker.notificationIdFor(a) > 1004)
    }

    @Test
    fun `huge title and path enqueue via payload file, input stays small`() =
        runBlocking {
            val hugeTitle = "T".repeat(20_000)
            val hugePath = "/" + "p".repeat(20_000)
            val chapter = ComicChapter(1, hugeTitle, hugePath)
            // Used to throw past WorkManager's 10 KB Data cap.
            assertTrue(
                DownloadManager.downloadComicChapter("comic-huge", chapter)
            )
            val key = DownloadManager.comicWorkKey("comic-huge", hugePath)
            assertTrue(key.length <= 180)
            // Downloading check must use the same hashed key.
            assertTrue(
                DownloadManager.isComicChapterDownloading(
                    "comic-huge", hugePath
                )
            )
            val payloadDir = java.io.File(
                context.filesDir, "download_work_payloads"
            )
            val payload = payloadDir.listFiles()
                ?.mapNotNull {
                    DownloadWorkPayloadStore.read(
                        context, it.name.removeSuffix(".json")
                    )
                }
                ?.firstOrNull { it.id == "comic-huge" }
            assertEquals(hugeTitle, payload?.title)
            assertEquals(hugePath, payload?.path)
            val input = workDataOf(
                ChapterDownloadWorker.KEY_KIND to
                    ChapterDownloadWorker.KIND_COMIC,
                ChapterDownloadWorker.KEY_WORK_KEY to key
            )
            assertTrue(input.toByteArray().size < 10_240)
            // Duplicate enqueue (KEEP) writes no second payload.
            val filesBefore = payloadDir.listFiles()?.size ?: 0
            assertTrue(
                DownloadManager.downloadComicChapter("comic-huge", chapter)
            )
            assertEquals(filesBefore, payloadDir.listFiles()?.size ?: 0)
            DownloadManager.cancelComicDownload("comic-huge", hugePath)
        }

    @Test
    fun `worker reads payload file and deletes it on terminal failure`() {
        val key = DownloadManager.novelWorkKey("novel-payload-xyz", 1)
        val payloadId = java.util.UUID.randomUUID().toString()
        assertTrue(
            DownloadWorkPayloadStore.write(
                context, payloadId,
                DownloadWorkPayload(
                    kind = ChapterDownloadWorker.KIND_NOVEL,
                    id = "novel-payload-xyz",
                    title = "Chapter 1",
                    number = 1,
                    postId = null,
                    externalUrl = null,
                    path = ""
                )
            )
        )
        val input = workDataOf(
            ChapterDownloadWorker.KEY_KIND to
                ChapterDownloadWorker.KIND_NOVEL,
            ChapterDownloadWorker.KEY_WORK_KEY to key,
            ChapterDownloadWorker.KEY_PAYLOAD_ID to payloadId
        )
        val worker = TestListenableWorkerBuilder<ChapterDownloadWorker>(
            context
        ).setInputData(input).setRunAttemptCount(0).build()
        val result = worker.startWork().get()
        assertTrue(result is ListenableWorker.Result.Failure)
        assertEquals(null, DownloadWorkPayloadStore.read(context, payloadId))
    }

    @Test
    fun `prune keeps payloads unfinished work still needs`() {
        val keepId = java.util.UUID.randomUUID().toString()
        val dropId = java.util.UUID.randomUUID().toString()
        val payload = DownloadWorkPayload(
            kind = ChapterDownloadWorker.KIND_NOVEL, id = "n1",
            title = "Ch", number = 1, postId = null,
            externalUrl = null, path = ""
        )
        assertTrue(DownloadWorkPayloadStore.write(context, keepId, payload))
        assertTrue(DownloadWorkPayloadStore.write(context, dropId, payload))
        val dir = java.io.File(context.filesDir, "download_work_payloads")
        val old = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000
        java.io.File(dir, "$keepId.json").setLastModified(old)
        java.io.File(dir, "$dropId.json").setLastModified(old)
        DownloadWorkPayloadStore.pruneStale(context, setOf(keepId))
        assertTrue(
            DownloadWorkPayloadStore.read(context, keepId) != null
        )
        assertEquals(null, DownloadWorkPayloadStore.read(context, dropId))
        DownloadWorkPayloadStore.delete(context, keepId)
    }

    @Test
    fun `progress data round trips done and total`() {
        val data = ChapterDownloadWorker.progressData(7, 20)
        assertEquals(
            7, data.getInt(ChapterDownloadWorker.KEY_DONE, -1)
        )
        assertEquals(
            20, data.getInt(ChapterDownloadWorker.KEY_TOTAL, -1)
        )
        val indeterminate = ChapterDownloadWorker.progressData(0, 0)
        assertEquals(
            0, indeterminate.getInt(ChapterDownloadWorker.KEY_TOTAL, -1)
        )
    }

    @Test
    fun `notification cancel marks cancelling and redownload replaces`() =
        runBlocking {
            val chapter = ComicChapter(9, "Chapter 9", "/ch-9")
            assertTrue(
                DownloadManager.downloadComicChapter(
                    "comic-notif-cancel", chapter
                )
            )
            val key = DownloadManager.comicWorkKey(
                "comic-notif-cancel", "/ch-9"
            )
            // The notification Batal path: receiver, not
            // WorkManager's createCancelPendingIntent.
            val intent = android.content.Intent(
                DownloadCancelReceiver.ACTION_CANCEL_DOWNLOAD
            ).putExtra(DownloadCancelReceiver.EXTRA_WORK_KEY, key)
            DownloadCancelReceiver().onReceive(context, intent)
            // No isCancelling assertion here: the observer may
            // clear the marker on the terminal snapshot before
            // this line runs. The re-download below is the
            // behavior the marker exists for.
            assertFalse(DownloadManager.activeDownloads[key] == true)

            // Immediate re-download: REPLACE, not swallowed by KEEP.
            assertTrue(
                DownloadManager.downloadComicChapter(
                    "comic-notif-cancel", chapter
                )
            )
            assertFalse(DownloadManager.isCancelling(key))
            val deadline = System.currentTimeMillis() + 5_000
            var live = infosFor(key).any { !it.state.isFinished }
            while (!live && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
                live = infosFor(key).any { !it.state.isFinished }
            }
            assertTrue("re-download must be queued", live)
        }

    @Test
    fun `page loop stops after first permanent failure`() {
        val visited = mutableListOf<String>()
        DownloadManager.forEachPageUntilPermanent(
            listOf("p1", "p2", "p3", "p4")
        ) { _, url ->
            visited += url
            // p2 is permanently gone (404): p3/p4 must not fetch.
            url == "p2"
        }
        assertEquals(listOf("p1", "p2"), visited)

        val all = mutableListOf<String>()
        DownloadManager.forEachPageUntilPermanent(
            listOf("p1", "p2")
        ) { _, url ->
            all += url
            false
        }
        assertEquals(listOf("p1", "p2"), all)
    }

    @Test
    fun `notification batal action targets cancel receiver with key`() =
        runBlocking {
            val key = DownloadManager.comicWorkKey(
                "comic-notif-intent", "/ch-1"
            )
            val worker = TestListenableWorkerBuilder<
                ChapterDownloadWorker
            >(context).setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_KIND to
                        ChapterDownloadWorker.KIND_COMIC,
                    ChapterDownloadWorker.KEY_WORK_KEY to key,
                    ChapterDownloadWorker.KEY_TITLE to "Chapter 1"
                )
            ).build()
            val notification = worker.getForegroundInfo().notification
            val action = notification.actions.single()
            val saved = org.robolectric.Shadows
                .shadowOf(action.actionIntent).savedIntent
            assertEquals(
                DownloadCancelReceiver::class.java.name,
                saved.component?.className
            )
            assertEquals(
                key,
                saved.getStringExtra(
                    DownloadCancelReceiver.EXTRA_WORK_KEY
                )
            )
        }
}
