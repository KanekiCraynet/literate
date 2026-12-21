package com.literate.novel.data

import android.content.Context
import android.os.Build
import com.literate.novel.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Local-only crash reporting.
 *
 * No SDK, no account, no network: an uncaught exception writes one
 * sanitized text report into private app storage (filesDir), then the
 * previous handler runs so crash behaviour is unchanged. Nothing leaves
 * the device unless the user explicitly copies or shares a report from
 * the Profil screen. Reports carry no user id and no account data;
 * exception messages are scrubbed of URLs, emails, tokens, and paths
 * before they are written.
 */
object CrashReporter {

    const val MAX_REPORTS = 5
    const val MAX_REPORT_BYTES = 64 * 1024
    const val MAX_TOTAL_BYTES = 256 * 1024

    private const val DIR_NAME = "crash-reports"

    @Volatile
    private var installed = false

    /**
     * Install the handler once, as early as possible (Application
     * attachBaseContext), so background WorkManager crashes are captured
     * too, not only activity crashes.
     */
    fun install(context: Context) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val dir = File(context.filesDir, DIR_NAME)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(handler(dir, previous))
    }

    /**
     * The handler itself, split out for tests: write the report, then
     * always chain to [previous] (even when writing fails) so the
     * process still dies exactly as it would without reporting.
     */
    internal fun handler(
        dir: File,
        previous: Thread.UncaughtExceptionHandler?
    ): Thread.UncaughtExceptionHandler =
        Thread.UncaughtExceptionHandler { thread, error ->
            runCatching {
                writeReport(dir, thread.name, error, System.currentTimeMillis())
            }
            previous?.uncaughtException(thread, error)
        }

    fun reportsDir(context: Context): File = File(context.filesDir, DIR_NAME)

    /** Newest first. */
    fun listReports(context: Context): List<File> = listReportsIn(reportsDir(context))

    internal fun listReportsIn(dir: File): List<File> =
        dir.listFiles { file -> file.isFile && file.name.startsWith("crash-") }
            ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            ?: emptyList()

    fun readReport(file: File): String =
        runCatching {
            file.inputStream().use { input ->
                val bytes = ByteArray(MAX_REPORT_BYTES)
                val read = input.read(bytes)
                if (read <= 0) "" else String(bytes, 0, read, Charsets.UTF_8)
            }
        }.getOrDefault("")

    fun deleteReport(file: File): Boolean = runCatching { file.delete() }.getOrDefault(false)

    fun deleteAllReports(context: Context): Boolean =
        // map first so every deletion is attempted even if one fails.
        listReports(context).map { deleteReport(it) }.all { it }

    /**
     * Write one report into [dir] and rotate old ones out. Returns the
     * file written, or null when storage is unavailable; a crash handler
     * must never throw.
     */
    internal fun writeReport(
        dir: File,
        threadName: String,
        error: Throwable,
        nowMs: Long,
        appVersion: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        apiLevel: Int = Build.VERSION.SDK_INT,
        deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    ): File? = synchronized(this) {
        // Serialized: two threads crashing in the same millisecond must
        // not pick the same filename or race rotation. createNewFile
        // additionally reserves the name atomically.
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            if (!dir.isDirectory) return null
            var file = File(dir, "crash-$nowMs.txt")
            var suffix = 2
            while (!file.createNewFile()) {
                file = File(dir, "crash-$nowMs-${suffix++}.txt")
            }
            try {
                val report =
                    formatReport(nowMs, appVersion, apiLevel, deviceModel, threadName, error)
                file.writeText(report, Charsets.UTF_8)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            rotate(dir)
            file
        }.getOrNull()
    }

    internal fun formatReport(
        nowMs: Long,
        appVersion: String,
        apiLevel: Int,
        deviceModel: String,
        threadName: String,
        error: Throwable
    ): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(nowMs))
        val stack = StringWriter().also { writer ->
            error.printStackTrace(PrintWriter(writer))
        }.toString()
        val header = buildString {
            appendLine("Literate crash report")
            appendLine("Time: $timestamp")
            appendLine("App version: ${sanitize(appVersion)}")
            appendLine("Android API: $apiLevel")
            appendLine("Device: ${sanitize(deviceModel)}")
            appendLine("Thread: ${sanitize(threadName)}")
            appendLine()
        }
        // Bound the input before scrubbing: a pathological exception
        // message must not delay the previous crash handler, and the
        // report is capped at MAX_REPORT_BYTES anyway.
        val boundedStack = if (stack.length > MAX_REPORT_BYTES * 2) {
            stack.substring(0, MAX_REPORT_BYTES * 2)
        } else {
            stack
        }
        val body = sanitize(boundedStack)
        val report = header + body
        if (report.toByteArray(Charsets.UTF_8).size <= MAX_REPORT_BYTES) return report
        // Cap by bytes without splitting a UTF-8 sequence: trim chars
        // until the encoded size fits, then mark the truncation.
        val marker = "\n[truncated]\n"
        var end = minOf(report.length, MAX_REPORT_BYTES)
        while (end > 0 &&
            (report.substring(0, end) + marker).toByteArray(Charsets.UTF_8).size > MAX_REPORT_BYTES
        ) {
            end -= 256
        }
        return report.substring(0, maxOf(end, 0)) + marker
    }

    /**
     * Scrub anything that could identify the user or leak a credential
     * out of exception text: URLs (chapter links, signed URLs), emails,
     * bearer/JWT/API tokens, key=value secrets, and absolute file paths
     * (which embed the app data dir and sometimes user-chosen names).
     * Class and method names in stack frames contain none of these and
     * survive untouched.
     */
    internal fun sanitize(text: String): String {
        var out = text
        out = SCHEME_URL.replace(out, "[url]")
        out = EMAIL.replace(out, "[email]")
        out = JWT.replace(out, "[token]")
        out = BEARER.replace(out, "Bearer [redacted]")
        out = SECRET_PAIR_QUOTED.replace(out) { match -> "${match.groupValues[1]}=[redacted]" }
        out = SECRET_PAIR.replace(out) { match -> "${match.groupValues[1]}=[redacted]" }
        out = ABSOLUTE_PATH.replace(out, "[path]")
        out = LONG_BLOB.replace(out, "[token]")
        return out
    }

    /**
     * Keep at most [MAX_REPORTS] reports and [MAX_TOTAL_BYTES] total,
     * deleting oldest first. The newest report is never deleted here:
     * it is the one the user is about to be offered.
     */
    internal fun rotate(
        dir: File,
        maxReports: Int = MAX_REPORTS,
        maxTotalBytes: Int = MAX_TOTAL_BYTES
    ) {
        val reports = listReportsIn(dir).toMutableList()
        while (reports.size > maxReports && reports.size > 1) {
            val oldest = reports.removeAt(reports.lastIndex)
            runCatching { oldest.delete() }
        }
        while (reports.size > 1 && reports.sumOf { it.length() } > maxTotalBytes) {
            val oldest = reports.removeAt(reports.lastIndex)
            runCatching { oldest.delete() }
        }
    }

    // Bounded quantifiers throughout: an unbounded prefix scan over a
    // long letter run backtracks quadratically looking for its suffix,
    // which would hold up the previous crash handler.
    private val SCHEME_URL = Regex("""[a-zA-Z][a-zA-Z0-9+.-]{0,30}://\S+""")
    private val EMAIL = Regex("""[\w.+-]{1,64}@[\w-]{1,63}\.[\w.-]{1,63}""")
    private val JWT = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""")
    private val BEARER = Regex("""(?i)\bbearer\s+\S+""")
    // Quoted JSON keys/values and compound names (refresh_token,
    // client_secret) included. Quoted values end at the closing
    // quote; unquoted values consume the whole non-space run so a
    // comma inside a password cannot leave part of it behind.
    private val SECRET_PAIR_QUOTED = Regex(
        """(?i)"?([\w-]{0,32}(?:token|secret|password|passwd|api[_-]?key|apikey|authorization))"?\s*[:=]\s*"[^"]*""""
    )
    // Tempered value: consume the whole run (commas included) but stop
    // before a following ",key=" pair so neighbouring fields survive.
    private val SECRET_PAIR = Regex(
        """(?i)"?([\w-]{0,32}(?:token|secret|password|passwd|api[_-]?key|apikey|authorization))"?\s*[:=]\s*(?:(?!,[\w-]{0,40}[:=])\S)+"""
    )
    private val ABSOLUTE_PATH = Regex("""(?:/[\w.@-]{1,64}){2,32}/?""")
    private val LONG_BLOB = Regex("""\b[A-Za-z0-9+/=_-]{48,}\b""")
}
