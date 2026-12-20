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
}
