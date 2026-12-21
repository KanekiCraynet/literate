package com.literate.novel.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.literate.novel.data.GuestStorage

/**
 * Alarms are cleared on reboot; without this receiver chapter,
 * recommendation and reminder notifications silently stopped
 * until the next manual app launch. Re-arms from the persisted
 * settings, catching up an overdue chapter check shortly after
 * boot instead of a full interval later.
 */
class LiterateBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED &&
            intent?.action != ACTION_QUICKBOOT_POWERON
        ) {
            return
        }
        val appCtx = context.applicationContext
        GuestStorage.init(appCtx)
        LiterateNotificationScheduler.syncSchedule(
            appCtx,
            GuestStorage.loadNotificationSettings(),
            catchUpOverdue = true
        )
    }

    companion object {
        // HTC-style quick boot; harmless where never sent.
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
