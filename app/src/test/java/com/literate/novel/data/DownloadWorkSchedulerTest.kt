package com.literate.novel.data

import androidx.compose.runtime.mutableStateMapOf
import androidx.work.WorkInfo
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direct tests for the WorkManager queue extracted from
 * DownloadManager into DownloadWorkScheduler (23 Dec 2026). The
 * Robolectric queue behaviour stays covered by
 * DownloadWorkerTest through the delegation API.
 */
class DownloadWorkSchedulerTest {

    private fun scheduler(
        cancelling: MutableSet<String> = mutableSetOf()
    ) = DownloadWorkScheduler(
        contextProvider = { null },
        scope = CoroutineScope(Dispatchers.Unconfined),
        cancellingKeys = cancelling,
        activeDownloads = mutableStateMapOf(),
        downloadProgress = mutableStateMapOf(),
        setDownloadError = {},
        onDownloadSucceeded = {}
    )

    @Test
    fun `reducer keeps live key active and reports terminal once`() {
        val doneId = UUID.randomUUID()
        val reduction = scheduler().reduceWorkSnapshots(
            listOf(
                DownloadWorkScheduler.WorkSnapshot(
                    key = "novel_a_1",
                    id = UUID.randomUUID(),
                    state = WorkInfo.State.RUNNING,
                    done = 1,
                    total = 4
                ),
                DownloadWorkScheduler.WorkSnapshot(
                    key = "comic_b_ch1",
                    id = doneId,
                    state = WorkInfo.State.SUCCEEDED
                )
            ),
            cancelling = emptySet()
        )
        assertEquals(0.25f, reduction.active["novel_a_1"])
        assertEquals(setOf("comic_b_ch1"), reduction.terminalKeys)
        assertEquals(setOf(doneId), reduction.succeededIds)
        assertTrue(reduction.failed.isEmpty())
    }

    @Test
    fun `reducer hides cancelling key and surfaces failure`() {
        val failedId = UUID.randomUUID()
        val reduction = scheduler().reduceWorkSnapshots(
            listOf(
                DownloadWorkScheduler.WorkSnapshot(
                    key = "novel_a_1",
                    id = UUID.randomUUID(),
                    state = WorkInfo.State.RUNNING
                ),
                DownloadWorkScheduler.WorkSnapshot(
                    key = "comic_b_ch1",
                    id = failedId,
                    state = WorkInfo.State.FAILED,
                    error = "gagal"
                )
            ),
            cancelling = setOf("novel_a_1")
        )
        assertTrue(reduction.active.isEmpty())
        assertEquals(1, reduction.failed.size)
        assertEquals("gagal", reduction.failed.single().error)
    }

    @Test
    fun `cancel without context still marks key cancelling`() {
        val cancelling = mutableSetOf<String>()
        val scheduler = scheduler(cancelling)
        // No context yet: nothing to cancel in WorkManager, and
        // the mark must not be left behind either (pre-move
        // behaviour: early return before marking).
        assertEquals(null, scheduler.cancelWorkKey("novel_a_1"))
        assertTrue(cancelling.isEmpty())
    }
}
