package com.literate.novel.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Notification "Batal" action for chapter downloads.
 *
 * Routes through [DownloadManager.cancelWorkKey] so the key is
 * marked cancelling before WorkManager cancels the work: an
 * immediate re-download then REPLACEs the cancelling work instead
 * of being swallowed by KEEP, and the observer cannot resurrect
 * the stale RUNNING state. WorkManager's createCancelPendingIntent
 * bypassed that mark (21 Dec 2026 re-check).
 *
 * Not exported: only this app's own notification PendingIntent
 * (sent with this app's identity) can trigger it.
 */
class DownloadCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_WORK_KEY)
            ?.takeIf { it.isNotBlank() } ?: return
        // The process may have been restarted just for this
        // broadcast; DownloadManager needs its context (and the
        // observer) before it can cancel anything.
        DownloadManager.init(context)
        DownloadManager.cancelWorkKey(key)
    }

    companion object {
        const val ACTION_CANCEL_DOWNLOAD =
            "com.literate.novel.action.CANCEL_DOWNLOAD"
        const val EXTRA_WORK_KEY = "work_key"
    }
}
