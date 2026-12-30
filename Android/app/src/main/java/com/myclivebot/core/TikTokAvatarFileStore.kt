package com.myclivebot.core

import android.graphics.BitmapFactory
import android.util.Log
import com.myclivebot.TikTokReaderApplication
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Persists validated public profile images independently of expiring CDN URLs.
 * Existing files are never replaced unless a complete, decodable image is received.
 */
internal object TikTokAvatarFileStore {
    private const val TAG = "TTFoto"
    private const val MAX_IMAGE_BYTES = 2 * 1024 * 1024

    fun existingFile(username: String): File? {
        val key = safeKey(username) ?: return null
        return File(directory(), "$key.avatar").takeIf { it.isFile && it.length() in 1..MAX_IMAGE_BYTES.toLong() }
    }

    fun downloadAndStore(username: String, url: String): File? {
        val key = safeKey(username) ?: return null
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .header("Referer", "https://www.tiktok.com/")
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .build()
        return try {
            TikTokRequestCoordinator.execute(request) { response ->
                val body = response.body ?: return@execute null
                val mime = body.contentType()?.type?.lowercase().orEmpty()
                if (!response.isSuccessful || mime != "image") {
                    Log.d(TAG, "stage=download result=http_error code=${response.code} mime=${mime.ifBlank { "missing" }}")
                    return@execute null
                }
                val length = body.contentLength()
                if (length > MAX_IMAGE_BYTES) {
                    Log.d(TAG, "stage=download result=too_large")
                    return@execute null
                }
                val bytes = body.byteStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_IMAGE_BYTES) throw IOException("Avatar exceeds size limit")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    Log.d(TAG, "stage=validate result=invalid_image bytes=${bytes.size}")
                    return@execute null
                }
                val dir = directory()
                if (!dir.exists() && !dir.mkdirs()) return@execute null
                val target = File(dir, "$key.avatar")
                val temporary = File.createTempFile("ava-$key-", ".tmp", dir)
                try {
                    temporary.writeBytes(bytes)
                    try {
                        java.nio.file.Files.move(
                            temporary.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE
                        )
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        java.nio.file.Files.move(
                            temporary.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING
                        )
                    }
                } finally {
                    temporary.delete()
                }
                Log.d(TAG, "stage=store result=success bytes=${bytes.size}")
                target
            }
        } catch (error: Exception) {
            Log.d(TAG, "stage=download result=error type=${error.javaClass.simpleName}")
            null
        }
    }

    private fun directory(): File = File(TikTokReaderApplication.appInstance.filesDir, "avatars")

    private fun safeKey(username: String): String? {
        val clean = username.trim().removePrefix("@").substringBefore("/").lowercase()
        return clean.takeIf { it.matches(Regex("[a-z0-9._]{1,24}")) }
    }
}
