package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafExportTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `png page stored as jpg exports as png`() {
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)
        val format = SafExport.formatFor("page_000.jpg", png)
        assertEquals("image/png", format.mimeType)
        assertEquals("page_000.png", SafExport.displayName("page_000.jpg", format))
    }

    @Test
    fun `webp and avif pages keep their real format`() {
        val webp = "RIFF....WEBP".toByteArray(Charsets.US_ASCII)
        assertEquals("image/webp", SafExport.formatFor("page_001.jpg", webp).mimeType)
        val avif = bytes(0, 0, 0, 0x20) + "ftypavif".toByteArray(Charsets.US_ASCII)
        assertEquals("image/avif", SafExport.formatFor("page_002.jpg", avif).mimeType)
        assertEquals(
            "page_002.avif",
            SafExport.displayName("page_002.jpg", SafExport.formatFor("page_002.jpg", avif))
        )
    }

    @Test
    fun `jpeg page and novel text are unchanged`() {
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10)
        assertEquals("image/jpeg", SafExport.formatFor("page_003.jpg", jpeg).mimeType)
        val text = "Bab 1".toByteArray(Charsets.UTF_8)
        val format = SafExport.formatFor("ch_1.txt", text)
        assertEquals("text/plain", format.mimeType)
        assertEquals("ch_1.txt", SafExport.displayName("ch_1.txt", format))
    }

    @Test
    fun `unrecognised bytes fall back to extension, never blanket jpeg`() {
        val unknown = bytes(1, 2, 3, 4)
        assertNull(SafExport.sniffImageFormat(unknown))
        assertEquals("image/png", SafExport.formatFor("page_000.png", unknown).mimeType)
        assertEquals(
            "application/octet-stream",
            SafExport.formatFor("page_000.bin", unknown).mimeType
        )
    }

    @Test
    fun `provider renamed copies are recognised as duplicates`() {
        assertTrue(SafExport.isDuplicateName("page_000 (1).jpg", "page_000.jpg"))
        assertTrue(SafExport.isDuplicateName("page_000 (12).png", "page_000.png"))
        assertTrue(SafExport.isDuplicateName("ch_1 (2).txt", "ch_1.txt"))
        assertFalse(SafExport.isDuplicateName("page_000.jpg", "page_000.jpg"))
        assertFalse(SafExport.isDuplicateName("page_001.jpg", "page_000.jpg"))
        assertFalse(SafExport.isDuplicateName("page_000 (1).png", "page_000.jpg"))
        assertFalse(SafExport.isDuplicateName("page_000 (draft).jpg", "page_000.jpg"))
    }

    @Test
    fun `old wrong-extension exports match the corrected name`() {
        // PNG page previously exported as .jpg, now targeted as .png.
        assertTrue(SafExport.isSameBaseExport("page_000.jpg", "page_000.png"))
        assertTrue(SafExport.isSameBaseExport("page_000 (1).jpg", "page_000.png"))
        assertTrue(SafExport.isSameBaseExport("page_000 (2).png", "page_000.png"))
        assertFalse(SafExport.isSameBaseExport("page_000.png", "page_000.png"))
        assertFalse(SafExport.isSameBaseExport("page_001.jpg", "page_000.png"))
        assertFalse(SafExport.isSameBaseExport("page_000.txt", "page_000.png"))
        assertFalse(SafExport.isSameBaseExport("ch_1 (1).md", "ch_1.txt"))
        assertTrue(SafExport.isSameBaseExport("ch_1 (1).txt", "ch_1.txt"))
    }

    @Test
    fun `stream equality ignores read chunk sizes`() {
        val data = ByteArray(20_000) { (it % 251).toByte() }
        // Provider side returns at most 4096 bytes per read, local
        // file side 8192: identical content must still compare equal.
        val chunked = object : java.io.ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, minOf(len, 4096))
        }
        assertTrue(
            SafExport.streamsEqual(chunked, java.io.ByteArrayInputStream(data))
        )
        val changed = data.copyOf().also { it[19_999] = 0 }
        assertFalse(
            SafExport.streamsEqual(
                java.io.ByteArrayInputStream(data),
                java.io.ByteArrayInputStream(changed)
            )
        )
        assertFalse(
            SafExport.streamsEqual(
                java.io.ByteArrayInputStream(data),
                java.io.ByteArrayInputStream(data.copyOf(19_999))
            )
        )
    }

    @Test
    fun `unique name never takes an existing file name`() {
        assertEquals(
            "page_000.jpg",
            SafExport.uniqueName("page_000.jpg", listOf("page_001.jpg"))
        )
        // Same-named user file with different content: export goes
        // to the first free numbered name, original untouched.
        assertEquals(
            "page_000 (1).jpg",
            SafExport.uniqueName("page_000.jpg", listOf("page_000.jpg"))
        )
        assertEquals(
            "page_000 (2).jpg",
            SafExport.uniqueName(
                "page_000.jpg",
                listOf("page_000.jpg", "page_000 (1).jpg")
            )
        )
        assertEquals(
            "ch_1 (1).txt",
            SafExport.uniqueName("ch_1.txt", setOf("ch_1.txt", "ch_1 (2).txt"))
        )
        assertEquals(
            "README (1)",
            SafExport.uniqueName("README", listOf("README"))
        )
    }
}
