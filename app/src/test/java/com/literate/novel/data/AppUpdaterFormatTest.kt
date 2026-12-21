package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Update download progress formatting shown during APK download. */
class AppUpdaterFormatTest {

    @Test
    fun `formatBytes uses B below 1 KB and handles non-positive`() {
        assertEquals("0 B", AppUpdater.formatBytes(0L))
        assertEquals("0 B", AppUpdater.formatBytes(-5L))
        assertEquals("512 B", AppUpdater.formatBytes(512L))
        assertEquals("1023 B", AppUpdater.formatBytes(1023L))
    }

    @Test
    fun `formatBytes switches to KB then MB at the boundaries`() {
        assertEquals("1 KB", AppUpdater.formatBytes(1024L))
        assertEquals("512 KB", AppUpdater.formatBytes(512L * 1024L))
        assertEquals("1.0 MB", AppUpdater.formatBytes(1024L * 1024L))
        assertEquals("24.4 MB", AppUpdater.formatBytes(25_600_000L))
    }

    @Test
    fun `formatSpeed shows placeholder until bytes flow`() {
        assertEquals("Menghitung...", AppUpdater.formatSpeed(0L))
        assertEquals("Menghitung...", AppUpdater.formatSpeed(-1L))
    }

    @Test
    fun `formatSpeed switches to MB per second at 1 MB`() {
        assertEquals("512 KB/s", AppUpdater.formatSpeed(512L * 1024L))
        assertEquals("1.0 MB/s", AppUpdater.formatSpeed(1024L * 1024L))
        assertEquals("2.5 MB/s", AppUpdater.formatSpeed(2_621_440L))
    }
}
