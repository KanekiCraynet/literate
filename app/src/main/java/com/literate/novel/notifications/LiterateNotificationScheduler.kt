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

    private const val CHAPTER_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun syncSchedule(context: Context, settings: NotificationSettings) {
        val appCtx = context.applicationContext
        LiterateNotificationManager.ensureChannels(appCtx)

        if (!settings.appNotification) {
            cancelAll(appCtx)
            return
        }

        if (settings.newChapter) {
            scheduleAt(
                context = appCtx,
                action = LiterateNotificationReceiver.ACTION_CHECK_NEW_CHAPTERS,
                reqCode = REQ_CHAPTERS,
                triggerAtMs = System.currentTimeMillis() + CHAPTER_CHECK_INTERVAL_MS
            )
        } else {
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
