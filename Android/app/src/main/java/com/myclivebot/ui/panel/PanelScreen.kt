package com.myclivebot.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myclivebot.LiveHistoryRecord
import com.myclivebot.core.LiveSessionStatsSnapshot
import com.myclivebot.ui.home.LiveCommentUi

@Composable
internal fun PanelScreen(
    liveComments: List<LiveCommentUi>,
    liveStats: LiveSessionStatsSnapshot,
    liveHistory: List<LiveHistoryRecord>,
    voiceMuted: Boolean,
    onToggleMuted: () -> Unit,
    onOpenVoiceSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableStateOf("Chat") }
    val border = Color(0xFF222222)
    val card = Color(0xFF0F0F0F)
    val secondary = Color(0xFF8E8E93)

    Column(
        modifier.fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                onClick = onToggleMuted,
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                color = card,
                border = androidx.compose.foundation.BorderStroke(1.dp, border)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        if (voiceMuted) "Activar voz" else "Silenciar",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Surface(
                onClick = onOpenVoiceSheet,
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                color = card,
                border = androidx.compose.foundation.BorderStroke(1.dp, border)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text("Voz", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Actividad", color = secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = card,
                border = androidx.compose.foundation.BorderStroke(1.dp, border)
            ) {
                Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Chat", "Donadores", "Likes", "Historial").forEach { tab ->
                        val selected = selectedTab == tab
                        Surface(
                            onClick = { selectedTab = tab },
                            modifier = Modifier.weight(1f).height(36.dp),
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) Color.White else Color.Transparent
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    tab,
                                    color = if (selected) Color.Black else secondary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = card,
                border = androidx.compose.foundation.BorderStroke(1.dp, border)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    when (selectedTab) {
                        "Chat" -> {
                            val entries = liveComments.asReversed().take(8)
                            if (entries.isEmpty()) {
                                Text("Los comentarios recibidos aparecerán aquí.", Modifier.fillMaxWidth().padding(16.dp), color = secondary, fontSize = 13.sp)
                            } else entries.forEachIndexed { index, comment ->
                                ActivityRow(
                                    initial = comment.username.trim().firstOrNull()?.uppercase() ?: "?",
                                    title = comment.username.ifBlank { "Usuario" },
                                    subtitle = comment.message,
                                    secondary = secondary
                                )
                                if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = border)
                            }
                        }
                        "Donadores" -> {
                            val entries = liveStats.topDonors
                            if (entries.isEmpty()) {
                                Text("Los donadores aparecerán aquí cuando envíen regalos.", Modifier.fillMaxWidth().padding(16.dp), color = secondary, fontSize = 13.sp)
                            } else entries.forEachIndexed { index, entry ->
                                ActivityRow(
                                    initial = entry.displayName.trim().firstOrNull()?.uppercase() ?: "?",
                                    title = entry.displayName,
                                    trailing = "${entry.total} diamantes",
                                    secondary = secondary
                                )
                                if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = border)
                            }
                        }
                        "Likes" -> {
                            val entries = liveStats.topLikes
                            if (entries.isEmpty()) {
                                Text("La actividad de likes aparecerá aquí durante el LIVE.", Modifier.fillMaxWidth().padding(16.dp), color = secondary, fontSize = 13.sp)
                            } else entries.forEachIndexed { index, entry ->
                                ActivityRow(
                                    initial = entry.displayName.trim().firstOrNull()?.uppercase() ?: "?",
                                    title = entry.displayName,
                                    trailing = "${entry.total} likes",
                                    secondary = secondary
                                )
                                if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = border)
                            }
                        }
                        else -> {
                            val entries = liveHistory.take(8)
                            if (entries.isEmpty()) {
                                Text("Las transmisiones finalizadas aparecerán aquí.", Modifier.fillMaxWidth().padding(16.dp), color = secondary, fontSize = 13.sp)
                            } else entries.forEachIndexed { index, session ->
                                ActivityRow(
                                    initial = session.username.trim().firstOrNull()?.uppercase() ?: "L",
                                    title = "@${session.username.ifBlank { "LIVE" }}",
                                    subtitle = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(session.startedAt)),
                                    trailing = "${session.commentsReceived} comentarios",
                                    secondary = secondary
                                )
                                if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = border)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(
    initial: String,
    title: String,
    subtitle: String? = null,
    trailing: String? = null,
    secondary: Color
) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)),
            contentAlignment = Alignment.Center
        ) {
            Text(initial, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
            Text(title, color = if (subtitle == null) Color.White else secondary, fontSize = if (subtitle == null) 15.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null && trailing == null) {
                Text(subtitle, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (subtitle != null) {
                Text(subtitle, color = secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Text(trailing, color = secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
