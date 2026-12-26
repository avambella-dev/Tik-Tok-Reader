package com.myclivebot

import android.app.Application

class TikTokReaderApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagnosticsLogger.install(this)
    }
}
