package com.literate.novel.notifications

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests (21 Dec 2026 review): notification alarms died
 * at reboot (no BOOT_COMPLETED receiver) and the chapter check
 * was postponed 6 hours on every app launch, so it could never
 * fire for a frequent user.
 */
@RunWith(RobolectricTestRunner::class)
class NotificationSchedulerTest {

    private val hour = 60L * 60L * 1000L

    @Test
    fun `stored future chapter trigger survives repeated sync`() {
        val now = 1_000_000_000L
        val stored = now + 2 * hour
        // Launch sync and boot sync both keep the stored trigger.
        assertEquals(
            stored,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, stored, false)
        )
        assertEquals(
            stored,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, stored, true)
        )
    }

    @Test
    fun `first chapter check is one interval out`() {
        val now = 1_000_000_000L
        assertEquals(
            now + LiterateNotificationScheduler.CHAPTER_CHECK_INTERVAL_MS,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, 0L, false)
        )
        assertEquals(
            now + LiterateNotificationScheduler.CHAPTER_CHECK_INTERVAL_MS,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, 0L, true)
        )
    }

    @Test
    fun `overdue chapter check stays due and catches up after boot`() {
        val now = 1_000_000_000L
        val overdue = now - 3 * hour
        assertEquals(
            now + LiterateNotificationScheduler.CHAPTER_CATCH_UP_MS,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, overdue, true)
        )
        // A launch sync while Android is delivering the alarm
        // late keeps the check due instead of postponing it a
        // full interval; re-arming a past trigger fires at once.
        assertEquals(
            overdue,
            LiterateNotificationScheduler.nextChapterTriggerMs(now, overdue, false)
        )
    }

    @Test
    fun `boot receiver is exported and permission requested`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getReceiverInfo(
            ComponentName(context, LiterateBootReceiver::class.java), 0
        )
        assertTrue(info.exported)
        val pkg = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_PERMISSIONS
        )
        assertTrue(
            pkg.requestedPermissions?.contains(
                android.Manifest.permission.RECEIVE_BOOT_COMPLETED
            ) == true
        )
    }
}
