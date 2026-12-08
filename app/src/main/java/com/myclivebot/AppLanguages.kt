package com.myclivebot

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

data class AppLanguage(val tag: String, val nativeName: String)

object AppLanguages {
    private const val PREFERENCES_NAME = "tiklbot_preferences"
    private const val LANGUAGE_KEY = "app_language"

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

    /**
     * Applies the saved locale to the Activity base context. This keeps
     * Compose stringResource() and Android resources in sync on every API level.
     */
    fun wrapContext(base: Context): Context {
        val languageTag = base.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(LANGUAGE_KEY, "es")
            .orEmpty()
            .ifBlank { "es" }
        val locale = Locale.forLanguageTag(languageTag)
        val configuration = Configuration(base.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        return base.createConfigurationContext(configuration)
    }

    fun apply(context: Context, languageTag: String) {
        val supportedTag = supported.firstOrNull { it.tag == languageTag }?.tag ?: "es"
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(LANGUAGE_KEY, supportedTag)
            .apply()

        // Android 13+ recreates the Activity when the system app locale changes.
        // Older Android versions use our wrapped Activity context and need an explicit recreate.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            if (localeManager != null) {
                localeManager.applicationLocales = LocaleList.forLanguageTags(supportedTag)
            } else {
                context.findActivity()?.recreate()
            }
        } else {
            context.findActivity()?.recreate()
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
