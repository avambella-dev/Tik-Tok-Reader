package com.myclivebot

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

class TikTokReaderApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val languageTag = getSharedPreferences("tiklbot_preferences", MODE_PRIVATE)
            .getString("app_language", "es") ?: "es"
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag))
        DiagnosticsLogger.install(this)
    }
}
