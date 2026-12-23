package com.literate.novel.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.literate.novel.MainActivity
import com.literate.novel.R
import com.literate.novel.data.NotificationSettings
import java.util.Calendar
import com.literate.novel.data.AppLog

object LiterateNotificationManager {
    const val CHANNEL_CHAPTERS = "literate_chapters"
    const val CHANNEL_RECOMMENDATIONS = "literate_recommendations"
    const val CHANNEL_REMINDERS = "literate_reminders"
    const val CHANNEL_UPDATES = "literate_updates"

    private const val NOTIF_ID_CHAPTER = 1001
    private const val NOTIF_ID_RECOMMENDATION = 1002
    private const val NOTIF_ID_REMINDER = 1003
    private const val NOTIF_ID_UPDATE = 1004
    private const val PREFS_STATE = "literate_notif_state_v1"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_CHAPTERS,
                "Chapter Baru",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pemberitahuan saat ada chapter baru pada novel di perpustakaanmu."
            },
            NotificationChannel(
                CHANNEL_RECOMMENDATIONS,
                "Rekomendasi Novel",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Rekomendasi novel pilihan sesuai genre favoritmu."
            },
            NotificationChannel(
                CHANNEL_REMINDERS,
                "Pengingat Membaca",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pengingat harian untuk melanjutkan bacaanmu."
            },
            NotificationChannel(
                CHANNEL_UPDATES,
                "Pembaruan Aplikasi",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pemberitahuan ketika versi baru LITERATE tersedia."
            }
        )
        channels.forEach { manager.createNotificationChannel(it) }
    }

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun isInQuietTime(settings: NotificationSettings, now: Calendar = Calendar.getInstance()): Boolean {
        if (!settings.quietTimeEnabled) return false
        val nums = Regex("""(\d{1,2})[.:](\d{2})""")
            .findAll(settings.quietTimeRange)
            .map { m ->
                val h = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 0
                val min = m.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                h * 60 + min
            }
            .toList()
        if (nums.size < 2) return false
        val start = nums[0]
        val end = nums[1]
        val cur = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return if (start <= end) {
            cur in start until end
        } else {
            cur >= start || cur < end
        }
    }

    fun showNewChapterNotification(context: Context, title: String, addedCount: Int) {
        val text = if (addedCount > 1) {
            "$addedCount chapter baru tersedia di $title"
        } else {
            "Chapter baru tersedia di $title"
        }
        postNotification(
            context = context,
            channelId = CHANNEL_CHAPTERS,
            notifId = NOTIF_ID_CHAPTER,
            title = "Chapter Baru!",
            body = text
        )
    }

    fun showRecommendationNotification(context: Context, novelTitle: String, genre: String?) {
        val body = if (!genre.isNullOrBlank()) {
            "Coba baca \"$novelTitle\" ($genre) — cocok dengan seleramu."
        } else {
            "Coba baca \"$novelTitle\" hari ini di Literate."
        }
        postNotification(
            context = context,
            channelId = CHANNEL_RECOMMENDATIONS,
            notifId = NOTIF_ID_RECOMMENDATION,
            title = "Rekomendasi Novel Untukmu",
            body = body
        )
    }

    fun showReadingReminderNotification(context: Context, lastNovelTitle: String?) {
        val body = if (!lastNovelTitle.isNullOrBlank()) {
            "Lanjutkan membaca \"$lastNovelTitle\" sebelum terlewat."
        } else {
            "Luangkan waktu sejenak untuk melanjutkan ceritamu hari ini."
        }
        postNotification(
            context = context,
            channelId = CHANNEL_REMINDERS,
            notifId = NOTIF_ID_REMINDER,
            title = "Waktunya Membaca",
            body = body
        )
    }

    fun showUpdateAvailableNotification(context: Context, versionName: String) {
        val appCtx = context.applicationContext
        com.literate.novel.data.GuestStorage.init(appCtx)
        val settings = com.literate.novel.data.GuestStorage.loadNotificationSettings()
        if (!settings.appNotification || !settings.appUpdate || isInQuietTime(settings) || !hasPermission(appCtx)) return

        val prefs = appCtx.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        val lastVer = prefs.getString("last_notified_update_version", "")
        if (lastVer == versionName) return
        prefs.edit().putString("last_notified_update_version", versionName).apply()

        postNotification(
            context = appCtx,
            channelId = CHANNEL_UPDATES,
            notifId = NOTIF_ID_UPDATE,
            title = "Update LITERATE Tersedia",
            body = "Versi terbaru v$versionName siap diunduh."
        )
    }

    private fun postNotification(
        context: Context,
        channelId: String,
        notifId: Int,
        title: String,
        body: String
    ) {
        ensureChannels(context)
        if (!hasPermission(context)) return

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notifId, notif)
        } catch (e: SecurityException) {
            AppLog.swallowed("LiterateNotificationManager", e)
        }
    }
}
