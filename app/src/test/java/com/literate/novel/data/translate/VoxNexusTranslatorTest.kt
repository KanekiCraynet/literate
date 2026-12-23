package com.literate.novel.data.translate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoxNexusTranslatorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun chunkParagraphsPreservesParagraphsAndImages() {
        val chunks = VoxNexusTranslator.chunkParagraphs(
            "First paragraph.\n\n[[IMG:https://example.com/a.jpg]]\n\nSecond paragraph.",
            sourceLang = "en",
        )
        assertEquals(
            listOf(
                "First paragraph.",
                "[[IMG:https://example.com/a.jpg]]",
                "Second paragraph.",
            ),
            chunks,
        )
    }

    @Test
    fun chunkParagraphsSplitsLongCjkUnderEncoderBudget() {
        val sentence = "彼女は静かに本を閉じた。"
        val chunks = VoxNexusTranslator.chunkParagraphs(sentence.repeat(80), "ja")
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 380 })
        assertEquals(sentence.repeat(80), chunks.joinToString(""))
    }

    @Test
    fun chunkParagraphsNeverSplitsSurrogatePair() {
        val text = "あ".repeat(379) + "😀" + "あ"
        val chunks = VoxNexusTranslator.chunkParagraphs(text, "ja")
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.none {
            it.first().isLowSurrogate() || it.last().isHighSurrogate()
        })
        val control = "あ".repeat(378) + "😀" + "あ"
        val controlChunks = VoxNexusTranslator.chunkParagraphs(control, "ja")
        assertEquals(control, controlChunks.joinToString(""))
        assertTrue(controlChunks.any { it.contains("😀") })
    }

    @Test
    fun modelPinMatchesOfficialFile() {
        assertEquals(362_850_848L, VoxNexusModelManager.MODEL_BYTES)
        assertEquals(
            "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97",
            VoxNexusModelManager.MODEL_SHA256,
        )
    }

    @Test
    fun sha256HexHashesFileContents() = runBlocking {
        val file = tmp.newFile("model.gguf").apply { writeText("literate") }
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest("literate".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, VoxNexusModelManager.sha256Hex(file))
    }
}
