package com.myclivebot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.myclivebot.LocalAppThemeColors
import com.myclivebot.R

internal data class CustomCommandEntry(val title: String, val trigger: String, val response: String)

@Composable
internal fun CustomCommandEditor(
    commands: List<CustomCommandEntry>,
    onCommandsChange: (List<CustomCommandEntry>) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var trigger by remember { mutableStateOf("!") }
    var response by remember { mutableStateOf("") }
    var validation by remember { mutableStateOf("") }
    var editingTrigger by remember { mutableStateOf<String?>(null) }
    val duplicateCommandError = stringResource(R.string.command_duplicate_error)

    fun clearEditor() {
        title = ""
        trigger = "!"
        response = ""
        validation = ""
        editingTrigger = null
    }

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(stringResource(R.string.command_section_title), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = title, onValueChange = { title = it.take(40) },
            label = { Text(stringResource(R.string.command_field_title)) }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, shape = RoundedCornerShape(14.dp)
        )
        OutlinedTextField(
            value = trigger, onValueChange = { trigger = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '!' }.take(25) },
            label = { Text(stringResource(R.string.command_field_trigger)) }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, shape = RoundedCornerShape(14.dp)
        )
        OutlinedTextField(
            value = response, onValueChange = { response = it.take(280) },
            label = { Text(stringResource(R.string.command_field_response)) }, modifier = Modifier.fillMaxWidth(),
            minLines = 2, shape = RoundedCornerShape(14.dp)
        )
        if (validation.isNotBlank()) Text(validation, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = title.isNotBlank() &&
                Regex("^![a-z0-9_]{1,24}$").matches(trigger.trim()) &&
                response.isNotBlank() &&
                (editingTrigger != null || commands.size < 40),
            onClick = {
                val key = trigger.trim()
                val duplicate = commands.any { it.trigger == key && it.trigger != editingTrigger }
                if (duplicate) {
                    validation = duplicateCommandError
                } else {
                    val entry = CustomCommandEntry(title.trim(), key, response.trim())
                    onCommandsChange(commands.filterNot { it.trigger == editingTrigger || it.trigger == key } + entry)
                    clearEditor()
                }
            }
        ) {
            Icon(Icons.Default.Save, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (editingTrigger == null) stringResource(R.string.command_save) else stringResource(R.string.command_save_changes))
        }
        if (editingTrigger != null) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { clearEditor() }
            ) {
                Icon(Icons.Default.Close, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.command_cancel_edit))
            }
        }
        commands.forEach { command ->
            Surface(
                color = Color.White.copy(alpha = .055f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(command.title, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Text(command.trigger, color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                        IconButton(onClick = {
                            title = command.title
                            trigger = command.trigger
                            response = command.response
                            validation = ""
                            editingTrigger = command.trigger
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.command_edit), tint = LocalAppThemeColors.current.secondary)
                        }
                        IconButton(onClick = {
                            if (editingTrigger == command.trigger) clearEditor()
                            onCommandsChange(commands.filterNot { it.trigger == command.trigger })
                        }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.command_delete), tint = LocalAppThemeColors.current.muted)
                        }
                    }
                    Text(command.response, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (commands.isEmpty()) Text(stringResource(R.string.command_empty), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.command_count, commands.size), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
    }
}


@Composable
fun EditableStringList(
    title: String,
    placeholder: String,
    items: List<String>,
    onItemsChange: (List<String>) -> Unit
) {
    var draft by remember(title) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(80) },
                placeholder = { Text(placeholder) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp)
            )
            FilledTonalIconButton(
                enabled = draft.isNotBlank() && items.none { it.equals(draft.trim(), true) },
                onClick = {
                    val value = draft.trim().removePrefix("@").takeIf { it.isNotBlank() } ?: return@FilledTonalIconButton
                    onItemsChange(items + value)
                    draft = ""
                }
            ) { Icon(Icons.Default.Add, contentDescription = stringResource(R.string.command_add)) }
        }
        if (items.isEmpty()) {
            Text(stringResource(R.string.command_list_empty), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { item ->
                    Surface(
                        color = Color.White.copy(alpha = .055f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 5.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(item, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = { onItemsChange(items.filterNot { it == item }) }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_remove_item_accessibility, item), tint = LocalAppThemeColors.current.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}



@Composable
fun SettingSwitch(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.bodyMedium
        )
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            modifier = Modifier.height(34.dp)
        )
    }
}


@Composable
internal fun LiveSettingSwitch(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.bodyMedium
        )
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            modifier = Modifier.height(34.dp),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = Color.White,
                checkedBorderColor = Color.White,
                uncheckedThumbColor = Color(0xFF8E8E93),
                uncheckedTrackColor = Color(0xFF333333),
                uncheckedBorderColor = Color(0xFF333333)
            )
        )
    }
}
