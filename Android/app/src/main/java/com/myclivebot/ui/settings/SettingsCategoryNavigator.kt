package com.myclivebot.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
    val appTheme = LocalAppThemeColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = appTheme.secondary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(value ?: subtitle, color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = appTheme.muted)
    }
}

@Composable
fun SettingsCategoryNavigator(
    selectedSettingsCategory: String?,
    onSelectedSettingsCategoryChange: (String?) -> Unit,
    showAppearanceSubpage: Boolean,
    onShowAppearanceSubpageChange: (Boolean) -> Unit,
    settingsSearchQuery: String,
    onSettingsSearchQueryChange: (String) -> Unit
) {
    val appTheme = LocalAppThemeColors.current
    val categories = listOf(
        SettingsCategory("display_language", stringResource(R.string.settings_display), stringResource(R.string.settings_display_desc), Icons.Default.Palette),
        SettingsCategory("storage", stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_desc), Icons.Default.Storage),
        SettingsCategory("app", stringResource(R.string.settings_app), stringResource(R.string.settings_app_desc), Icons.Default.Settings),
        SettingsCategory("voice_provider", stringResource(R.string.settings_voice), stringResource(R.string.settings_voice_desc), Icons.Default.RecordVoiceOver),
        SettingsCategory("live", stringResource(R.string.settings_live), stringResource(R.string.settings_live_desc), Icons.Default.Forum)
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selectedSettingsCategory == null) {
            Text(
                stringResource(R.string.settings_label),
                color = appTheme.secondary,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = settingsSearchQuery,
                onValueChange = onSettingsSearchQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(15.dp),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.settings_search)) },
                trailingIcon = {
                    if (settingsSearchQuery.isNotBlank()) {
                        IconButton(onClick = { onSettingsSearchQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_clear_search))
                        }
                    }
                }
            )
            val filteredCategories = categories.filter {
                settingsSearchQuery.isBlank() ||
                    it.title.contains(settingsSearchQuery, true) ||
                    it.description.contains(settingsSearchQuery, true)
            }
            filteredCategories.forEach { category ->
                SettingsListRow(
                    icon = category.icon,
                    title = category.title,
                    subtitle = category.description,
                    onClick = {
                        onSelectedSettingsCategoryChange(category.id)
                        onShowAppearanceSubpageChange(false)
                        onSettingsSearchQueryChange("")
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 35.dp),
                    color = Color.White.copy(alpha = .075f)
                )
            }
            if (filteredCategories.isEmpty()) {
                Text(stringResource(R.string.settings_no_categories), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = {
                    if (selectedSettingsCategory == "display_language" && showAppearanceSubpage) {
                        onShowAppearanceSubpageChange(false)
                    } else {
                        onSelectedSettingsCategoryChange(null)
                        onShowAppearanceSubpageChange(false)
                        onSettingsSearchQueryChange("")
                    }
                }) {
                    Icon(
                        Icons.Default.ArrowBack,
                        contentDescription = stringResource(
                            if (showAppearanceSubpage) R.string.settings_back_display
                            else R.string.settings_back_categories
                        )
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_label),
                        color = appTheme.secondary,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (showAppearanceSubpage) stringResource(R.string.settings_appearance)
                        else categories.firstOrNull { it.id == selectedSettingsCategory }?.title.orEmpty(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
