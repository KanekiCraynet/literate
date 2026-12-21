package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

/**
 * Download worker policy: retry budget, transient-only retries,
 * notification id separation, and the foreground-service guard
 * that must never kill a download (but must not swallow
 * cancellation either).
 */
class ChapterDownloadWorkerPolicyTest {

    private val workId: UUID =
        UUID.fromString("123e4567-e89b-12d3-a456-426614174000")

    @Test
    fun `progress notification id is stable and clear of fixed ids`() {
        val id = ChapterDownloadWorker.notificationIdFor(workId)
        assertEquals(id, ChapterDownloadWorker.notificationIdFor(workId))
        assertTrue(id >= 100_000)
    }

    @Test
    fun `failure notification never overwrites the progress one`() {
        assertTrue(
            ChapterDownloadWorker.failureNotificationIdFor(workId) !=
                ChapterDownloadWorker.notificationIdFor(workId)
        )
    }

    @Test
    fun `retry budget is MAX_ATTEMPTS total including the first`() {
        assertTrue(ChapterDownloadWorker.shouldRetry(0))
        assertTrue(
            ChapterDownloadWorker.shouldRetry(
                ChapterDownloadWorker.MAX_ATTEMPTS - 2
            )
        )
        assertFalse(
            ChapterDownloadWorker.shouldRetry(
                ChapterDownloadWorker.MAX_ATTEMPTS - 1
            )
        )
        assertFalse(ChapterDownloadWorker.shouldRetry(99))
    }

    @Test
    fun `only transient failures earn another attempt`() {
        val transient = DownloadManager.DownloadOutcome.TRANSIENT_FAILURE
        val permanent = DownloadManager.DownloadOutcome.PERMANENT_FAILURE
        val success = DownloadManager.DownloadOutcome.SUCCESS
        assertTrue(ChapterDownloadWorker.shouldRetry(transient, 0))
        assertFalse(
            ChapterDownloadWorker.shouldRetry(
                transient,
                ChapterDownloadWorker.MAX_ATTEMPTS - 1
            )
        )
        assertFalse(ChapterDownloadWorker.shouldRetry(permanent, 0))
        assertFalse(ChapterDownloadWorker.shouldRetry(success, 0))
    }

    @Test
    fun `failure message distinguishes permanent from transient`() {
        val permanent = ChapterDownloadWorker.failureMessage(
            DownloadManager.DownloadOutcome.PERMANENT_FAILURE, "Bab 12"
        )
        val transient = ChapterDownloadWorker.failureMessage(
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE, "Bab 12"
        )
        assertTrue(permanent.contains("Bab 12"))
        assertTrue(permanent.contains("tidak dicoba ulang"))
        assertTrue(transient.contains("Bab 12"))
        assertTrue(transient.contains("Cek koneksi"))
    }

    @Test
    fun `blank title falls back instead of an empty message`() {
        val msg = ChapterDownloadWorker.failureMessage(
            DownloadManager.DownloadOutcome.TRANSIENT_FAILURE, "  "
        )
        assertTrue(msg.contains("Chapter"))
    }

    @Test
    fun `progress data carries done and total under the observer keys`() {
        val data = ChapterDownloadWorker.progressData(done = 3, total = 10)
        assertEquals(3, data.getInt(ChapterDownloadWorker.KEY_DONE, -1))
        assertEquals(10, data.getInt(ChapterDownloadWorker.KEY_TOTAL, -1))
    }

    @Test
    fun `foreground failure does not kill the download`() = runBlocking {
        assertTrue(ChapterDownloadWorker.trySetForeground { })
        assertFalse(
            ChapterDownloadWorker.trySetForeground {
                throw IllegalStateException("FGS not allowed")
            }
        )
    }

    @Test
    fun `cancellation still propagates through the foreground guard`() {
        try {
            runBlocking {
                ChapterDownloadWorker.trySetForeground {
                    throw CancellationException("cancelled")
                }
            }
            fail("CancellationException must propagate")
        } catch (expected: CancellationException) {
            // expected
        }
    }
}
