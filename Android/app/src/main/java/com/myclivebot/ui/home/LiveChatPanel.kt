package com.myclivebot.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.myclivebot.LocalAppThemeColors
import com.myclivebot.R
import com.myclivebot.ui.components.SectionHeader
import kotlinx.coroutines.launch

internal data class LiveCommentUi(val id: String, val username: String, val message: String, val avatarUrl: String?, val replyToDisplayName: String?, val receivedAt: Long, val isModerator: Boolean = false, val isFollower: Boolean = false, val skipped: Boolean = false)

@Composable
internal fun LiveChatPanel(
    liveComments: SnapshotStateList<LiveCommentUi>,
    onSkipComment: (String) -> Unit,
    onClearChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val isAtLatestComment by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset <= 24
        }
    }

    LaunchedEffect(liveComments.size) {
        // In reverseLayout, item 0 is the newest comment. Follow new messages
        // only while the reader is already at the latest position.
        if (liveComments.isNotEmpty() && isAtLatestComment) {
            listState.animateScrollToItem(0)
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("LIVE", "Comentarios del directo", "Mensajes recibidos en tiempo real")
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.home_live_chat_title), color = LocalAppThemeColors.current.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${liveComments.size} mensajes", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                    IconButton(
                        onClick = onClearChat,
                        enabled = liveComments.isNotEmpty(),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.home_clean_chat),
                            tint = if (liveComments.isNotEmpty()) LocalAppThemeColors.current.muted else LocalAppThemeColors.current.muted.copy(alpha = .35f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (liveComments.isEmpty()) {
                    Text(
                        "Los comentarios aparecerán aquí cuando el lector se conecte y reciba mensajes.",
                        color = LocalAppThemeColors.current.muted,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            state = listState,
                            reverseLayout = true,
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            items(liveComments.asReversed(), key = { it.id }) { comment ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = LocalAppThemeColors.current.panel.copy(alpha = .48f),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                AsyncImage(
                                    model = comment.avatarUrl,
                                    contentDescription = "Foto de perfil de ${comment.username}",
                                    modifier = Modifier.size(38.dp).clip(RoundedCornerShape(50.dp)).background(LocalAppThemeColors.current.panel),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (comment.isModerator || comment.isFollower) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (comment.isModerator) {
                                                Surface(color = Color(0xFF333333).copy(alpha = .22f), shape = RoundedCornerShape(6.dp)) {
                                                    Text("Moderador", modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = Color(0xFFE5E5E5), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            if (comment.isFollower) {
                                                Surface(color = Color(0xFF333333).copy(alpha = .22f), shape = RoundedCornerShape(6.dp)) {
                                                    Text("Follower", modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = Color(0xFFE5E5E5), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                    }
                                    Text(
                                        comment.username.ifBlank { "Usuario" },
                                        color = LocalAppThemeColors.current.secondary,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    if (!comment.replyToDisplayName.isNullOrBlank()) {
                                        Text("↪ Respondió a @${comment.replyToDisplayName}", color = LocalAppThemeColors.current.primary, style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(comment.message, color = Color(0xFFF4F1FF), style = MaterialTheme.typography.bodyMedium)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(
                                            enabled = !comment.skipped,
                                            onClick = { onSkipComment(comment.id) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(if (comment.skipped) "OMITIDO" else "OMITIR COMENTARIO", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                            }
                            }
                        }
                        if (!isAtLatestComment) {
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(10.dp),
                                onClick = {
                                    scrollScope.launch { listState.animateScrollToItem(0) }
                                },
                                shape = CircleShape,
                                color = LocalAppThemeColors.current.secondary.copy(alpha = .96f),
                                contentColor = Color(0xFF10151D),
                                shadowElevation = 0.dp
                            ) {
                                Box(
                                    modifier = Modifier.size(42.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.KeyboardArrowDown,
                                        contentDescription = "Ir al comentario más reciente",
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                            }
                        }
                    }
                }
        }
    }
    }

