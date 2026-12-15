package com.literate.novel.data

/**
 * Picks the release APK asset matching the device ABI.
 *
 * Release asset naming (see .github/workflows/release.yml):
 * - `LITERATE-<tag>-arm64-v8a.apk` / `LITERATE-<tag>-armeabi-v7a.apk`
 *   per-ABI split APKs,
 * - `LITERATE-<tag>.apk` universal APK (all ABIs, fallback).
 *
 * Selection order: the first device ABI (Build.SUPPORTED_ABIS order,
 * most preferred first) that has a matching split asset; otherwise the
 * universal asset; otherwise null. Returning null is deliberate: when a
 * release ships only split APKs for other architectures, offering no
 * update is safer than downloading an APK the device cannot install.
 */
object ApkAssetSelector {

    /** ABI suffixes a split asset name can carry. */
    private val KNOWN_ABI_SUFFIXES = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    fun selectApkAssetName(assetNames: List<String>, supportedAbis: List<String>): String? {
        val apkNames = assetNames.filter { it.endsWith(".apk", ignoreCase = true) }
        for (abi in supportedAbis) {
            val match = apkNames.firstOrNull { it.endsWith("-$abi.apk", ignoreCase = true) }
            if (match != null) return match
        }
        return apkNames.firstOrNull { name ->
            KNOWN_ABI_SUFFIXES.none { abi -> name.endsWith("-$abi.apk", ignoreCase = true) }
        }
    }
}
