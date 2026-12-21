package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashReporterTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `sanitizer scrubs urls emails tokens and paths`() {
        val dirty = "GET https://cdn.example.com/ch/1/page.jpg?sig=abc123 failed for " +
            "user@mail.com with Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0." +
            "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c api_key=sk-live-123456 " +
            "at /data/user/0/com.literate.novel/files/downloads/ch1 and content://media/external/42"
        val clean = CrashReporter.sanitize(dirty)
        assertFalse(clean.contains("cdn.example.com"))
        assertFalse(clean.contains("sig=abc123"))
        assertFalse(clean.contains("user@mail.com"))
        assertFalse(clean.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(clean.contains("sk-live-123456"))
        assertFalse(clean.contains("/data/user/0"))
        assertFalse(clean.contains("content://"))
        assertTrue(clean.contains("[url]"))
        assertTrue(clean.contains("[email]"))
        assertTrue(clean.contains("[redacted]"))
        assertTrue(clean.contains("[path]"))
    }

    @Test
    fun `sanitizer keeps stack frames and plain messages readable`() {
        val trace = "java.lang.IllegalStateException: token expired\n" +
            "\tat com.literate.novel.data.DownloadManager.start(DownloadManager.kt:42)\n" +
            "\tat com.literate.novel.MainActivity.onCreate(MainActivity.kt:100)"
        assertEquals(trace, CrashReporter.sanitize(trace))
    }

    @Test
    fun `report format carries version api device thread and stack`() {
        val report = CrashReporter.formatReport(
            nowMs = 1_766_000_000_000L,
            appVersion = "1.3.16 (161)",
            apiLevel = 34,
            deviceModel = "samsung SM-A105G",
            threadName = "main",
            error = IllegalStateException("boom https://example.com/secret")
        )
        assertTrue(report.startsWith("Literate crash report"))
        assertTrue(report.contains("Time: 2025-"))
        assertTrue(report.contains("App version: 1.3.16 (161)"))
        assertTrue(report.contains("Android API: 34"))
        assertTrue(report.contains("Device: samsung SM-A105G"))
        assertTrue(report.contains("Thread: main"))
        assertTrue(report.contains("IllegalStateException: boom [url]"))
        assertFalse(report.contains("example.com"))
    }

    @Test
    fun `sanitizer scrubs quoted json secrets and compound token names`() {
        val dirty = """{"password":"short-secret","refresh_token":"abc123","client_secret": "xyz789"}"""
        val clean = CrashReporter.sanitize(dirty)
        assertFalse(clean.contains("short-secret"))
        assertFalse(clean.contains("abc123"))
        assertFalse(clean.contains("xyz789"))
        assertTrue(clean.contains("password=[redacted]"))
        assertTrue(clean.contains("refresh_token=[redacted]"))
    }

    @Test
    fun `sanitizer removes unquoted secret values whole including punctuation`() {
        val clean = CrashReporter.sanitize("login failed password=hunter2,blue retrying")
        assertFalse(clean.contains("hunter2"))
        assertFalse(clean.contains("blue"))
        assertTrue(clean.contains("password=[redacted]"))
        assertTrue(clean.contains("retrying"))
    }

    @Test
    fun `oversized report is capped at max bytes with truncation marker`() {
        // Short separated words: a single long letter run would be
        // scrubbed as one token blob and never reach the cap.
        val huge = RuntimeException("word ".repeat(50_000))
        val report = CrashReporter.formatReport(
            nowMs = 1_766_000_000_000L,
            appVersion = "1.0 (1)",
            apiLevel = 34,
            deviceModel = "device",
            threadName = "main",
            error = huge
        )
        assertTrue(report.toByteArray(Charsets.UTF_8).size <= CrashReporter.MAX_REPORT_BYTES)
        assertTrue(report.contains("[truncated]"))
    }

    @Test
    fun `writeReport stores file and rotation caps count keeping newest`() {
        val dir = temp.newFolder("crash-reports")
        repeat(CrashReporter.MAX_REPORTS + 3) { i ->
            val file = CrashReporter.writeReport(
                dir, "main", RuntimeException("crash $i"),
                nowMs = 1_000_000L + i * 1_000L,
                appVersion = "1.0 (1)", apiLevel = 34, deviceModel = "device"
            )
            assertNotNull(file)
            file!!.setLastModified(1_000_000L + i * 1_000L)
        }
        val remaining = CrashReporter.listReportsIn(dir)
        assertEquals(CrashReporter.MAX_REPORTS, remaining.size)
        // Newest (last written) survives; oldest three rotated out.
        assertTrue(remaining.first().readText().contains("crash ${CrashReporter.MAX_REPORTS + 2}"))
        assertFalse(remaining.any { it.readText().contains("crash 0") })
    }

    @Test
    fun `rotation caps total bytes but never deletes the newest`() {
        val dir = temp.newFolder("crash-reports")
        repeat(4) { i ->
            val file = File(dir, "crash-${1_000 + i}.txt")
            file.writeBytes(ByteArray(100_000) { 'a'.code.toByte() })
            file.setLastModified(1_000L + i)
        }
        CrashReporter.rotate(dir, maxReports = 10, maxTotalBytes = 250_000)
        val remaining = CrashReporter.listReportsIn(dir)
        assertEquals(2, remaining.size)
        assertTrue(remaining.sumOf { it.length() } <= 250_000)
        assertEquals("crash-1003.txt", remaining.first().name)

        // A single oversized newest report stays: it is the one being offered.
        val solo = temp.newFolder("solo")
        val big = File(solo, "crash-2000.txt")
        big.writeBytes(ByteArray(300_000) { 'a'.code.toByte() })
        CrashReporter.rotate(solo, maxReports = 5, maxTotalBytes = 250_000)
        assertTrue(big.exists())
    }

    @Test
    fun `handler writes report and chains to previous handler`() {
        val dir = temp.newFolder("crash-reports")
        var chainedThread: Thread? = null
        var chainedError: Throwable? = null
        val previous = Thread.UncaughtExceptionHandler { thread, error ->
            chainedThread = thread
            chainedError = error
        }
        val error = RuntimeException("kaput")
        CrashReporter.handler(dir, previous).uncaughtException(Thread.currentThread(), error)
        assertEquals(Thread.currentThread(), chainedThread)
        assertEquals(error, chainedError)
        val reports = CrashReporter.listReportsIn(dir)
        assertEquals(1, reports.size)
        assertTrue(reports.first().readText().contains("kaput"))
    }

    @Test
    fun `handler still chains when report cannot be written`() {
        // A regular file where the directory should be: writes fail.
        val notADir = temp.newFile("blocked")
        var chained = false
        val previous = Thread.UncaughtExceptionHandler { _, _ -> chained = true }
        CrashReporter.handler(notADir, previous)
            .uncaughtException(Thread.currentThread(), RuntimeException("kaput"))
        assertTrue(chained)
    }

    @Test
    fun `handler without previous handler does not throw`() {
        val dir = temp.newFolder("crash-reports")
        CrashReporter.handler(dir, null)
            .uncaughtException(Thread.currentThread(), RuntimeException("kaput"))
        assertEquals(1, CrashReporter.listReportsIn(dir).size)
    }

    @Test
    fun `writeReport returns null instead of throwing on bad storage`() {
        val notADir = temp.newFile("blocked")
        assertNull(
            CrashReporter.writeReport(
                notADir, "main", RuntimeException("x"), nowMs = 1L,
                appVersion = "1.0 (1)", apiLevel = 34, deviceModel = "device"
            )
        )
    }

    @Test
    fun `two crashes in the same millisecond keep both reports`() {
        val dir = temp.newFolder("crash-reports")
        val first = CrashReporter.writeReport(
            dir, "main", RuntimeException("first"), nowMs = 7_000L,
            appVersion = "1.0 (1)", apiLevel = 34, deviceModel = "device"
        )
        val second = CrashReporter.writeReport(
            dir, "worker", RuntimeException("second"), nowMs = 7_000L,
            appVersion = "1.0 (1)", apiLevel = 34, deviceModel = "device"
        )
        assertNotNull(first)
        assertNotNull(second)
        assertFalse(first == second)
        assertEquals(2, CrashReporter.listReportsIn(dir).size)
        assertTrue(first!!.readText().contains("first"))
        assertTrue(second!!.readText().contains("second"))
    }

    @Test
    fun `deleteReport removes the file`() {
        val dir = temp.newFolder("crash-reports")
        val file = CrashReporter.writeReport(
            dir, "main", RuntimeException("x"), nowMs = 5_000L,
            appVersion = "1.0 (1)", apiLevel = 34, deviceModel = "device"
        )!!
        assertTrue(CrashReporter.deleteReport(file))
        assertFalse(file.exists())
        assertTrue(CrashReporter.listReportsIn(dir).isEmpty())
    }

    @Test
    fun `sanitizer scrubs cookie and authorization headers whole`() {
        val dirty = "headers: Cookie: session=abc123; theme=dark\n" +
            "Set-Cookie: refresh=xyz789; Path=/; HttpOnly\n" +
            "Authorization: Basic dXNlcjpwYXNzd29yZA==\n" +
            "Authorization: Bearer tok-123\n" +
            "retry with Basic dXNlcjpwYXNz and Bearer tok~456"
        val clean = CrashReporter.sanitize(dirty)
        assertFalse(clean.contains("abc123"))
        assertFalse(clean.contains("theme=dark"))
        assertFalse(clean.contains("xyz789"))
        assertFalse(clean.contains("dXNlcjpwYXNzd29yZA"))
        assertFalse(clean.contains("dXNlcjpwYXNz"))
        assertFalse(clean.contains("tok-123"))
        assertFalse(clean.contains("tok~456"))
        assertTrue(clean.contains("Cookie: [redacted]"))
        assertTrue(clean.contains("Set-Cookie: [redacted]"))
        assertTrue(clean.contains("Authorization: [redacted]"))
        assertTrue(clean.contains("Basic [redacted]"))
        assertTrue(clean, clean.contains("Bearer [redacted]"))
    }

    @Test
    fun `sanitizer scrubs uuid phone and bare token query`() {
        val dirty = "user 550e8400-e29b-41d4-a716-446655440000 tel +62 812-3456-7890 " +
            "alt 0812 3456 7890 office (555) 123-4567 " +
            "callback ?access_token=sekrit123&next=/home#refresh_token=sekrit456 " +
            "on 2026-12-21 version 1.3.20 size 12345678"
        val clean = CrashReporter.sanitize(dirty)
        assertFalse(clean.contains("550e8400"))
        assertFalse(clean.contains("812-3456"))
        assertFalse(clean.contains("0812"))
        assertFalse(clean.contains("(555)"))
        assertFalse(clean.contains("sekrit123"))
        assertFalse(clean.contains("sekrit456"))
        assertTrue(clean.contains("[uuid]"))
        assertTrue(clean.contains("[phone]"))
        assertTrue(clean, clean.contains("access_token=[redacted]"))
        // Neighbouring query parameter, date, version and plain
        // numbers are not identifiers and survive.
        assertTrue(clean.contains("next=/home"))
        assertTrue(clean.contains("2026-12-21"))
        assertTrue(clean.contains("1.3.20"))
        assertTrue(clean.contains("12345678"))
    }

    @Test
    fun `secret value starting with redaction marker is still scrubbed`() {
        val marker = "[" + "redacted" + "]"
        val clean = CrashReporter.sanitize("login password=" + marker + "hunter2 retry")
        assertFalse(clean.contains("hunter2"))
        assertTrue(clean.contains("password=" + marker))
        // The exact marker alone (already scrubbed above) is kept.
        val kept = CrashReporter.sanitize("access_token=" + marker + "&next=/home")
        assertTrue(kept, kept.contains("access_token=" + marker))
        assertTrue(kept.contains("next=/home"))
    }

    @Test
    fun `sanitizer scrubs edge forms from the re-check`() {
        // +62 with no separators at all.
        val phone = CrashReporter.sanitize(
            "otp sent to +6281234567890 failed"
        )
        assertFalse(phone.contains("6281234567890"))
        assertTrue(phone.contains("[phone]"))
        // Short +code stays readable.
        assertTrue(
            CrashReporter.sanitize("code +123").contains("+123")
        )

        // session=/session_id=/cookie=/csrf pairs.
        val session = CrashReporter.sanitize(
            "session=abc123session session_id=def456session " +
                "cookie=ghi789cookie csrf_token=jkl012csrf"
        )
        assertFalse(session.contains("abc123session"))
        assertFalse(session.contains("def456session"))
        assertFalse(session.contains("ghi789cookie"))
        assertFalse(session.contains("jkl012csrf"))
        val quoted = CrashReporter.sanitize(
            "{\"session\":\"quoted-session-value\"}"
        )
        assertFalse(quoted.contains("quoted-session-value"))

        // Unencoded Basic user:password: password must not survive.
        val basic = CrashReporter.sanitize(
            "auth Basic alice:s3cret-password failed"
        )
        assertFalse(basic.contains("alice"))
        assertFalse(basic.contains("s3cret-password"))
        assertTrue(basic.contains("Basic [redacted]"))
        // Empty user, spaces in password, and a long password:
        // no tail may survive.
        val basicEdge = CrashReporter.sanitize(
            "auth Basic :s3cret-password\n" +
                "auth Basic alice:correct horse battery staple\n" +
                "auth Basic bob:" + "x".repeat(300)
        )
        assertFalse(basicEdge.contains("s3cret-password"))
        assertFalse(basicEdge.contains("correct horse"))
        assertFalse(basicEdge.contains("battery staple"))
        assertFalse(basicEdge.contains("x".repeat(50)))

        // Hyphenless UUID user id.
        val uuid = CrashReporter.sanitize(
            "user 550e8400e29b41d4a716446655440000 crashed"
        )
        assertFalse(uuid.contains("550e8400e29b41d4a716446655440000"))
        assertTrue(uuid.contains("[uuid]"))
    }
}
