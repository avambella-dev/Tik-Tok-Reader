package com.myclivebot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myclivebot.LocalAppThemeColors
import com.myclivebot.R

data class SettingsCategory(
    val id: String,
    val title: String,
    val description: String,
    val icon: ImageVector
)

@Composable
internal fun SettingsListRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1C1C1C)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value ?: subtitle, color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color(0xFF8E8E93))
    }
}

@Composable
fun SettingsCategoryNavigator(
    selectedSettingsGroup: String?,
    onSelectedSettingsGroupChange: (String?) -> Unit,
    selectedSettingsCategory: String?,
    onSelectedSettingsCategoryChange: (String?) -> Unit,
    showAppearanceSubpage: Boolean,
    onShowAppearanceSubpageChange: (Boolean) -> Unit,
    settingsSearchQuery: String,
    onSettingsSearchQueryChange: (String) -> Unit,
    onOpenHomeConnections: () -> Unit,
    onOpenHomeProfiles: () -> Unit,
    profileCount: Int = 0
) {
    val appTheme = LocalAppThemeColors.current
    val groups = listOf(
        SettingsCategory("voice_reading", "Voz y lectura", "Proveedor de voz y preferencias de lectura LIVE", Icons.Default.RecordVoiceOver),
        SettingsCategory("connections", "Conexiones", "Plataformas conectadas y perfiles guardados", Icons.Default.Forum),
        SettingsCategory("appearance", stringResource(R.string.settings_appearance), stringResource(R.string.settings_appearance_desc), Icons.Default.Palette),
        SettingsCategory("app", stringResource(R.string.settings_app), "Almacenamiento, actualizaciones y diagnóstico", Icons.Default.Settings)
    )

    val childCategories = when (selectedSettingsGroup) {
        "voice_reading" -> listOf(
            SettingsCategory("voice_provider", stringResource(R.string.settings_voice), stringResource(R.string.settings_voice_desc), Icons.Default.RecordVoiceOver),
            SettingsCategory("live", stringResource(R.string.settings_live), stringResource(R.string.settings_live_desc), Icons.Default.Tune)
        )
        "appearance" -> listOf(
            SettingsCategory("display_language", stringResource(R.string.settings_display), stringResource(R.string.settings_display_desc), Icons.Default.Palette)
        )
        "app" -> listOf(
            SettingsCategory("storage", stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_desc), Icons.Default.Storage),
            SettingsCategory("app", stringResource(R.string.settings_app), stringResource(R.string.settings_app_desc), Icons.Default.Settings)
        )
        else -> emptyList()
    }

    val keyboardController = LocalSoftwareKeyboardController.current

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (selectedSettingsCategory == null && selectedSettingsGroup == null) {
            Text(
                stringResource(R.string.settings_title),
                color = Color.White,
                fontSize = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 380) 27.sp else 30.sp,
                fontWeight = FontWeight.Bold
            )
            Surface(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                color = Color(0xFF0F0F0F),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color(0xFF222222))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF8E8E93), modifier = Modifier.size(20.dp))
                    BasicTextField(
                        value = settingsSearchQuery,
                        onValueChange = onSettingsSearchQueryChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                        cursorBrush = SolidColor(Color.White),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (settingsSearchQuery.isBlank()) {
                                    Text(stringResource(R.string.settings_search), color = Color(0xFF8E8E93), fontSize = 15.sp)
                                }
                                innerTextField()
                            }
                        }
                    )
                    if (settingsSearchQuery.isNotBlank()) {
                        IconButton(onClick = {
                            onSettingsSearchQueryChange("")
                            keyboardController?.hide()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_clear_search), tint = Color(0xFF8E8E93))
                        }
                    }
                }
            }
            val filteredGroups = groups.filter {
                settingsSearchQuery.isBlank() ||
                    it.title.contains(settingsSearchQuery, true) ||
                    it.description.contains(settingsSearchQuery, true)
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF0F0F0F),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Color(0xFF222222))
            ) {
                Column {
                    filteredGroups.forEachIndexed { index, group ->
                        SettingsListRow(
                            icon = group.icon,
                            title = group.title,
                            subtitle = group.description,
                            onClick = {
                                onSelectedSettingsGroupChange(group.id)
                                onSelectedSettingsCategoryChange(null)
                                onShowAppearanceSubpageChange(false)
                                onSettingsSearchQueryChange("")
                            }
                        )
                        if (index != filteredGroups.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 62.dp),
                                color = Color(0xFF222222)
                            )
                        }
                    }
                }
            }
            if (filteredGroups.isEmpty()) {
                Text(stringResource(R.string.settings_no_categories), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable {
                        when {
                            selectedSettingsCategory == "display_language" && showAppearanceSubpage ->
                                onShowAppearanceSubpageChange(false)
                            selectedSettingsCategory != null ->
                                onSelectedSettingsCategoryChange(null)
                            else ->
                                onSelectedSettingsGroupChange(null)
                        }
                    },
                    color = Color(0xFF0F0F0F),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF222222))
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.settings_back_categories), tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.settings_label),
                        color = Color(0xFF8E8E93),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        when {
                            selectedSettingsCategory != null -> when (selectedSettingsCategory) {
                                "voice_provider" -> stringResource(R.string.settings_voice)
                                "live" -> stringResource(R.string.settings_live)
                                "display_language" -> stringResource(R.string.settings_display)
                                "storage" -> stringResource(R.string.settings_storage)
                                else -> stringResource(R.string.settings_app)
                            }
                            else -> groups.firstOrNull { it.id == selectedSettingsGroup }?.title.orEmpty()
                        },
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (selectedSettingsCategory == null && selectedSettingsGroup == "connections") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF0F0F0F),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Color(0xFF222222))
                ) {
                    Column {
                        SettingsListRow(
                            icon = Icons.Default.VideoLibrary,
                            title = "Plataformas",
                            subtitle = "TikTok está disponible; otras plataformas próximamente",
                            onClick = onOpenHomeConnections
                        )
                        HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                        SettingsListRow(
                            icon = Icons.Default.Person,
                            title = "Perfiles",
                            subtitle = "Administrar perfiles guardados (máximo 8)",
                            value = "$profileCount de 8",
                            onClick = onOpenHomeProfiles
                        )
                    }
                }
            } else if (selectedSettingsCategory == null && childCategories.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF0F0F0F),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Color(0xFF222222))
                ) {
                    Column {
                        childCategories.forEachIndexed { index, category ->
                            SettingsListRow(
                                icon = category.icon,
                                title = category.title,
                                subtitle = category.description,
                                onClick = {
                                    onSelectedSettingsCategoryChange(category.id)
                                    onShowAppearanceSubpageChange(false)
                                }
                            )
                            if (index != childCategories.lastIndex) {
                                HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                            }
                        }
                    }
                }
            }
        }
    }
}
