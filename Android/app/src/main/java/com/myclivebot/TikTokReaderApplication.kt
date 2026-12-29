package com.myclivebot

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log

class TikTokReaderApplication : Application() {
    override fun onCreate() {
        StartupTrace.mark("Application.onCreate.begin")
        super.onCreate()
        appContext = applicationContext
        DiagnosticsLogger.install(this)
        StartupTrace.mark("Application.onCreate.complete")
    }

    companion object {
        @Volatile
        lateinit var appContext: Context
            private set
    }
}

/** Lightweight process-relative startup timing, visible in Logcat. */
internal object StartupTrace {
    private const val TAG = "TikTokReaderStartup"
    private val processStartMs = SystemClock.elapsedRealtime()
    @Volatile private var lastMarkMs = processStartMs

    @Synchronized
    fun mark(stage: String) {
        val now = SystemClock.elapsedRealtime()
        val total = now - processStartMs
        val delta = now - lastMarkMs
        lastMarkMs = now
        Log.i(TAG, "$stage | +${total}ms desde proceso | Δ${delta}ms")
    }
}
