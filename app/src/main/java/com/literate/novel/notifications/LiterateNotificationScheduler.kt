package com.literate.novel.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.literate.novel.data.NotificationSettings
import java.util.Calendar

object LiterateNotificationScheduler {
    private const val REQ_CHAPTERS = 2001
    private const val REQ_RECOMMENDATIONS = 2002
    private const val REQ_REMINDER = 2003

    internal const val CHAPTER_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    internal const val CHAPTER_CATCH_UP_MS = 5L * 60L * 1000L

    private const val PREFS_SCHEDULE = "literate_notif_schedule_v1"
    private const val KEY_CHAPTER_TRIGGER_MS = "chapter_trigger_ms"

    /**
     * Next chapter-check trigger. A stored future trigger is kept:
     * [syncSchedule] runs on every app launch and every alarm, and
     * recomputing `now + 6h` each time postponed the check forever
     * for anyone opening the app more often than every 6 hours.
     * An overdue stored trigger stays due: setAndAllowWhileIdle
     * is inexact, so Android may deliver late, and a launch sync
     * in that window must not replace the pending check with one
     * a full interval later. After boot it catches up a few
     * minutes out (device was off); otherwise the past trigger
     * is re-armed as-is and fires immediately. With no stored
     * trigger the first check is one interval out.
     */
    internal fun nextChapterTriggerMs(
        nowMs: Long,
        storedMs: Long,
        catchUpOverdue: Boolean
    ): Long = when {
        storedMs > nowMs -> storedMs
        storedMs > 0L && catchUpOverdue -> nowMs + CHAPTER_CATCH_UP_MS
        storedMs > 0L -> storedMs
        else -> nowMs + CHAPTER_CHECK_INTERVAL_MS
    }

    /**
     * Re-arm all alarms from [settings]. Alarms do not survive a
     * reboot, so this also runs from the BOOT_COMPLETED receiver
     * ([catchUpOverdue] = true there). [chapterFired] clears the
     * stored chapter trigger first so the next check is one
     * interval after the one that just ran.
     */
    fun syncSchedule(
        context: Context,
        settings: NotificationSettings,
        chapterFired: Boolean = false,
        catchUpOverdue: Boolean = false
    ) {
        val appCtx = context.applicationContext
        LiterateNotificationManager.ensureChannels(appCtx)
        val prefs = appCtx.getSharedPreferences(PREFS_SCHEDULE, Context.MODE_PRIVATE)

        if (!settings.appNotification) {
            prefs.edit().remove(KEY_CHAPTER_TRIGGER_MS).apply()
            cancelAll(appCtx)
            return
        }

        if (settings.newChapter) {
            val stored = if (chapterFired) 0L else prefs.getLong(KEY_CHAPTER_TRIGGER_MS, 0L)
            val triggerAtMs = nextChapterTriggerMs(
                nowMs = System.currentTimeMillis(),
                storedMs = stored,
                catchUpOverdue = catchUpOverdue
            )
            prefs.edit().putLong(KEY_CHAPTER_TRIGGER_MS, triggerAtMs).apply()
            scheduleAt(
                context = appCtx,
                action = LiterateNotificationReceiver.ACTION_CHECK_NEW_CHAPTERS,
                reqCode = REQ_CHAPTERS,
                triggerAtMs = triggerAtMs
            )
        } else {
            prefs.edit().remove(KEY_CHAPTER_TRIGGER_MS).apply()
            cancelAction(appCtx, LiterateNotificationReceiver.ACTION_CHECK_NEW_CHAPTERS, REQ_CHAPTERS)
        }

        if (settings.novelRecommendation) {
            scheduleAt(
                context = appCtx,
                action = LiterateNotificationReceiver.ACTION_RECOMMENDATION,
                reqCode = REQ_RECOMMENDATIONS,
                triggerAtMs = nextDailyMillis(hour = 11, minute = 0)
            )
        } else {
            cancelAction(appCtx, LiterateNotificationReceiver.ACTION_RECOMMENDATION, REQ_RECOMMENDATIONS)
        }

        if (settings.readingReminder) {
            scheduleAt(
                context = appCtx,
                action = LiterateNotificationReceiver.ACTION_READING_REMINDER,
                reqCode = REQ_REMINDER,
                triggerAtMs = nextDailyMillis(hour = 19, minute = 30)
            )
        } else {
            cancelAction(appCtx, LiterateNotificationReceiver.ACTION_READING_REMINDER, REQ_REMINDER)
        }
    }

    fun cancelAll(context: Context) {
        val appCtx = context.applicationContext
        cancelAction(appCtx, LiterateNotificationReceiver.ACTION_CHECK_NEW_CHAPTERS, REQ_CHAPTERS)
        cancelAction(appCtx, LiterateNotificationReceiver.ACTION_RECOMMENDATION, REQ_RECOMMENDATIONS)
        cancelAction(appCtx, LiterateNotificationReceiver.ACTION_READING_REMINDER, REQ_REMINDER)
    }

    private fun nextDailyMillis(hour: Int, minute: Int): Long {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now.timeInMillis + 60_000L) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return target.timeInMillis
    }

    private fun scheduleAt(context: Context, action: String, reqCode: Int, triggerAtMs: Long) {
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, action, reqCode)
        try {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        } catch (_: SecurityException) {
            alarm.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        }
    }

    private fun cancelAction(context: Context, action: String, reqCode: Int) {
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarm.cancel(buildPendingIntent(context, action, reqCode))
    }

    private fun buildPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, LiterateNotificationReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
