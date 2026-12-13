package com.running.tracker

import android.app.Application
import android.os.Build
import com.running.tracker.log.AppLog

class RunningApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        com.running.tracker.settings.Settings.init(this)
        com.running.tracker.friends.Profile.init(this)
        com.running.tracker.friends.Friends.init(this)
        org.maplibre.android.MapLibre.getInstance(this) // map engine (OpenStreetMap)

        // Save crash details to the log before Android shows "Running has stopped".
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { AppLog.writeCrash(thread, error) }
            previousHandler?.uncaughtException(thread, error)
        }

        AppLog.i(
            "App",
            "Started v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) on " +
                "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppLog.i("App", "System asked to free memory (level $level)")
    }
}
