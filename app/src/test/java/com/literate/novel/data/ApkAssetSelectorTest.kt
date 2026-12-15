package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApkAssetSelectorTest {

    private val splitReleaseAssets = listOf(
        "LITERATE-v1.4.0-arm64-v8a.apk",
        "LITERATE-v1.4.0-armeabi-v7a.apk",
        "LITERATE-v1.4.0.apk",
        "LITERATE-v1.4.0.aab",
        "SHA256SUMS.txt"
    )

    @Test
    fun `arm64 device gets arm64 split`() {
        assertEquals(
            "LITERATE-v1.4.0-arm64-v8a.apk",
            ApkAssetSelector.selectApkAssetName(
                splitReleaseAssets,
                listOf("arm64-v8a", "armeabi-v7a", "armeabi")
            )
        )
    }

    @Test
    fun `32-bit device gets armeabi-v7a split`() {
        assertEquals(
            "LITERATE-v1.4.0-armeabi-v7a.apk",
            ApkAssetSelector.selectApkAssetName(
                splitReleaseAssets,
                listOf("armeabi-v7a", "armeabi")
            )
        )
    }

    @Test
    fun `unknown ABI falls back to universal APK`() {
        assertEquals(
            "LITERATE-v1.4.0.apk",
            ApkAssetSelector.selectApkAssetName(splitReleaseAssets, listOf("x86_64"))
        )
    }

    @Test
    fun `old universal-only release still works`() {
        assertEquals(
            "LITERATE-v1.3.0.apk",
            ApkAssetSelector.selectApkAssetName(
                listOf("LITERATE-v1.3.0.apk", "LITERATE-v1.3.0.aab"),
                listOf("arm64-v8a")
            )
        )
    }

    @Test
    fun `split-only release without matching ABI fails safe`() {
        assertNull(
            ApkAssetSelector.selectApkAssetName(
                listOf("LITERATE-v1.4.0-arm64-v8a.apk"),
                listOf("armeabi-v7a")
            )
        )
    }

    @Test
    fun `no APK asset returns null`() {
        assertNull(
            ApkAssetSelector.selectApkAssetName(
                listOf("LITERATE-v1.4.0.aab", "SHA256SUMS.txt"),
                listOf("arm64-v8a")
            )
        )
    }
}
