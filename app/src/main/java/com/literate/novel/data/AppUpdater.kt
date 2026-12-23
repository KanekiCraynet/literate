package com.literate.novel.data

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import com.literate.novel.core.AppLog

data class UpdateInfo(
    val versionName: String,
    val tagName: String,
    val downloadUrl: String,
    val assetSize: Long,
    val releaseNotes: String
)

object AppUpdater {
    // Fork releases, not upstream: see updatePolicy.
    private val updatePolicy = UpdatePolicy()
    private val apkAssetSelector = ApkAssetSelector()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private var checkJob: Job? = null
    private var lastCheckMs: Long = 0L

    var availableUpdate by mutableStateOf<UpdateInfo?>(null)
        private set
    var isChecking by mutableStateOf(false)
        private set
    var isDownloading by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var downloadedBytes by mutableLongStateOf(0L)
        private set
    var totalBytes by mutableLongStateOf(0L)
        private set
    var speedBytesPerSec by mutableLongStateOf(0L)
        private set
    var downloadedApkFile by mutableStateOf<File?>(null)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    /**
     * Start an update check, or join the one already running.
     * Returns the check's [Job] (null when throttled by the 60 s
     * minimum interval) so background callers such as
     * LiterateNotificationWorker can await completion inside
     * their execution window instead of the check escaping onto
     * this scope and dying with the process. UI callers ignore it.
     */
    fun checkForUpdate(context: Context, force: Boolean = false): Job? {
        val now = System.currentTimeMillis()
        if (isChecking) return checkJob
        if (!force && now - lastCheckMs < 60_000L && lastCheckMs > 0L) return null
        val appContext = context.applicationContext
        val currentVersion = getInstalledVersionName(appContext)
        isChecking = true

        checkJob = scope.launch {
            try {
                val conn = (URL(updatePolicy.LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "LITERATE-Android/$currentVersion")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    lastCheckMs = System.currentTimeMillis()
                    return@launch
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
                    withContext(Dispatchers.Main) { availableUpdate = null }
                    lastCheckMs = System.currentTimeMillis()
                    return@launch
                }

                val tagName = json.optString("tag_name", "").trim()
                val cleanRemoteVersion = updatePolicy.cleanVersion(tagName)
                if (cleanRemoteVersion.isBlank() || !updatePolicy.isNewerVersion(cleanRemoteVersion, currentVersion)) {
                    File(appContext.cacheDir, "updates").listFiles()?.forEach { it.delete() }
                    withContext(Dispatchers.Main) {
                        availableUpdate = null
                        downloadedApkFile = null
                    }
                    lastCheckMs = System.currentTimeMillis()
                    return@launch
                }

                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                var apkSize = 0L
                if (assets != null) {
                    // Releases ship per-ABI split APKs plus a universal
                    // fallback; pick the asset for this device instead of
                    // the first .apk listed (see ApkAssetSelector).
                    val byName = LinkedHashMap<String, JSONObject>()
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        if (name.isNotBlank()) byName[name] = asset
                    }
                    val selectedName = apkAssetSelector.selectApkAssetName(
                        byName.keys.toList(),
                        android.os.Build.SUPPORTED_ABIS.toList()
                    )
                    val selected = selectedName?.let { byName[it] }
                    if (selected != null) {
                        apkUrl = selected.optString("browser_download_url", "")
                        apkSize = selected.optLong("size", 0L)
                    }
                }

                if (apkUrl.isBlank()) {
                    withContext(Dispatchers.Main) { availableUpdate = null }
                    lastCheckMs = System.currentTimeMillis()
                    return@launch
                }

                val info = UpdateInfo(
                    versionName = cleanRemoteVersion,
                    tagName = tagName,
                    downloadUrl = apkUrl,
                    assetSize = apkSize,
                    releaseNotes = json.optString("body", "").trim()
                )
                val cachedApk = File(File(appContext.cacheDir, "updates"), "LITERATE-${info.versionName}.apk")
                withContext(Dispatchers.Main) {
                    availableUpdate = info
                    downloadedApkFile = if (cachedApk.exists() && cachedApk.length() > 100_000L && (apkSize <= 0L || cachedApk.length() == apkSize)) {
                        cachedApk
                    } else {
                        null
                    }
                }
                com.literate.novel.notifications.LiterateNotificationManager.showUpdateAvailableNotification(
                    appContext,
                    info.versionName
                )
                lastCheckMs = System.currentTimeMillis()
            } catch (e: Exception) {
                AppLog.swallowed("AppUpdater", e)
            } finally {
                withContext(Dispatchers.Main) { isChecking = false }
            }
        }
        return checkJob
    }

    fun startDownload(context: Context) {
        val info = availableUpdate ?: return
        if (isDownloading) return
        val appContext = context.applicationContext

        downloadJob?.cancel()
        downloadJob = scope.launch {
            val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val finalFile = File(updatesDir, "LITERATE-${info.versionName}.apk")
            val partFile = File(updatesDir, "LITERATE-${info.versionName}.apk.part")
            if (partFile.exists()) partFile.delete()

            withContext(Dispatchers.Main) {
                isDownloading = true
                errorMessage = null
                progress = 0f
                downloadedBytes = 0L
                totalBytes = info.assetSize
                speedBytesPerSec = 0L
                downloadedApkFile = null
            }

            var conn: HttpURLConnection? = null
            try {
                conn = openFollowingRedirects(info.downloadUrl)
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }

                val contentLen = conn.contentLengthLong.let { if (it > 0L) it else info.assetSize }
                withContext(Dispatchers.Main) {
                    totalBytes = contentLen
                }

                val buffer = ByteArray(16 * 1024)
                var totalRead = 0L
                var windowBytes = 0L
                var windowStartMs = System.currentTimeMillis()
                var lastUiUpdateMs = windowStartMs

                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            totalRead += read
                            if (totalRead > 150L * 1024 * 1024) {
                                throw SecurityException("Ukuran file update melebihi batas aman (150 MB).")
                            }
                            windowBytes += read

                            val now = System.currentTimeMillis()
                            val elapsedMs = now - windowStartMs
                            if (now - lastUiUpdateMs >= 300L) {
                                val speed = if (elapsedMs > 0L) (windowBytes * 1000L) / elapsedMs else 0L
                                val prog = if (contentLen > 0L) (totalRead.toFloat() / contentLen.toFloat()).coerceIn(0f, 1f) else 0f
                                val snapshotRead = totalRead
                                withContext(Dispatchers.Main) {
                                    downloadedBytes = snapshotRead
                                    progress = prog
                                    speedBytesPerSec = speed
                                }
                                lastUiUpdateMs = now
                                if (elapsedMs >= 1000L) {
                                    windowBytes = 0L
                                    windowStartMs = now
                                }
                            }
                        }
                        output.flush()
                    }
                }

                ensureActive()
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }

                withContext(Dispatchers.Main) {
                    downloadedBytes = totalRead
                    totalBytes = if (contentLen > 0L) contentLen else totalRead
                    progress = 1f
                    speedBytesPerSec = 0L
                    isDownloading = false
                    downloadedApkFile = finalFile
                    installApk(appContext, finalFile)
                }
            } catch (_: CancellationException) {
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    isDownloading = false
                    progress = 0f
                    downloadedBytes = 0L
                    speedBytesPerSec = 0L
                }
            } catch (e: Exception) {
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    isDownloading = false
                    speedBytesPerSec = 0L
                    errorMessage = "Gagal mengunduh update: ${e.message ?: "kesalahan jaringan"}"
                }
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun installApk(context: Context, file: File) {
        if (!file.exists()) return
        if (!verifyApkSignature(context, file)) {
            errorMessage = "Verifikasi tanda tangan APK gagal. Update dibatalkan demi keamanan."
            file.delete()
            downloadedApkFile = null
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            errorMessage = "Tidak dapat membuka installer APK."
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkSignature(context: Context, apkFile: File): Boolean {
        return try {
            val pm = context.packageManager
            val installedSigs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: emptySet()
            } else {
                pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNATURES)
                    .signatures?.map { it.toCharsString() }?.toSet() ?: emptySet()
            }
            val archiveInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, android.content.pm.PackageManager.GET_SIGNATURES)
            } ?: return false
            if (archiveInfo.packageName != context.packageName) return false
            val archiveSigs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                archiveInfo.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: emptySet()
            } else {
                archiveInfo.signatures?.map { it.toCharsString() }?.toSet() ?: emptySet()
            }
            installedSigs.isNotEmpty() && installedSigs == archiveSigs
        } catch (e: Exception) {
            AppLog.swallowed("AppUpdater", e)
            false
        }
    }

    private fun isTrustedGithubHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "github.com" || h.endsWith(".github.com") || h.endsWith(".githubusercontent.com")
    }

    private fun openFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val parsed = URL(currentUrl)
            if (!parsed.protocol.equals("https", ignoreCase = true) || !isTrustedGithubHost(parsed.host)) {
                throw SecurityException("Host download tidak tepercaya: ${parsed.host}")
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "LITERATE-Android")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect kosong")
                currentUrl = URL(parsed, loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Terlalu banyak redirect")
    }

    private fun getInstalledVersionName(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            updatePolicy.cleanVersion(info.versionName ?: "1.0.2")
        } catch (_: Exception) {
            "1.0.2"
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "Menghitung..."
        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB/s", mb)
            else -> String.format(Locale.US, "%.0f KB/s", kb)
        }
    }
}
