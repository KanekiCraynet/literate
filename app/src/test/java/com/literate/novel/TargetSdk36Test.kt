package com.literate.novel

import android.content.pm.ActivityInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Guards the Android 16 migration: targetSdk 36 turns on enforced
 * edge-to-edge, predictive back by default, and large-screen
 * orientation ignoring. A silent downgrade would change all three
 * behaviours at once, so pin the value the manifest actually ships.
 */
@RunWith(RobolectricTestRunner::class)
class TargetSdk36Test {

    @Test
    fun `app targets Android 16 API 36`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(36, context.applicationInfo.targetSdkVersion)
    }

    @Test
    fun `main activity handles rotation config changes itself`() {
        // Portrait is ignored on large screens at targetSdk 36; the
        // single-activity Compose UI keeps navigation in remember
        // state, so rotation must not recreate the activity.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val info = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, MainActivity::class.java),
            0
        )
        val handled = ActivityInfo.CONFIG_ORIENTATION or
            ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SCREEN_LAYOUT or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
        assertEquals(handled, info.configChanges and handled)
        assertTrue(info.configChanges != 0)
    }
}
