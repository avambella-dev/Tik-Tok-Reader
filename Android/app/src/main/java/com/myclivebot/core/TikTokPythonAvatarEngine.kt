package com.myclivebot.core

import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.myclivebot.TikTokReaderApplication

/** Lazy bridge: Python extracts candidates; Kotlin owns all network and cache work. Python is never started by application startup. */
internal object TikTokPythonAvatarEngine {
    private const val TAG = "TikTokAvatarPython"
    private val lock = Any()

    fun extractAvatarUrls(payload: String): List<String> {
        if (payload.isBlank()) return emptyList()
        return try {
            synchronized(lock) {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(TikTokReaderApplication.appInstance))
                }
                Python.getInstance().getModule("avatar_engine")
                    .callAttr("extract_avatar_urls", payload)
                    .asList()
                    .mapNotNull { value -> value.toString().takeIf { it.isNotBlank() } }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Python extractor unavailable; using native fallback (${error.javaClass.simpleName})")
            emptyList()
        }
    }
}
