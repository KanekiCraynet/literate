package com.literate.novel

import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Pins the permission surface after the SAF audit: avatar/banner/font
 * picking uses OpenDocument and the download folder OpenDocumentTree,
 * so no media/storage permission may come back — neither declared in
 * the app manifest nor merged in from a library. The permissions that
 * stay are each tied to a live feature (see AndroidManifest.xml).
 */
@RunWith(RobolectricTestRunner::class)
class ManifestPermissionTest {

    private fun requestedPermissions(): Set<String> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        return info.requestedPermissions?.toSet().orEmpty()
    }

    @Test
    fun `no media or legacy storage permission is requested`() {
        val permissions = requestedPermissions()
        assertFalse(
            "READ_MEDIA_IMAGES must stay removed; SAF grants per-file access",
            "android.permission.READ_MEDIA_IMAGES" in permissions
        )
        assertFalse(
            "READ_EXTERNAL_STORAGE must stay removed; SAF grants per-file access",
            "android.permission.READ_EXTERNAL_STORAGE" in permissions
        )
        assertFalse(
            "WRITE_EXTERNAL_STORAGE must stay removed; SAF grants per-tree access",
            "android.permission.WRITE_EXTERNAL_STORAGE" in permissions
        )
    }

    @Test
    fun `permissions backing live features stay declared`() {
        val permissions = requestedPermissions()
        // Network catalogs/chapters/sync/updater.
        assertTrue("android.permission.INTERNET" in permissions)
        // Download progress + scheduled reminders.
        assertTrue("android.permission.POST_NOTIFICATIONS" in permissions)
        // Re-arm reminder alarms after reboot.
        assertTrue("android.permission.RECEIVE_BOOT_COMPLETED" in permissions)
        // ResilientHttp validated/captive-portal checks.
        assertTrue("android.permission.ACCESS_NETWORK_STATE" in permissions)
        // WorkManager dataSync foreground downloads.
        assertTrue("android.permission.FOREGROUND_SERVICE" in permissions)
        assertTrue("android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissions)
        // Sideload self-update (AppUpdater installs the signed APK);
        // dropping this is a separate Play-build decision.
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in permissions)
    }
}
