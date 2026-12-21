package com.literate.novel

import android.app.Application
import android.content.Context
import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.data.CrashReporter

/**
 * Exists to install local crash reporting before anything else runs:
 * attachBaseContext is the earliest app code Android calls, ahead of
 * activities and WorkManager workers, so their crashes are captured.
 */
class LiterateApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashReporter.install(base)
        ResilientHttp.init(base)
    }
}
