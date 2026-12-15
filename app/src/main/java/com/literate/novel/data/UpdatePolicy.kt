package com.literate.novel.data

/**
 * Pure update-source and version-comparison policy for [AppUpdater].
 *
 * This fork publishes its own signed releases, so the updater must read
 * the fork's latest release, not upstream's: an upstream APK is signed
 * with a different key and would fail signature verification on install
 * anyway. Upstream attribution links elsewhere in the docs stay as-is.
 *
 * Versions are compared by versionName (tag vMAJOR.MINOR.PATCH), never
 * by versionCode: split APKs ship versionCode base*10 + abiIndex, so a
 * versionCode comparison across variants would be meaningless.
 */
object UpdatePolicy {
    const val LATEST_RELEASE_API =
        "https://api.github.com/repos/KanekiCraynet/literate/releases/latest"

    fun cleanVersion(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").trim()
    }

    fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
