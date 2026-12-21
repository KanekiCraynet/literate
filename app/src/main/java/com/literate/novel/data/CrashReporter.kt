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
 * the Profil screen. No user-id or account fields are added on purpose,
 * and exception text is scrubbed best-effort (URLs, emails, cookie and
 * authorization headers, tokens, UUIDs, phone numbers, paths) before it
 * is written. Scrubbing cannot be complete: an exception message can
 * still contain free text such as a title the user was reading, so a
 * report should be reviewed before it is shared.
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
     * Best-effort scrub of identifiers and credentials out of exception
     * text: URLs and token query parameters, emails, Cookie/Set-Cookie
     * and Authorization (Basic/Bearer) headers, JWT/API tokens,
     * key=value secrets, UUIDs, phone numbers, and absolute file paths
     * (which embed the app data dir and sometimes user-chosen names).
     * Free text that matches no known shape (e.g. a chapter title inside
     * a message) can survive, so this is a reduction, not a guarantee.
     * Class and method names in stack frames contain none of these and
     * survive untouched.
     */
    internal fun sanitize(text: String): String {
        var out = text
        out = COOKIE_HEADER.replace(out) { match -> "${match.groupValues[1]}: [redacted]" }
        out = AUTH_HEADER.replace(out) { match -> "${match.groupValues[1]}: [redacted]" }
        out = SCHEME_URL.replace(out, "[url]")
        out = QUERY_SECRET.replace(out) { match -> "${match.groupValues[1]}[redacted]" }
        out = EMAIL.replace(out, "[email]")
        out = JWT.replace(out, "[token]")
        out = BASIC_PLAIN.replace(out) { match -> "${match.groupValues[1]} [redacted]" }
        out = AUTH_SCHEME.replace(out) { match -> "${match.groupValues[1]} [redacted]" }
        out = UUID.replace(out, "[uuid]")
        out = UUID_NO_HYPHEN.replace(out, "[uuid]")
        out = PHONE.replace(out, "[phone]")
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
    // Whole header value to end of line: cookie values are
    // semicolon-separated pairs and Set-Cookie carries attributes,
    // so redacting one pair would leave the rest behind.
    private val COOKIE_HEADER =
        Regex("""(?im)\b(Set-Cookie|Cookie)\s*:\s*[^\r\n]*""")
    private val AUTH_HEADER =
        Regex("""(?im)\b(Authorization)\s*:\s*[^\r\n]*""")
    private val SCHEME_URL = Regex("""[a-zA-Z][a-zA-Z0-9+.-]{0,30}://\S+""")
    private val EMAIL = Regex("""[\w.+-]{1,64}@[\w-]{1,63}\.[\w.-]{1,63}""")
    private val JWT = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""")
    // Basic credentials are base64 user:password; Bearer tokens
    // (RFC 6750 b64token) may contain dots, dashes and tildes. Either way the whole credential goes.
    private val AUTH_SCHEME =
        Regex("""(?i)\b(Basic|Bearer)\s+[A-Za-z0-9+/=_~.-]+""")
    // Unencoded Basic credentials (user:password) as they appear
    // in exception text quoting a request: the base64 pattern
    // above stops at the colon and would leave the password.
    // The password may be empty-user, contain spaces, or run
    // long, so once a colon shows in the first token the rest
    // of the line is treated as credential: losing the tail of
    // one log line costs less than leaking a password into a
    // shareable report.
    private val BASIC_PLAIN =
        Regex("""(?i)\b(Basic)\s+[^\s:]*:[^\r\n]*""")
    // Token parameters in a bare query/fragment string (a full URL is
    // already replaced above). Neighbouring parameters survive.
    private val QUERY_SECRET = Regex(
        """(?i)([?&#;](?:access_token|refresh_token|id_token|token|api[_-]?key|apikey|auth|signature|sig|code|session(?:_id)?|cookie|csrf|xsrf)=)[^&\s#;]+"""
    )
    private val UUID = Regex(
        """(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b"""
    )
    // Hyphenless UUID (32 hex) as user ids are often logged.
    // A bare MD5 hash is redacted too; losing a hash from a crash
    // report costs nothing next to leaking an account id.
    private val UUID_NO_HYPHEN = Regex(
        """(?i)\b[0-9a-f]{32}\b"""
    )
    // Phone numbers with a leading +/0 or separators; bare digit runs
    // (timestamps, sizes, line numbers) and dates do not match.
    private val PHONE = Regex(
        // International form with no separators at all
        // (+6281234567890): the separated pattern below missed it.
        """(?<![\w+])\+\d{9,15}(?!\d)""" +
            """|(?<![\w+])\+\d{1,3}[\s.-]\(?\d{2,4}\)?(?:[\s.-]\d{3,4}){2,3}(?!\d)""" +
            """|(?<![\w])\(\d{3}\)\s?\d{3}[-\s]\d{4}(?!\d)""" +
            """|(?<![\w])0\d{2,3}(?:[\s.-]\d{3,4}){2,3}(?!\d)""" +
            """|(?<![\w])0\d{9,14}(?!\d)"""
    )
    // Quoted JSON keys/values and compound names (refresh_token,
    // client_secret) included. Quoted values end at the closing
    // quote; unquoted values consume the whole non-space run so a
    // comma inside a password cannot leave part of it behind.
    private val SECRET_PAIR_QUOTED = Regex(
        """(?i)"?([\w-]{0,32}(?:token|secret|password|passwd|api[_-]?key|apikey|authorization|session|cookie|csrf|xsrf)[\w-]{0,16})"?\s*[:=]\s*"[^"]*""""
    )
    // Tempered value: consume the whole run (commas included) but stop
    // before a following ",key=" / "&key=" / "#key=" pair so
    // neighbouring fields survive. Already-redacted values (headers,
    // query parameters scrubbed above) keep their original shape
    // instead of being rewritten to key=[redacted].
    private val SECRET_PAIR = Regex(
        """(?i)"?([\w-]{0,32}(?:token|secret|password|passwd|api[_-]?key|apikey|authorization|session|cookie|csrf|xsrf)[\w-]{0,16})"?\s*[:=]\s*(?!\[redacted\](?:$|[\s,&#;"')\]]))(?:(?![,&#][\w-]{0,40}[:=])\S)+"""
    )
    private val ABSOLUTE_PATH = Regex("""(?:/[\w.@-]{1,64}){2,32}/?""")
    private val LONG_BLOB = Regex("""\b[A-Za-z0-9+/=_-]{48,}\b""")
}
