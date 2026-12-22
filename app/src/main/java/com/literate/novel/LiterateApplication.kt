package com.literate.novel

import android.app.Application
import android.content.Context
import com.literate.novel.core.network.ResilientHttp
import com.literate.novel.data.CrashReporter
import com.literate.novel.data.translate.VoxNexusModelManager

/**
 * Exists to install local crash reporting before anything else runs:
 * attachBaseContext is the earliest app code Android calls, ahead of
 * activities and WorkManager workers, so their crashes are captured.
 */
class LiterateApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashReporter.install(base)
    }

    override fun onCreate() {
        super.onCreate()
        // Not attachBaseContext: applicationContext is not assigned
        // yet there, so network checks would read a null context.
        ResilientHttp.init(this)
        VoxNexusModelManager.init(this)
    }
}
