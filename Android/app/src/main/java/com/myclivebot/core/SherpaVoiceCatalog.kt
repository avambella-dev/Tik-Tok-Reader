package com.myclivebot.core

import android.content.Context
import java.io.File

/** Preset Supertonic 3 speaker styles. These are synthetic profiles, not celebrity voice replicas. */
data class SherpaVoice(
    val id: Int,
    val name: String,
    val description: String
)

object SherpaVoiceCatalog {
    val voices = listOf(
        SherpaVoice(0, "F1 · Femenina 1", "Perfil femenino · tono claro"),
        SherpaVoice(1, "F2 · Femenina 2", "Perfil femenino · tono expresivo"),
        SherpaVoice(2, "F3 · Femenina 3", "Perfil femenino · tono medio"),
        SherpaVoice(3, "F4 · Femenina 4", "Perfil femenino · tono suave"),
        SherpaVoice(4, "F5 · Femenina 5", "Perfil femenino · tono profundo"),
        SherpaVoice(5, "M1 · Masculina 1", "Perfil masculino · tono medio"),
        SherpaVoice(6, "M2 · Masculina 2", "Perfil masculino · tono claro"),
        SherpaVoice(7, "M3 · Masculina 3", "Perfil masculino · tono expresivo"),
        SherpaVoice(8, "M4 · Masculina 4", "Perfil masculino · tono grave"),
        SherpaVoice(9, "M5 · Masculina 5", "Perfil masculino · tono profundo")
    )

    const val DEFAULT_SPEAKER_ID = 5
    const val MODEL_KEY = "sherpa_supertonic"

    fun find(id: Int): SherpaVoice = voices.firstOrNull { it.id == id } ?: voices.first { it.id == DEFAULT_SPEAKER_ID }
    fun modelDirectory(context: Context): File = File(context.filesDir, "sherpa/supertonic3")
}
