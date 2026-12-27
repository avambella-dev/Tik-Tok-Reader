package com.myclivebot.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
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

/** Offline Pocket TTS voice-cloning engine. sherpa-onnx is its internal runtime. */
class SherpaSpeechEngine(
    context: Context,
    @Suppress("UNUSED_PARAMETER") speakerId: Int = 5,
    volume: Float = 1.0f,
    speed: Float = 1.0f
) : SpeechEngine {
    private data class PlaybackConfig(val volume: Float, val speed: Float)

    private val appContext = context.applicationContext
    private val config = AtomicReference(
        PlaybackConfig(volume.coerceIn(0f, 1f), speed.coerceIn(0.65f, 1.5f))
    )
    private val mutex = Mutex()
    @Volatile private var pocketTts: OfflineTts? = null
    @Volatile private var currentTrack: AudioTrack? = null
    @Volatile private var muted = false

    fun update(@Suppress("UNUSED_PARAMETER") speakerId: Int, volume: Float, speed: Float) {
        val next = PlaybackConfig(volume.coerceIn(0f, 1f), speed.coerceIn(0.65f, 1.5f))
        config.set(next)
        currentTrack?.setVolume(if (muted) 0f else next.volume)
    }

    fun setMuted(value: Boolean) {
        muted = value
        currentTrack?.setVolume(if (value) 0f else config.get().volume)
    }

    @Volatile private var cachedReferenceProfileId: String? = null
    @Volatile private var cachedReferenceSamples: FloatArray? = null

    override suspend fun initialize() {
        mutex.withLock {
            check(SherpaCustomVoiceStore.selectedProfile(appContext) != null) {
                "Crea o selecciona una voz personalizada antes de iniciar el clonador."
            }
            ensurePocketInitialized()
        }
    }

    override suspend fun speak(text: String) {
        if (text.isBlank()) return
        mutex.withLock {
            val current = config.get()
            val customProfile = SherpaCustomVoiceStore.selectedProfile(appContext)
                ?: throw IllegalStateException("Selecciona una voz personalizada para usar el clonador.")
            ensurePocketInitialized()
            val engine = pocketTts
                ?: throw IllegalStateException("Pocket TTS no pudo inicializar el motor de clonación.")
            val reference = referenceSamples(customProfile)
            val generated = withContext(Dispatchers.Default) {
                engine.generateWithConfig(
                    text = text,
                    config = GenerationConfig(
                        speed = current.speed,
                        referenceAudio = reference,
                        referenceSampleRate = SherpaCustomVoiceStore.SAMPLE_RATE,
                        numSteps = 5,
                        extra = mapOf("temperature" to "0.7", "chunk_size" to "15")
                    )
                )
            }
            play(generated.samples, generated.sampleRate, current.volume)
        }
    }

    private suspend fun referenceSamples(profile: SherpaCustomVoiceProfile): FloatArray {
        if (cachedReferenceProfileId == profile.id) {
            cachedReferenceSamples?.let { return it }
        }
        val loaded = withContext(Dispatchers.IO) {
            SherpaCustomVoiceStore.readReferenceSamples(appContext, profile)
        }
        cachedReferenceSamples = loaded
        cachedReferenceProfileId = profile.id
        return loaded
    }

    private suspend fun ensurePocketInitialized() {
        if (pocketTts != null) return
        withContext(Dispatchers.IO) {
            runCatching { tts?.release() }
            tts = null
            check(isPocketModelInstalled(appContext)) {
                "Descarga el modelo Pocket TTS para usar voces personalizadas."
            }
            val directory = pocketModelDirectory(appContext)
            val config = getOfflineTtsConfig(
                modelDir = directory.absolutePath,
                isPocket = true,
                lmFlow = "lm_flow.int8.onnx",
                lmMain = "lm_main.int8.onnx",
                pocketEncoder = "encoder.onnx",
                pocketDecoder = "decoder.int8.onnx",
                textConditioner = "text_conditioner.onnx",
                vocabJson = "vocab.json",
                tokenScoresJson = "token_scores.json",
                numThreads = 2,
                voiceEmbeddingCacheCapacity = 8
            )
            pocketTts = OfflineTts(config = config)
        }
    }

    private suspend fun play(samples: FloatArray, sampleRate: Int, requestedVolume: Float) = withContext(Dispatchers.IO) {
        if (muted || samples.isEmpty()) return@withContext
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuffer > 0) { "El clonador devolvió una frecuencia de audio no compatible." }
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
            check(track.state == AudioTrack.STATE_INITIALIZED) { "No se pudo iniciar el audio del clonador." }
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
                if (written <= 0) throw IOException("Error reproduciendo audio del clonador ($written).")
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
        runCatching { pocketTts?.release() }
        pocketTts = null
        cachedReferenceSamples = null
        cachedReferenceProfileId = null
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
        const val POCKET_MODEL_KEY = "sherpa_pocket_es"
        private const val POCKET_BASE_URL =
            "https://huggingface.co/alejandrocordon/hushfox-pocket-tts-es/resolve/main"
        private val pocketFiles = linkedMapOf(
            "lm_flow.int8.onnx" to (9_962_530L to "bb929fba3fdeec8dd7532229673273b5ea214c88581164e4587ea9ce38f96065"),
            "lm_main.int8.onnx" to (76_341_079L to "6ac12c7e93729bf63262c4c687cc8f475f7218ab41121575bb92a316f77e84c0"),
            "encoder.onnx" to (39_295_448L to "16b8f8c4e809a885188c4d9d6c654086460b19e17e00865ea27b92bec22d69ae"),
            "decoder.int8.onnx" to (22_693_618L to "952e3bb179dcfbcaa50f79a7b133cd94b7c06f50aea108eaa4e8d701197b72ff"),
            "text_conditioner.onnx" to (16_388_343L to "31279075102a6d4d046ce10da36c5916d7fe76a0fa5e69098ee4accdef8d505e"),
            "vocab.json" to (71_300L to "fff363eaaccbd86d0bdfbddbc5cb37bf2d7a806db9f46b883ab8f17a7ca8f4b2"),
            "token_scores.json" to (125_131L to "77ee74a998f592a9e2e36f9529c29d3f479e4f56999efb29b5200beb47c26877")
        )


        fun pocketModelDirectory(context: Context): File =
            File(context.filesDir, "sherpa/pocket-es")

        fun isPocketModelInstalled(context: Context): Boolean {
            val directory = pocketModelDirectory(context)
            return pocketFiles.all { (name, metadata) ->
                File(directory, name).let { it.isFile && it.length() == metadata.first }
            }
        }

        fun isReady(context: Context): Boolean =
            SherpaCustomVoiceStore.selectedProfile(context) != null && isPocketModelInstalled(context)

        suspend fun downloadPocketModel(
            context: Context,
            onProgress: (Int, String) -> Unit = { _, _ -> }
        ) = withContext(Dispatchers.IO) {
            val root = File(context.filesDir, "sherpa")
            check(root.exists() || root.mkdirs()) { "No se pudo preparar el almacenamiento para Pocket TTS." }
            val staging = File(root, "pocket-es.installing")
            val target = pocketModelDirectory(context)
            val backup = File(root, "pocket-es.previous")
            staging.deleteRecursively()
            check(staging.mkdirs()) { "No se pudo crear la carpeta temporal de Pocket TTS." }
            val totalBytes = pocketFiles.values.sumOf { it.first }
            var completedBytes = 0L
            try {
                pocketFiles.forEach { (name, metadata) ->
                    val destination = File(staging, name)
                    downloadPocketFile(name, destination, metadata.first) { downloaded ->
                        val percent = ((completedBytes + downloaded) * 100L / totalBytes).toInt().coerceIn(0, 99)
                        onProgress(percent, "Descargando modelo español · $name")
                    }
                    check(sha256(destination) == metadata.second) {
                        "El archivo $name no superó la verificación SHA-256."
                    }
                    completedBytes += metadata.first
                    onProgress((completedBytes * 100L / totalBytes).toInt().coerceIn(1, 99), "Verificado $name")
                }
                backup.deleteRecursively()
                if (target.exists()) check(target.renameTo(backup)) { "No se pudo respaldar el modelo Pocket TTS anterior." }
                if (!staging.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    throw IOException("No se pudo activar el modelo Pocket TTS.")
                }
                check(isPocketModelInstalled(context)) { "El modelo Pocket TTS no superó la validación final." }
                backup.deleteRecursively()
                onProgress(100, "Pocket TTS español instalado y verificado")
            } finally {
                staging.deleteRecursively()
                if (target.exists()) backup.deleteRecursively()
            }
        }

        private fun downloadPocketFile(
            name: String,
            target: File,
            expectedSize: Long,
            onProgress: (Long) -> Unit
        ) {
            val connection = (URL("$POCKET_BASE_URL/$name").openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 300_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TikTokReader-Android")
            }
            try {
                connection.connect()
                check(connection.responseCode in 200..299) {
                    "Descarga Pocket TTS HTTP ${connection.responseCode} ($name)."
                }
                check(connection.contentLengthLong == expectedSize) {
                    "El tamaño descargado de $name no coincide con el esperado."
                }
                var downloaded = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(target).buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            check(downloaded <= expectedSize) { "El archivo $name supera el tamaño permitido." }
                            output.write(buffer, 0, count)
                            onProgress(downloaded)
                        }
                    }
                }
                check(target.length() == expectedSize) { "La descarga de $name quedó incompleta." }
            } finally {
                connection.disconnect()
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
