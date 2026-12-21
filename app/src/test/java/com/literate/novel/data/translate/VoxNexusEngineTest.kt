package com.literate.novel.data.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoxNexusEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun languageCodeMapsAppCodes() {
        assertEquals("en", VoxNexusEngine.languageCode("en"))
        assertEquals("id", VoxNexusEngine.languageCode("id"))
        assertEquals("id", VoxNexusEngine.languageCode("in"))
        assertEquals("ja", VoxNexusEngine.languageCode("JA"))
        assertEquals("ko", VoxNexusEngine.languageCode("ko"))
        assertEquals("zh-Hans", VoxNexusEngine.languageCode("zh-CN"))
        assertEquals("zh-Hant", VoxNexusEngine.languageCode("zh-TW"))
        assertNull(VoxNexusEngine.languageCode("xx"))
        assertNull(VoxNexusEngine.languageCode(""))
    }

    @Test
    fun isModelFileRejectsMissingAndSmallFiles() {
        assertFalse(VoxNexusEngine.isModelFile(File(tmp.root, "missing.gguf")))
        val small = tmp.newFile("small.gguf").apply { writeBytes(ByteArray(1024)) }
        assertFalse(VoxNexusEngine.isModelFile(small))
        assertFalse(VoxNexusEngine.isModelFile(tmp.root))
    }

    @Test
    fun isModelFileAcceptsLargeFile() {
        val model = File(tmp.root, "model.gguf")
        RandomAccessFile(model, "rw").use { it.setLength(101L * 1024 * 1024) }
        assertTrue(VoxNexusEngine.isModelFile(model))
    }

    @Test
    fun openFailsCleanlyWithoutModel() {
        val result = VoxNexusEngine.open(File(tmp.root, "missing.gguf"))
        assertTrue(result.isFailure)
    }

    // Regression: concurrent open() raced nativeInit and the
    // process-global ggml backend registration behind it. The native
    // library cannot load on the JVM, so this pins the lock open()
    // wraps nativeInit in: blocks must never overlap.
    @Test
    fun openLockSerializesConcurrentBlocks() {
        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        repeat(threads) {
            Thread {
                start.await()
                VoxNexusEngine.withOpenLock {
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                    Thread.sleep(20)
                    active.decrementAndGet()
                }
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(1, maxActive.get())
    }
}
