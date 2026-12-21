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
    fun `worker retries failed download until budget exhausted`() {
        // Unknown novel with no postId/externalUrl: content resolves
        // to null, the body returns false, worker must retry first
        // and only fail once the attempt budget is spent.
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
        assertTrue(
            first.startWork().get() is ListenableWorker.Result.Retry
        )
        val last = TestListenableWorkerBuilder<ChapterDownloadWorker>(
            context
        ).setInputData(input)
            .setRunAttemptCount(ChapterDownloadWorker.MAX_ATTEMPTS - 1)
            .build()
        assertTrue(
            last.startWork().get() is ListenableWorker.Result.Failure
        )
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
}
