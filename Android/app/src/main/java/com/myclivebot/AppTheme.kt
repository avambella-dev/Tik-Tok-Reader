package com.myclivebot

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class AppThemeColors(
    val id: String,
    val name: String,
    val description: String,
    val background: Color,
    val panel: Color,
    val primary: Color,
    val secondary: Color,
    val muted: Color,
    val surfaceVariant: Color,
    val glassBorder: Color,
    val gradient: List<Color>
)

object AppThemePresets {
    private val monochrome = AppThemeColors(
        id = "amoled",
        name = "AMOLED",
        description = "Negro puro con controles monocromáticos",
        background = Color.Black,
        panel = Color(0xFF0F0F0F),
        primary = Color.White,
        secondary = Color(0xFFE5E5E5),
        muted = Color(0xFF999999),
        surfaceVariant = Color(0xFF181818),
        glassBorder = Color(0xFF333333),
        gradient = listOf(Color.Black)
    )

    val all = listOf(
        monochrome.copy(id = "obsidian"),
        monochrome.copy(id = "graphite"),
        monochrome.copy(id = "midnight"),
        monochrome.copy(id = "smoke")
    )

    fun byId(id: String): AppThemeColors = all.firstOrNull { it.id == id } ?: all.first()
}

val LocalAppThemeColors = staticCompositionLocalOf { AppThemePresets.all.first() }
