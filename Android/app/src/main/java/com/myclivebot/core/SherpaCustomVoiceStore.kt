package com.myclivebot.core

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SherpaCustomVoiceProfile(
    val id: String,
    val name: String,
    val relativePath: String
)

/**
 * Stores user-authorized voice samples privately on-device.
 * Samples are normalized to mono, 24 kHz, PCM16 WAV for Pocket TTS.
 */
object SherpaCustomVoiceStore {
    const val SAMPLE_RATE = 24_000
    private const val PREFS = "tiklbot_preferences"
    private const val PROFILES_KEY = "sherpa_custom_voice_profiles"
    private const val SELECTED_KEY = "sherpa_custom_voice_selected_id"
    private const val MAX_SAMPLE_SECONDS = 20
    private const val MIN_SAMPLE_SECONDS = 3

    fun list(context: Context): List<SherpaCustomVoiceProfile> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PROFILES_KEY, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val path = item.optString("path").takeIf { it.startsWith("sherpa/custom-voices/") } ?: return@mapNotNull null
                val file = File(context.filesDir, path)
                if (!file.isFile || file.length() < 48L) null else SherpaCustomVoiceProfile(id, name, path)
            }
        }.getOrDefault(emptyList())
    }

    fun selectedId(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(SELECTED_KEY, null)

    fun selectedProfile(context: Context): SherpaCustomVoiceProfile? {
        val id = selectedId(context) ?: return null
        return list(context).firstOrNull { it.id == id }
    }

    fun select(context: Context, id: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (id.isNullOrBlank()) remove(SELECTED_KEY) else putString(SELECTED_KEY, id)
        }.apply()
    }

    suspend fun importSample(
        context: Context,
        uri: Uri,
        displayName: String
    ): SherpaCustomVoiceProfile = withContext(Dispatchers.IO) {
        val samples = decodeToMono(context.applicationContext, uri)
        val duration = samples.size.toDouble() / SAMPLE_RATE
        require(duration >= MIN_SAMPLE_SECONDS) {
            "El audio debe contener al menos 3 segundos de voz clara."
        }
        require(duration <= MAX_SAMPLE_SECONDS) {
            "El audio supera los 20 segundos. Recorta la muestra e inténtalo de nuevo."
        }

        val id = UUID.randomUUID().toString()
        val relative = "sherpa/custom-voices/$id/reference.wav"
        val output = File(context.filesDir, relative)
        check(output.parentFile?.mkdirs() == true || output.parentFile?.isDirectory == true) {
            "No se pudo preparar el almacenamiento de la voz."
        }
        writePcm16Wav(output, samples)

        val safeName = displayName.trim().take(40).ifBlank { "Voz personalizada" }
        val profile = SherpaCustomVoiceProfile(id, safeName, relative)
        val profiles = list(context).toMutableList().apply { add(profile) }
        saveProfiles(context, profiles)
        select(context, id)
        profile
    }

    fun delete(context: Context, id: String) {
        val existing = list(context)
        val target = existing.firstOrNull { it.id == id } ?: return
        File(context.filesDir, target.relativePath).parentFile?.deleteRecursively()
        saveProfiles(context, existing.filterNot { it.id == id })
        if (selectedId(context) == id) select(context, null)
    }

    fun readReferenceSamples(context: Context, profile: SherpaCustomVoiceProfile): FloatArray {
        val file = File(context.filesDir, profile.relativePath)
        require(file.isFile && file.length() in 48L..(SAMPLE_RATE.toLong() * MAX_SAMPLE_SECONDS * 2L + 44L)) {
            "La muestra de voz personalizada no está disponible o supera el límite."
        }
        val bytes = file.readBytes()
        require(bytes.size >= 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") {
            "El archivo de voz personalizado no es WAV válido."
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataLength = 0
        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buffer.getInt(offset + 4).toLong().coerceAtLeast(0L)
            val start = offset + 8
            if (start.toLong() + chunkSize > bytes.size) break
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize >= 16) {
                        channels = buffer.getShort(start + 2).toInt() and 0xffff
                        sampleRate = buffer.getInt(start + 4)
                        bitsPerSample = buffer.getShort(start + 14).toInt() and 0xffff
                    }
                }
                "data" -> {
                    dataOffset = start
                    dataLength = chunkSize.toInt()
                    break
                }
            }
            offset = start + chunkSize.toInt() + (chunkSize.toInt() and 1)
        }
        require(sampleRate == SAMPLE_RATE && channels == 1 && bitsPerSample == 16 && dataOffset >= 0) {
            "La muestra guardada no tiene el formato PCM esperado."
        }
        val count = dataLength / 2
        require(count >= SAMPLE_RATE * MIN_SAMPLE_SECONDS && count <= SAMPLE_RATE * MAX_SAMPLE_SECONDS) {
            "La duración de la muestra de voz no es válida."
        }
        val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply {
            position(dataOffset)
            limit(dataOffset + count * 2)
        }
        return FloatArray(count) { pcm.getShort() / 32768f }
    }

    private fun saveProfiles(context: Context, profiles: List<SherpaCustomVoiceProfile>) {
        val array = JSONArray()
        profiles.forEach { profile ->
            array.put(JSONObject().put("id", profile.id).put("name", profile.name).put("path", profile.relativePath))
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(PROFILES_KEY, array.toString()).apply()
    }

    private fun decodeToMono(context: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("El archivo no contiene una pista de audio compatible.")
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("No se pudo identificar el formato del audio.")
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var inputEnded = false
            var outputEnded = false
            var outputFormat: MediaFormat? = null
            var sourceRate = 0
            var sourceChannels = 0
            val mono = ArrayList<Float>(SAMPLE_RATE * 10)
            val info = MediaCodec.BufferInfo()
            var idleLoops = 0

            while (!outputEnded) {
                var madeProgress = false
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("No se pudo leer el audio de entrada.")
                        inputBuffer.clear()
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        madeProgress = true
                    }
                }

                val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = decoder.outputFormat
                        outputFormat = format
                        sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        madeProgress = true
                    }
                    outputIndex >= 0 -> {
                        if (info.size > 0) {
                            val format = outputFormat ?: decoder.outputFormat
                            sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else AudioFormat.ENCODING_PCM_16BIT
                            val output = decoder.getOutputBuffer(outputIndex)
                                ?: throw IllegalStateException("No se pudo decodificar la muestra de audio.")
                            output.position(info.offset)
                            output.limit(info.offset + info.size)
                            val decoded = when (encoding) {
                                AudioFormat.ENCODING_PCM_16BIT -> {
                                    val pcm = output.slice().order(ByteOrder.LITTLE_ENDIAN)
                                    FloatArray(info.size / 2) { pcm.getShort() / 32768f }
                                }
                                AudioFormat.ENCODING_PCM_FLOAT -> {
                                    val pcm = output.slice().order(ByteOrder.LITTLE_ENDIAN)
                                    FloatArray(info.size / 4) { pcm.getFloat().coerceIn(-1f, 1f) }
                                }
                                AudioFormat.ENCODING_PCM_8BIT -> {
                                    val pcm = output.slice()
                                    FloatArray(info.size) { ((pcm.get().toInt() and 0xff) - 128) / 128f }
                                }
                                else -> throw IllegalArgumentException("El decodificador produjo un formato PCM no compatible.")
                            }
                            require(sourceRate in 8_000..96_000 && sourceChannels in 1..8) {
                                "La frecuencia o el número de canales del audio no es compatible."
                            }
                            val frames = decoded.size / sourceChannels
                            for (frame in 0 until frames) {
                                var sum = 0f
                                for (channel in 0 until sourceChannels) sum += decoded[frame * sourceChannels + channel]
                                mono.add((sum / sourceChannels).coerceIn(-1f, 1f))
                            }
                            require(mono.size <= sourceRate * MAX_SAMPLE_SECONDS) {
                                "El audio supera los 20 segundos permitidos. Recorta la muestra."
                            }
                        }
                        outputEnded = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                        madeProgress = true
                    }
                }
                if (madeProgress) idleLoops = 0 else {
                    idleLoops++
                    if (idleLoops > 3000) throw IllegalStateException("La decodificación del audio tardó demasiado.")
                }
            }

            require(sourceRate > 0 && mono.isNotEmpty()) {
                "No se pudo extraer voz del archivo seleccionado."
            }
            return resample(mono.toFloatArray(), sourceRate, SAMPLE_RATE)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resample(input: FloatArray, inputRate: Int, outputRate: Int): FloatArray {
        if (inputRate == outputRate) return input
        val outputSize = (input.size.toLong() * outputRate / inputRate).toInt()
        require(outputSize > 0 && outputSize <= outputRate * MAX_SAMPLE_SECONDS) {
            "La duración de la muestra de voz no es válida."
        }
        return FloatArray(outputSize) { index ->
            val sourcePosition = index.toDouble() * inputRate / outputRate
            val left = floor(sourcePosition).toInt().coerceIn(0, input.lastIndex)
            val right = (left + 1).coerceAtMost(input.lastIndex)
            val fraction = (sourcePosition - left).toFloat()
            (input[left] * (1f - fraction) + input[right] * fraction).coerceIn(-1f, 1f)
        }
    }

    private fun writePcm16Wav(file: File, samples: FloatArray) {
        val dataSize = samples.size * 2
        FileOutputStream(file).use { output ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1)
            header.putShort(1)
            header.putInt(SAMPLE_RATE)
            header.putInt(SAMPLE_RATE * 2)
            header.putShort(2)
            header.putShort(16)
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataSize)
            output.write(header.array())
            val pcm = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { sample ->
                if (pcm.remaining() < 2) {
                    output.write(pcm.array(), 0, pcm.position())
                    pcm.clear()
                }
                pcm.putShort((sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            if (pcm.position() > 0) output.write(pcm.array(), 0, pcm.position())
        }
    }
}
