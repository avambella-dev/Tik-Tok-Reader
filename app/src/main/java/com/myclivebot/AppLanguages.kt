package com.myclivebot

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

data class AppLanguage(val tag: String, val nativeName: String)

object AppLanguages {
    val supported = listOf(
        AppLanguage("es", "Español"),
        AppLanguage("en", "English"),
        AppLanguage("pt-BR", "Português (Brasil)"),
        AppLanguage("fr", "Français"),
        AppLanguage("de", "Deutsch"),
        AppLanguage("it", "Italiano"),
        AppLanguage("ja", "日本語"),
        AppLanguage("ko", "한국어"),
        AppLanguage("zh-CN", "简体中文"),
        AppLanguage("hi", "हिन्दी"),
        AppLanguage("ar", "العربية")
    )

    fun apply(context: Context, languageTag: String) {
        val supportedTag = supported.firstOrNull { it.tag == languageTag }?.tag ?: "es"
        context.getSharedPreferences("tiklbot_preferences", Context.MODE_PRIVATE)
            .edit()
            .putString("app_language", supportedTag)
            .apply()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(supportedTag))
    }
}
