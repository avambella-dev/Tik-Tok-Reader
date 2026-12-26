package com.myclivebot.ui.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.myclivebot.LiveHistoryRecord
import com.myclivebot.R
import com.myclivebot.core.LiveSessionStatsSnapshot
import com.myclivebot.core.ReaderSettings
import com.myclivebot.LocalAppThemeColors
import com.myclivebot.ui.components.GlassCard
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PanelScreen(
    liveStats: LiveSessionStatsSnapshot,
    liveHistory: List<LiveHistoryRecord>,
    showPanelHistory: Boolean,
    onPanelHistoryChange: (Boolean) -> Unit,
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    voiceMuted: Boolean,
    onToggleMuted: () -> Unit,
    selectedProviderReady: Boolean,
    downloading: Boolean,
    buildReaderSettings: () -> ReaderSettings,
    onTestVoice: (ReaderSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val appTheme = LocalAppThemeColors.current
    Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Default.Tune, contentDescription = null, tint = appTheme.secondary, modifier = Modifier.size(24.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.settings_panel_title), color = appTheme.secondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text(stringResource(R.string.settings_panel_desc), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FilterChip(
                                    selected = !showPanelHistory,
                                    onClick = { onPanelHistoryChange(false) },
                                    label = { Text("En vivo") },
                                    leadingIcon = { Icon(Icons.Default.GraphicEq, null) }
                                )
                                FilterChip(
                                    selected = showPanelHistory,
                                    onClick = { onPanelHistoryChange(true) },
                                    label = { Text("Historial") },
                                    leadingIcon = { Icon(Icons.Default.History, null) }
                                )
                            }
                            if (showPanelHistory) {
                                if (liveHistory.isEmpty()) {
                                    GlassCard {
                                        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Default.History, null, tint = appTheme.secondary, modifier = Modifier.size(34.dp))
                                            Text("Todavía no hay transmisiones guardadas", fontWeight = FontWeight.SemiBold)
                                            Text("Cuando detengas un LIVE, sus estadísticas aparecerán aquí.", color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                } else {
                                    liveHistory.forEach { session ->
                                        GlassCard {
                                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                        Text("@${session.username.ifBlank { "LIVE" }}", fontWeight = FontWeight.Bold, color = appTheme.secondary)
                                                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.startedAt)), color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                                    }
                                                    Text("FINALIZADO", color = appTheme.muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Column { Text("Comentarios", color = appTheme.muted, style = MaterialTheme.typography.labelSmall); Text(String.format(java.util.Locale.US, "%,d", session.commentsReceived), fontWeight = FontWeight.Bold) }
                                                    Column { Text("Seguidores", color = appTheme.muted, style = MaterialTheme.typography.labelSmall); Text(String.format(java.util.Locale.US, "%,d", session.newFollowers), fontWeight = FontWeight.Bold) }
                                                    Column { Text("Compartidos", color = appTheme.muted, style = MaterialTheme.typography.labelSmall); Text(String.format(java.util.Locale.US, "%,d", session.shares), fontWeight = FontWeight.Bold) }
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Column { Text("Likes", color = appTheme.muted, style = MaterialTheme.typography.labelSmall); Text(String.format(java.util.Locale.US, "%,d", session.totalLikes), fontWeight = FontWeight.Bold) }
                                                    Column { Text("Diamantes", color = appTheme.muted, style = MaterialTheme.typography.labelSmall); Text(String.format(java.util.Locale.US, "%,d", session.totalDiamonds), fontWeight = FontWeight.Bold) }
                                                }
                                                if (session.recentFollowers.isNotEmpty()) {
                                                    Text("ÚLTIMOS SEGUIDORES", color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                    Text(session.recentFollowers.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall)
                                                }
                                                if (session.topLikes.isNotEmpty()) {
                                                    Text("TOP DE LIKES", color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                    session.topLikes.forEachIndexed { index, liker ->
                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Text("#${index + 1}", color = appTheme.secondary, fontWeight = FontWeight.Bold)
                                                            Text(liker.displayName, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                            Text(String.format(java.util.Locale.US, "%,d", liker.total), fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                                if (session.topDonors.isNotEmpty()) {
                                                    Text("TOP DONADORES", color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                    session.topDonors.asReversed().forEachIndexed { index, donor ->
                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Text("#${session.topDonors.size - index}", color = appTheme.secondary, fontWeight = FontWeight.Bold)
                                                            Text(donor.displayName, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                            Text(String.format(java.util.Locale.US, "%,d", donor.total), fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                            GlassCard {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.panel_volume), fontWeight = FontWeight.SemiBold)
                                            Spacer(Modifier.weight(1f))
                                            Text("${(volume * 100).toInt()}%", color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                        }
                                        Slider(value = volume, onValueChange = onVolumeChange, valueRange = 0f..1f)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.panel_reading_speed), fontWeight = FontWeight.SemiBold)
                                            Spacer(Modifier.weight(1f))
                                            Text(String.format(java.util.Locale.US, "%.2fx", speed), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                        }
                                        Slider(value = speed, onValueChange = onSpeedChange, valueRange = 0.65f..1.5f)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(stringResource(R.string.panel_slow), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                            Text(stringResource(R.string.panel_fast), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onToggleMuted,
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                        shape = RoundedCornerShape(15.dp)
                                    ) {
                                        Icon(if (voiceMuted) Icons.Default.VolumeOff else Icons.Default.VolumeMute, null)
                                        Text(if (voiceMuted) "  " + stringResource(R.string.panel_enable_voice) else "  " + stringResource(R.string.panel_mute_voice))
                                    }
                                    OutlinedButton(
                                        onClick = { onTestVoice(buildReaderSettings()) },
                                        modifier = Modifier.fillMaxWidth().height(50.dp),
                                        enabled = selectedProviderReady && !downloading,
                                        shape = RoundedCornerShape(15.dp)
                                    ) {
                                        Icon(Icons.Default.VolumeUp, null)
                                        Text("  " + stringResource(R.string.panel_test_voice))
                                    }
                                }
                            }
                            GlassCard {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.EmojiEvents, contentDescription = null, tint = LocalAppThemeColors.current.secondary)
                                        Text("TOP 10 DONADORES", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        Text("Diamantes", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (liveStats.topDonors.isEmpty()) {
                                        Text("Los donadores aparecerán aquí cuando envíen regalos durante el LIVE.", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        liveStats.topDonors.reversed().forEachIndexed { index, entry ->
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Text("#${liveStats.topDonors.size - index}", color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Black, modifier = Modifier.width(32.dp))
                                                Text(entry.displayName, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                Text(String.format(java.util.Locale.US, "%,d", entry.total), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            GlassCard {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Favorite, contentDescription = null, tint = Color(0xFFE5E5E5))
                                        Text("TOP DE LIKES", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        Text("Total: ${String.format(java.util.Locale.US, "%,d", liveStats.totalLikes)}", color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                    }
                                    if (liveStats.topLikes.isEmpty()) {
                                        Text("Los likes por usuario aparecerán aquí durante el LIVE.", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        liveStats.topLikes.forEachIndexed { index, entry ->
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Text("#${index + 1}", color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Black, modifier = Modifier.width(32.dp))
                                                Text(entry.displayName, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                Text(String.format(java.util.Locale.US, "%,d", entry.total), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            }
                        }
}
