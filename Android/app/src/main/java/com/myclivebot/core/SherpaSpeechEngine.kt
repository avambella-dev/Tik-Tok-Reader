package com.myclivebot.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** Offline Supertonic 3 provider running through sherpa-onnx. */
class SherpaSpeechEngine(
    context: Context,
    speakerId: Int = SherpaVoiceCatalog.DEFAULT_SPEAKER_ID,
    volume: Float = 1.0f,
    speed: Float = 1.0f
) : SpeechEngine {
    private data class PlaybackConfig(val speakerId: Int, val volume: Float, val speed: Float)

    private val appContext = context.applicationContext
    private val config = AtomicReference(
        PlaybackConfig(speakerId.coerceIn(0, 9), volume.coerceIn(0f, 1f), speed.coerceIn(0.65f, 1.5f))
    )
    private val mutex = Mutex()
    @Volatile private var tts: OfflineTts? = null
    @Volatile private var currentTrack: AudioTrack? = null
    @Volatile private var muted = false

    fun update(speakerId: Int, volume: Float, speed: Float) {
        val next = PlaybackConfig(speakerId.coerceIn(0, 9), volume.coerceIn(0f, 1f), speed.coerceIn(0.65f, 1.5f))
        config.set(next)
        currentTrack?.setVolume(if (muted) 0f else next.volume)
    }

    fun setMuted(value: Boolean) {
        muted = value
        currentTrack?.setVolume(if (value) 0f else config.get().volume)
    }

    override suspend fun initialize() {
        mutex.withLock { ensureInitialized() }
    }

    override suspend fun speak(text: String) {
        if (text.isBlank()) return
        mutex.withLock {
            ensureInitialized()
            val current = config.get()
            val engine = tts ?: throw IllegalStateException("Sherpa AI no pudo inicializar el modelo.")
            val generated = withContext(Dispatchers.Default) {
                engine.generateWithConfig(
                    text = text,
                    config = GenerationConfig(
                        sid = current.speakerId,
                        speed = current.speed,
                        extra = mapOf("lang" to "es")
                    )
                )
            }
            play(generated.samples, generated.sampleRate, current.volume)
        }
    }

    private suspend fun ensureInitialized() {
        if (tts != null) return
        withContext(Dispatchers.IO) {
            check(isModelInstalled(appContext)) {
                "Descarga el modelo Sherpa AI desde Ajustes antes de usar este proveedor."
            }
            val directory = SherpaVoiceCatalog.modelDirectory(appContext)
            val config = getOfflineTtsConfig(
                modelDir = directory.absolutePath,
                isSupertonic = true,
                durationPredictor = "duration_predictor.int8.onnx",
                textEncoder = "text_encoder.int8.onnx",
                vectorEstimator = "vector_estimator.int8.onnx",
                supertonicVocoder = "vocoder.int8.onnx",
                ttsJson = "tts.json",
                unicodeIndexer = "unicode_indexer.bin",
                voiceStyle = "voice.bin",
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            )
            tts = OfflineTts(config = config)
        }
    }

    private suspend fun play(samples: FloatArray, sampleRate: Int, requestedVolume: Float) = withContext(Dispatchers.IO) {
        if (muted || samples.isEmpty()) return@withContext
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuffer > 0) { "Sherpa AI devolvió una frecuencia de audio no compatible." }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        currentTrack = track
        try {
            track.setVolume(if (muted) 0f else requestedVolume.coerceIn(0f, 1f))
            check(track.state == AudioTrack.STATE_INITIALIZED) { "No se pudo iniciar el reproductor de Sherpa AI." }
            track.play()
            val pcm = ShortArray(4096)
            var offset = 0
            while (offset < samples.size) {
                currentCoroutineContext().ensureActive()
                if (currentTrack !== track) break
                val count = minOf(pcm.size, samples.size - offset)
                for (index in 0 until count) {
                    pcm[index] = (samples[offset + index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                val written = track.write(pcm, 0, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) throw IOException("Error reproduciendo audio Sherpa AI ($written).")
                offset += written
            }
        } finally {
            if (currentTrack === track) currentTrack = null
            runCatching { track.stop() }
            track.release()
        }
    }

    override suspend fun stop() {
        currentTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        currentTrack = null
    }

    fun release() {
        stopTrack()
        runCatching { tts?.release() }
        tts = null
    }

    private fun stopTrack() {
        currentTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        currentTrack = null
    }

    companion object {
        private const val ARCHIVE_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"
        private const val MAX_ARCHIVE_BYTES = 200L * 1024L * 1024L
        private val expectedHashes = mapOf(
            "duration_predictor.int8.onnx" to "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
            "text_encoder.int8.onnx" to "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
            "vector_estimator.int8.onnx" to "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd",
            "vocoder.int8.onnx" to "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152",
            "voice.bin" to "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8",
            "unicode_indexer.bin" to "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30",
            "tts.json" to "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"
        )

        fun isModelInstalled(context: Context): Boolean {
            val directory = SherpaVoiceCatalog.modelDirectory(context)
            return expectedHashes.keys.all { name ->
                File(directory, name).let { it.isFile && it.length() > 100L }
            }
        }

        suspend fun downloadModel(
            context: Context,
            onProgress: (Int, String) -> Unit = { _, _ -> }
        ) = withContext(Dispatchers.IO) {
            val root = File(context.filesDir, "sherpa")
            check(root.exists() || root.mkdirs()) { "No se pudo preparar el almacenamiento para Sherpa AI." }
            val archive = File(root, "supertonic3.tar.bz2.part")
            val staging = File(root, "supertonic3.installing")
            val target = SherpaVoiceCatalog.modelDirectory(context)
            val backup = File(root, "supertonic3.previous")
            staging.deleteRecursively()
            check(staging.mkdirs()) { "No se pudo crear la carpeta temporal de Sherpa AI." }
            try {
                downloadArchive(archive) { percent -> onProgress(percent, "Descargando modelo Sherpa AI") }
                onProgress(0, "Verificando e instalando modelo")
                extractAndVerify(archive, staging) { percent ->
                    onProgress(percent, "Verificando archivos del modelo")
                }
                backup.deleteRecursively()
                if (target.exists()) check(target.renameTo(backup)) { "No se pudo respaldar el modelo anterior." }
                if (!staging.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    throw IOException("No se pudo activar el modelo Sherpa AI.")
                }
                backup.deleteRecursively()
                check(isModelInstalled(context)) { "El modelo Sherpa AI no superó la validación final." }
                onProgress(100, "Modelo Sherpa AI instalado y verificado")
            } finally {
                archive.delete()
                staging.deleteRecursively()
                if (target.exists()) backup.deleteRecursively()
            }
        }

        private fun downloadArchive(target: File, onProgress: (Int) -> Unit) {
            val connection = (URL(ARCHIVE_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 300_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TikTokReader-Android")
            }
            try {
                connection.connect()
                check(connection.responseCode in 200..299) { "Descarga Sherpa AI HTTP ${connection.responseCode}." }
                val total = connection.contentLengthLong
                check(total > 0L && total <= MAX_ARCHIVE_BYTES) { "El tamaño del paquete Sherpa AI no es válido." }
                var downloaded = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(target).buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            check(downloaded <= MAX_ARCHIVE_BYTES) { "El paquete Sherpa AI supera el límite permitido." }
                            output.write(buffer, 0, count)
                            onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 99))
                        }
                    }
                }
                check(target.length() == total) { "La descarga del modelo Sherpa AI quedó incompleta." }
            } finally {
                connection.disconnect()
            }
        }

        private fun extractAndVerify(archive: File, destination: File, onProgress: (Int) -> Unit) {
            val found = HashSet<String>()
            TarArchiveInputStream(
                BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
            ).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    val name = entry.name.substringAfterLast('/')
                    if (entry.isFile && name in expectedHashes) {
                        val output = File(destination, name)
                        FileOutputStream(output).buffered().use { tar.copyTo(it, 64 * 1024) }
                        found.add(name)
                        onProgress((found.size * 90 / expectedHashes.size).coerceIn(1, 90))
                    }
                    entry = tar.nextEntry
                }
            }
            check(found == expectedHashes.keys) { "El paquete Sherpa AI no contiene todos los archivos requeridos." }
            expectedHashes.forEach { (name, expected) ->
                check(sha256(File(destination, name)) == expected) {
                    "El archivo $name no coincide con su SHA-256 oficial."
                }
            }
        }

        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
