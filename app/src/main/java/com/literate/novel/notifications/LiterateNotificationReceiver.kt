package com.literate.novel.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.literate.novel.data.GuestStorage

/**
 * Alarm entry point for scheduled notification checks. The checks
 * themselves run in [LiterateNotificationWorker]: the chapter
 * check can take up to 4 sequential provider fetches at 15 s
 * timeout each, far past the ~10 s broadcast window goAsync()
 * allows, so doing the work here risked the process being killed
 * mid-check. This receiver only re-arms the alarm chain (cheap
 * prefs + AlarmManager calls, so the schedule survives even if
 * the worker then waits on its network constraint) and enqueues
 * unique work; the worker does every check.
 */
class LiterateNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_CHECK_NEW_CHAPTERS = "com.literate.novel.action.CHECK_NEW_CHAPTERS"
        const val ACTION_RECOMMENDATION = "com.literate.novel.action.RECOMMENDATION"
        const val ACTION_READING_REMINDER = "com.literate.novel.action.READING_REMINDER"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_CHECK_NEW_CHAPTERS &&
            action != ACTION_RECOMMENDATION &&
            action != ACTION_READING_REMINDER
        ) {
            return
        }
        val appCtx = context.applicationContext
        GuestStorage.init(appCtx)
        val settings = GuestStorage.loadNotificationSettings()
        LiterateNotificationScheduler.syncSchedule(
            appCtx, settings,
            chapterFired = action == ACTION_CHECK_NEW_CHAPTERS
        )
        if (!settings.appNotification) return
        LiterateNotificationWorker.enqueue(appCtx, action)
    }
}
