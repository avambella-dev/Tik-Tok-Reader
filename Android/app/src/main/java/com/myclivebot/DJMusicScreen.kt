package com.myclivebot

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import com.myclivebot.core.DjMusicController
import com.myclivebot.core.DjMusicTrack
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DJMusicScreen(modifier: Modifier = Modifier) {
    val palette = LocalAppThemeColors.current
    val state by DjMusicController.state.collectAsState()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var playbackServiceActive by remember { mutableStateOf(false) }

    var searchText by remember { mutableStateOf("") }
    var searchView by remember { mutableStateOf<WebView?>(null) }
    var playerView by remember { mutableStateOf<WebView?>(null) }
    val searchRequestId = remember { AtomicInteger(0) }
    val completedSearchId = remember { AtomicInteger(0) }
    val searchRequester = remember { AtomicReference("Tú") }
    val searchQuery = remember { AtomicReference("") }
    var activeSearchId by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DjMusicTrack?>(null) }
    var searchResults by remember { mutableStateOf<List<DjMusicTrack>>(emptyList()) }
    val dragThresholdPx = with(LocalDensity.current) { 68.dp.toPx() }
    val latestQueue by rememberUpdatedState(state.queue)
    var accessMenu by remember { mutableStateOf(false) }
    var playerPlaying by remember { mutableStateOf(false) }
    var playerReady by remember { mutableStateOf(false) }
    val studioGlow by rememberInfiniteTransition().animateFloat(
        initialValue = .12f,
        targetValue = .28f,
        animationSpec = infiniteRepeatable(animation = tween(2200), repeatMode = RepeatMode.Reverse)
    )

    fun sendPlaybackServiceAction(action: String, title: String = "", playing: Boolean = false) {
        val intent = Intent(context, DjMusicPlaybackService::class.java)
            .setAction(action)
            .putExtra(DjMusicPlaybackService.EXTRA_TITLE, title)
            .putExtra(DjMusicPlaybackService.EXTRA_PLAYING, playing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.getStringExtra(DjMusicPlaybackService.EXTRA_CONTROL)) {
                    "play_pause" -> playerView?.evaluateJavascript("playPause()", null)
                    "next" -> DjMusicController.skip("Siguiente canción desde la notificación.")
                }
            }
        }
        val filter = IntentFilter(DjMusicPlaybackService.ACTION_CONTROL)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                // Background playback was intentionally removed; pause the official player
                // when the app leaves the foreground.
                playerView?.evaluateJavascript("if(player)player.pauseVideo()", null)
                playerPlaying = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.currentTrack?.videoId, playerPlaying) {
        val track = state.currentTrack
        if (track != null || playbackServiceActive) {
            sendPlaybackServiceAction(
                DjMusicPlaybackService.ACTION_UPDATE,
                track?.title.orEmpty(),
                playerPlaying
            )
            playbackServiceActive = track != null
        }
    }


    fun startSearch(rawQuery: String, requestedBy: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return
        val requestId = searchRequestId.incrementAndGet()
        activeSearchId = requestId
        searchRequester.set(requestedBy)
        searchQuery.set(query)
        searching = true
        result = null
        searchResults = emptyList()
        DjMusicController.setMessage("Buscando canciones…")
        val videoId = Regex("""(?:v=|youtu\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})""")
            .find(query)?.groupValues?.get(1)
        val target = if (videoId != null) {
            "https://www.youtube.com/watch?v=$videoId"
        } else {
            "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
        }
        searchView?.loadUrl(target)
        if (searchView == null) {
            searching = false
            DjMusicController.setMessage("El buscador todavía se está iniciando. Inténtalo de nuevo.")
        }
    }

    LaunchedEffect(state.pendingSearches.size, state.activeSearch, searchView, searching) {
        if (searchView != null && !searching) {
            val active = state.activeSearch ?: DjMusicController.takeNextSearch()
            if (active != null) startSearch(active.first, active.second)
        }
    }

    LaunchedEffect(searching, activeSearchId) {
        if (searching) {
            val requestId = activeSearchId
            delay(20_000)
            if (searching && activeSearchId == requestId) {
                searching = false
                searchRequestId.incrementAndGet()
                DjMusicController.completeSearch(searchQuery.get(), searchRequester.get())
                DjMusicController.setMessage("YouTube no respondió a tiempo. Comprueba tu conexión o intenta otra búsqueda.")
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.Transparent,
            shape = RoundedCornerShape(0.dp),
            shadowElevation = 0.dp,
            border = BorderStroke(0.dp, Color.Transparent)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = Color.Transparent,
                    shape = RoundedCornerShape(0.dp),
                    border = BorderStroke(0.dp, Color.Transparent)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Surface(
                            color = palette.primary.copy(alpha = studioGlow),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.dp, Color.Transparent)
                        ) {
                            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.MusicNote, null, tint = palette.secondary, modifier = Modifier.size(24.dp))
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("DJ MUSIC", color = palette.secondary, style = MaterialTheme.typography.labelMedium)
                            Text(stringResource(R.string.dj_studio_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            Text(stringResource(R.string.dj_studio_subtitle), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Box {
                            val accessArrowRotation by animateFloatAsState(
                                targetValue = if (accessMenu) 180f else 0f,
                                animationSpec = tween(220),
                                label = "accessArrowRotation"
                            )
                            Surface(
                                modifier = Modifier.width(150.dp),
                                color = Color.White.copy(alpha = if (accessMenu) .075f else .025f),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, palette.glassBorder.copy(alpha = if (accessMenu) .9f else .45f))
                            ) {
                                TextButton(
                                    onClick = { accessMenu = !accessMenu },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 7.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = palette.secondary)
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(stringResource(R.string.dj_access_label), style = MaterialTheme.typography.labelSmall, color = palette.muted, maxLines = 1)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Text(
                                                when { state.moderatorsOnly -> context.getString(R.string.dj_access_moderators); state.followersOnly -> context.getString(R.string.dj_access_followers); else -> context.getString(R.string.dj_access_all) },
                                                modifier = Modifier.weight(1f),
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Icon(
                                                Icons.Default.ExpandMore,
                                                contentDescription = "Cambiar acceso",
                                                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = accessArrowRotation }
                                            )
                                        }
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = accessMenu,
                                onDismissRequest = { accessMenu = false },
                                shape = RoundedCornerShape(18.dp),
                                containerColor = palette.panel,
                                tonalElevation = 10.dp,
                                shadowElevation = 12.dp,
                                border = BorderStroke(1.dp, palette.glassBorder)
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.dj_access_all), modifier = Modifier.weight(1f))
                                            if (!state.moderatorsOnly && !state.followersOnly) Text("✓", color = palette.secondary, fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    onClick = { DjMusicController.setFollowersOnly(false); accessMenu = false }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.dj_access_followers), modifier = Modifier.weight(1f))
                                            if (state.followersOnly && !state.moderatorsOnly) Text("✓", color = palette.secondary, fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    onClick = { DjMusicController.setFollowersOnly(true); accessMenu = false }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.dj_access_moderators), modifier = Modifier.weight(1f))
                                            if (state.moderatorsOnly) Text("✓", color = palette.secondary, fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    onClick = { DjMusicController.setModeratorsOnly(true); accessMenu = false }
                                )
                            }
                        }
                    }
                }

                Column(Modifier.fillMaxWidth().padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.dj_quick_commands), color = palette.secondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Box(Modifier.weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(palette.secondary.copy(alpha = .5f), Color.Transparent))))
                        Text(stringResource(R.string.dj_live_label), color = palette.muted, style = MaterialTheme.typography.labelSmall)
                    }
                    DJShortcutLine(command = "!play", description = stringResource(R.string.dj_shortcut_play_desc))
                    DJShortcutLine(command = "!skip", description = stringResource(R.string.dj_shortcut_skip_desc))
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.dj_search_youtube), color = palette.secondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = { searchText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(15.dp),
                        leadingIcon = { Icon(Icons.Default.MusicNote, contentDescription = null, tint = palette.secondary) },
                        label = { Text(stringResource(R.string.dj_search_question)) },
                        placeholder = { Text(stringResource(R.string.dj_search_placeholder)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.secondary,
                            unfocusedBorderColor = palette.glassBorder,
                            focusedContainerColor = Color.White.copy(alpha = .045f),
                            unfocusedContainerColor = Color.White.copy(alpha = .025f),
                            cursorColor = palette.secondary
                        )
                    )
                }
                Surface(
                    onClick = {
                        val query = searchText.trim()
                        if (query.isNotBlank()) {
                            DjMusicController.enqueueSearch(query, "Tú")
                            searchText = ""
                        }
                    },
                    enabled = searchText.isNotBlank() && !searching,
                    modifier = Modifier.fillMaxWidth().height(50.dp).shadow(10.dp, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.primary,
                    border = BorderStroke(1.dp, palette.secondary.copy(alpha = .38f))
                ) {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.horizontalGradient(
                                listOf(palette.primary.copy(alpha = .96f), palette.secondary.copy(alpha = .78f), palette.primary.copy(alpha = .96f))
                            )
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Default.PlayCircle, null, modifier = Modifier.size(22.dp), tint = Color.White)
                            Spacer(Modifier.width(9.dp))
                            Text(
                                if (searching) "BUSCANDO…" else "BUSCAR CANCIONES",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = .65.sp
                            )
                            Spacer(Modifier.width(8.dp))
                            Surface(color = Color.White.copy(alpha = .16f), shape = RoundedCornerShape(50)) {
                                Icon(Icons.Default.SkipNext, null, modifier = Modifier.padding(3.dp).size(15.dp), tint = Color.White)
                            }
                        }
                    }
                }
                Surface(
                    color = palette.surfaceVariant.copy(alpha = .42f),
                    shape = RoundedCornerShape(13.dp)
                ) {
                    Text(
                        state.message,
                        color = palette.muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }

        Surface(color = Color.Transparent, shape = RoundedCornerShape(0.dp), shadowElevation = 0.dp, border = BorderStroke(0.dp, Color.Transparent)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.dj_youtube_library), color = palette.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                        Text(stringResource(R.string.dj_discover_songs), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.dj_choose_track), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Surface(
                            color = Color(0xFFFF0033).copy(alpha = .12f),
                            shape = RoundedCornerShape(13.dp),
                            border = BorderStroke(1.dp, Color(0xFFFF0033).copy(alpha = .28f))
                        ) {
                            YouTubeVectorMark(Modifier.padding(9.dp).size(23.dp))
                        }
                        IconButton(
                            onClick = { searchResults = emptyList() },
                            enabled = searchResults.isNotEmpty(),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = stringResource(R.string.dj_clear_search),
                                tint = if (searchResults.isNotEmpty()) palette.secondary else palette.muted.copy(alpha = .35f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                if (searching) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.dj_searching_tracks), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                }
                if (searchResults.isEmpty() && !searching) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Surface(color = palette.secondary.copy(alpha = .08f), shape = RoundedCornerShape(22.dp), modifier = Modifier.size(58.dp)) {}
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = palette.secondary.copy(alpha = .8f), modifier = Modifier.size(28.dp))
                        }
                        Text(stringResource(R.string.dj_empty_search_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.dj_empty_search_desc), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                searchResults.forEachIndexed { index, track ->
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(0.dp),
                        border = BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AsyncImage(
                                    model = track.thumbnailUrl,
                                    contentDescription = "Miniatura de ${track.title}",
                                    modifier = Modifier.size(72.dp, 48.dp).clip(RoundedCornerShape(8.dp))
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                    Text(track.duration.ifBlank { stringResource(R.string.dj_duration_unavailable) }, color = palette.muted, style = MaterialTheme.typography.labelSmall)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        if (track.artistThumbnailUrl.isNotBlank()) {
                                            AsyncImage(
                                                model = track.artistThumbnailUrl,
                                                contentDescription = "Perfil de ${track.artistName}",
                                                modifier = Modifier.size(17.dp).clip(RoundedCornerShape(50.dp))
                                            )
                                        }
                                        Text(
                                            track.artistName.ifBlank { "Perfil del artista no disponible" },
                                            color = palette.secondary,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                        if (track.artistUrl.isNotBlank()) {
                                            TextButton(
                                                onClick = { runCatching { uriHandler.openUri(track.artistUrl) } },
                                                contentPadding = PaddingValues(0.dp),
                                                modifier = Modifier.height(21.dp)
                                            ) { Text(stringResource(R.string.dj_view_profile), style = MaterialTheme.typography.labelSmall) }
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { DjMusicController.addTrack(track); searchResults = searchResults.filterNot { it.videoId == track.videoId } },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Cola", style = MaterialTheme.typography.labelSmall)
                                }
                                Button(
                                    onClick = { DjMusicController.playTrackNow(track); searchResults = searchResults.filterNot { it.videoId == track.videoId } },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Icon(Icons.Default.PlayCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Reproducir ahora", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(color = Color.Transparent, shape = RoundedCornerShape(0.dp), shadowElevation = 0.dp, border = BorderStroke(0.dp, Color.Transparent)) {
            Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.dj_in_studio), color = palette.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                        Text(stringResource(R.string.dj_current_playback), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    }
                    Surface(color = palette.primary.copy(alpha = .12f), shape = RoundedCornerShape(50), border = BorderStroke(1.dp, palette.glassBorder)) {
                        Text(if (playerPlaying) "EN VIVO" else "EN ESPERA", color = palette.secondary, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
                val current = state.currentTrack
                if (current == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color.Transparent,
                        shape = RoundedCornerShape(0.dp),
                        border = BorderStroke(0.dp, Color.Transparent)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.PlayCircle, contentDescription = null, tint = palette.secondary.copy(alpha = .8f), modifier = Modifier.size(38.dp))
                            Text(stringResource(R.string.dj_silent_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.dj_silent_desc), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(
                            model = current.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${current.videoId}/hqdefault.jpg" },
                            contentDescription = stringResource(R.string.dj_cover_art, current.title),
                            modifier = Modifier.size(92.dp, 64.dp).clip(RoundedCornerShape(17.dp)).border(1.dp, palette.glassBorder, RoundedCornerShape(17.dp))
                        )
                        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(stringResource(R.string.dj_playing_now), color = palette.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text(current.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.dj_added_by, current.requestedBy), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { DjMusicController.skip() }) {
                            Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.dj_next_song), tint = palette.secondary)
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        val nextMuted = !state.muted
                        DjMusicController.setMuted(nextMuted)
                        playerView?.evaluateJavascript("setMuted($nextMuted)", null)
                    }) {
                        Icon(
                            if (state.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                            contentDescription = if (state.muted) "Activar sonido" else "Silenciar",
                            tint = palette.secondary
                        )
                    }
                    Slider(
                        value = state.volume.toFloat(),
                        onValueChange = {
                            DjMusicController.setVolume(it.toInt())
                            playerView?.evaluateJavascript("setVolume(${it.toInt()})", null)
                        },
                        valueRange = 0f..100f,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${state.volume}%", color = palette.muted, style = MaterialTheme.typography.labelSmall)
                }

                Text(stringResource(R.string.dj_player_controls), color = palette.muted, style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = { playerView?.evaluateJavascript("seekBy(-10)", null) },
                        enabled = current != null && playerReady,
                        modifier = Modifier.size(width = 72.dp, height = 48.dp),
                        contentPadding = PaddingValues(0.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) { Text("−10 s", style = MaterialTheme.typography.labelLarge) }

                    FilledIconButton(
                        onClick = { playerView?.evaluateJavascript("playPause()", null) },
                        enabled = current != null && playerReady,
                        modifier = Modifier.size(64.dp),
                        shape = RoundedCornerShape(32.dp)
                    ) {
                        Icon(
                            if (playerPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (playerPlaying) "Pausar" else "Reproducir",
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    FilledTonalButton(
                        onClick = { playerView?.evaluateJavascript("seekBy(10)", null) },
                        enabled = current != null && playerReady,
                        modifier = Modifier.size(width = 72.dp, height = 48.dp),
                        contentPadding = PaddingValues(0.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) { Text("+10 s", style = MaterialTheme.typography.labelLarge) }
                }
                Text(stringResource(R.string.dj_youtube_player), color = palette.muted, style = MaterialTheme.typography.labelSmall)
                Box(
                    modifier = Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp))
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.loadsImagesAutomatically = true
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        post {
                                            playerReady = false
                                            playerPlaying = false
                                            DjMusicController.setMessage("No se pudo cargar el reproductor de YouTube. Revisa tu conexión e inténtalo de nuevo.")
                                        }
                                    }
                                }
                            }
                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun onPlayerEnded() {
                                    post { DjMusicController.skip("La canción terminó.") }
                                }
                                @JavascriptInterface
                                fun onPlayerError(code: Int) {
                                    post {
                                        playerPlaying = false
                                        val detail = when (code) {
                                            2 -> "ID o parámetro inválido"
                                            5 -> "falló el reproductor HTML5"
                                            100 -> "el video no existe o es privado"
                                            101, 150 -> "el propietario no permite la reproducción incrustada"
                                            153 -> "YouTube no recibió el HTTP Referer de identificación de la aplicación"
                                            else -> "error $code"
                                        }
                                        DjMusicController.setMessage("YouTube no pudo reproducir este video: $detail. Prueba otra coincidencia.")
                                    }
                                }
                                @JavascriptInterface
                                fun onAutoplayBlocked() {
                                    post {
                                        playerPlaying = false
                                        DjMusicController.setMessage("YouTube bloqueó el inicio automático. Pulsa Reproducir para comenzar.")
                                    }
                                }
                                @JavascriptInterface
                                fun onPlayerReady() {
                                    post { playerReady = true }
                                }
                                @JavascriptInterface
                                fun onPlayerState(value: Int) {
                                    post { playerPlaying = value == 1 }
                                }
                            }, "TikLBotMusicPlayer")
                            playerView = this
                        }
                    },
                    update = { view ->
                        playerView = view
                        val track = state.currentTrack
                        val tag = track?.videoId ?: "empty-player"
                        if (view.tag != tag) {
                            view.tag = tag
                            playerPlaying = false
                            playerReady = false
                            if (track == null) {
                                view.loadUrl("about:blank")
                            } else {
                                val muteJs = if (state.muted) "e.target.mute();" else "e.target.unMute();" 
                                val html = "<!doctype html><html><head><meta name='referrer' content='strict-origin-when-cross-origin'></head><body style='margin:0;background:#000'><div id='player'></div><script src='https://www.youtube.com/iframe_api'></script><script>var player;function onYouTubeIframeAPIReady(){player=new YT.Player('player',{width:'100%',height:'220',videoId:'" + track.videoId + "',playerVars:{autoplay:1,playsinline:1,controls:1,rel:0,enablejsapi:1,origin:'https://com.myclivebot'},events:{onReady:function(e){e.target.setVolume(" + state.volume + ");" + muteJs + "TikLBotMusicPlayer.onPlayerReady();e.target.playVideo();},onStateChange:function(e){if(e.data===0)TikLBotMusicPlayer.onPlayerEnded();TikLBotMusicPlayer.onPlayerState(e.data);},onError:function(e){TikLBotMusicPlayer.onPlayerError(e.data);},onAutoplayBlocked:function(){TikLBotMusicPlayer.onAutoplayBlocked();}}});}function setVolume(v){if(player)player.setVolume(v);}function setMuted(v){if(player){if(v)player.mute();else player.unMute();}}function playPause(){if(player){if(player.getPlayerState()===1)player.pauseVideo();else{player.unMute();player.playVideo();}}}function seekBy(s){if(player)player.seekTo(Math.max(0,player.getCurrentTime()+s),true);}</script></body></html>"
                                view.loadDataWithBaseURL("https://com.myclivebot/", html, "text/html", "UTF-8", null)
                            }
                        } else {
                            view.evaluateJavascript(
                                "if(typeof setVolume==='function')setVolume(${state.volume});if(typeof setMuted==='function')setMuted(${state.muted});",
                                null
                            )
                        }
                    }
                    )
                    if (state.currentTrack == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFF0D0F17),
                                            Color(0xFF1D162B),
                                            Color(0xFF0C1C1F)
                                        )
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Tik Tok Reader",
                                color = Color(0xFFF4EFFF),
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.2.sp
                            )
                        }
                    }
                }
            }
        }

        Surface(color = Color.Transparent, shape = RoundedCornerShape(0.dp), shadowElevation = 0.dp, border = BorderStroke(0.dp, Color.Transparent)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.dj_queue_management), color = palette.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                        Text(stringResource(R.string.dj_waiting_list), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.dj_queue_description), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Surface(color = palette.primary.copy(alpha = .12f), shape = RoundedCornerShape(50), border = BorderStroke(1.dp, palette.glassBorder)) {
                        Text("${state.queue.size} temas", color = palette.secondary, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = { DjMusicController.clearQueue() }, enabled = state.queue.isNotEmpty()) { Text(stringResource(R.string.dj_clear_queue)) }
                }
                if (state.queue.isEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = palette.muted, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(9.dp))
                        Text(stringResource(R.string.dj_queue_empty), color = palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    state.queue.forEachIndexed { index, track ->
                        key(track.videoId) {
                            var previousIndex by remember { mutableIntStateOf(index) }
                            val placementOffset by animateDpAsState(
                                targetValue = ((previousIndex - index) * 70).dp,
                                animationSpec = tween(durationMillis = 320),
                                label = "queue-track-position"
                            )
                            LaunchedEffect(index) { previousIndex = index }
                            var coverRotationTarget by remember { mutableFloatStateOf(0f) }
                            val coverRotation by animateFloatAsState(
                                targetValue = coverRotationTarget,
                                animationSpec = tween(durationMillis = 460),
                                label = "queue-cover-rotation"
                            )
                            var isDragging by remember { mutableStateOf(false) }
                            var dragOffsetPx by remember { mutableFloatStateOf(0f) }
                            Surface(
                                modifier = Modifier.fillMaxWidth()
                                    .offset(y = if (isDragging) 0.dp else placementOffset)
                                    .graphicsLayer {
                                        translationY = if (isDragging) dragOffsetPx else 0f
                                        rotationZ = if (isDragging) (dragOffsetPx / dragThresholdPx * 1.5f).coerceIn(-3f, 3f) else 0f
                                        scaleX = if (isDragging) 1.025f else 1f
                                        scaleY = if (isDragging) 1.025f else 1f
                                    }
                                    .animateContentSize(animationSpec = tween(220)),
                                color = if (isDragging) palette.secondary.copy(alpha = .08f) else Color.Transparent,
                                shape = RoundedCornerShape(0.dp),
                                border = BorderStroke(0.dp, Color.Transparent)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            (index + 1).toString().padStart(2, '0'),
                                            color = palette.secondary,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Box(
                                            modifier = Modifier.size(38.dp).pointerInput(track.videoId) {
                                                var currentIndex = latestQueue.indexOfFirst { it.videoId == track.videoId }.coerceAtLeast(0)
                                                var accumulated = 0f
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = {
                                                        currentIndex = latestQueue.indexOfFirst { it.videoId == track.videoId }.coerceAtLeast(0)
                                                        accumulated = 0f
                                                        dragOffsetPx = 0f
                                                        isDragging = true
                                                        coverRotationTarget += 360f
                                                    },
                                                    onDragEnd = {
                                                        isDragging = false
                                                        dragOffsetPx = 0f
                                                    },
                                                    onDragCancel = {
                                                        isDragging = false
                                                        dragOffsetPx = 0f
                                                    }
                                                ) { change, dragAmount ->
                                                    change.consume()
                                                    accumulated += dragAmount.y
                                                    while (accumulated >= dragThresholdPx && currentIndex < latestQueue.lastIndex) {
                                                        DjMusicController.moveQueueTrack(currentIndex, currentIndex + 1)
                                                        currentIndex += 1
                                                        accumulated -= dragThresholdPx
                                                        coverRotationTarget += 180f
                                                    }
                                                    while (accumulated <= -dragThresholdPx && currentIndex > 0) {
                                                        DjMusicController.moveQueueTrack(currentIndex, currentIndex - 1)
                                                        currentIndex -= 1
                                                        accumulated += dragThresholdPx
                                                        coverRotationTarget -= 180f
                                                    }
                                                    dragOffsetPx = accumulated
                                                }
                                            },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.DragHandle,
                                                contentDescription = stringResource(R.string.dj_hold_drag_reorder),
                                                tint = if (isDragging) palette.secondary else palette.muted,
                                                modifier = Modifier.size(21.dp)
                                            )
                                        }
                                    }
                                    AsyncImage(
                                        model = track.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg" },
                                        contentDescription = stringResource(R.string.dj_cover_art, track.title),
                                        modifier = Modifier.size(54.dp, 42.dp)
                                            .graphicsLayer { rotationY = coverRotation }
                                            .clip(RoundedCornerShape(12.dp))
                                            .border(1.dp, palette.glassBorder, RoundedCornerShape(12.dp))
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(track.title, maxLines = 2, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            listOf(track.duration.ifBlank { "Duración desconocida" }, track.requestedBy).joinToString(" · "),
                                            color = palette.muted,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                        Text(if (index == 0) "SIGUIENTE EN CABINA" else "EN ESPERA", color = palette.secondary.copy(alpha = .82f), style = MaterialTheme.typography.labelSmall)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(0.dp)) {
                                        IconButton(onClick = { DjMusicController.playQueueTrackNow(index) }, modifier = Modifier.size(30.dp)) {
                                            Icon(Icons.Default.PlayCircle, contentDescription = "Reproducir ahora: ${track.title}", tint = palette.secondary, modifier = Modifier.size(20.dp))
                                        }
                                        IconButton(onClick = { DjMusicController.removeQueueTrack(index) }, modifier = Modifier.size(30.dp)) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Eliminar ${track.title} de la cola", tint = palette.muted, modifier = Modifier.size(19.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }


    }

    AndroidView(
        modifier = Modifier.size(2.dp).alpha(0.01f),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadsImagesAutomatically = true
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (view == null || url == null) return
                        val requestId = searchRequestId.get()
                        val script = """
                            (function(){
                              var requestId=$requestId, attempts=0;
                              function formatSeconds(value){
                                var total=parseInt(value,10);if(!isFinite(total)||total<0)return '';
                                var h=Math.floor(total/3600),m=Math.floor((total%3600)/60),s=total%60;
                                return h? h+':'+String(m).padStart(2,'0')+':'+String(s).padStart(2,'0') : m+':'+String(s).padStart(2,'0');
                              }
                              function cleanTitle(value){return String(value||'').replace(/\s+/g,' ').trim();}
                              function isDuration(value){return /^\d{1,2}:\d{2}(?::\d{2})?$/.test(cleanTitle(value));}
                              function rendererTitle(video){
                                var t=video&&video.title;if(!t)return '';
                                var value=(t.runs||[]).map(function(r){return r.text||'';}).join('');
                                if(!value)value=t.simpleText||'';
                                value=cleanTitle(value);return isDuration(value)?'':value;
                              }
                              function rendererDuration(video){
                                var value=video&&video.lengthText&&(video.lengthText.simpleText||(video.lengthText.runs||[]).map(function(r){return r.text||'';}).join(''));
                                if(!value&&video&&video.thumbnailOverlays){
                                  video.thumbnailOverlays.forEach(function(o){var t=o.thumbnailOverlayTimeStatusRenderer&&o.thumbnailOverlayTimeStatusRenderer.text;if(!value&&t)value=t.simpleText||(t.runs||[]).map(function(r){return r.text||'';}).join('');});
                                }
                                return cleanTitle(value);
                              }
                              function send(items){
                                var valid=(items||[]).filter(function(item){return item&&item.videoId&&cleanTitle(item.title)&&!isDuration(item.title);});
                                var seen={},list=[];
                                valid.forEach(function(x){
                                  if(seen[x.videoId]||list.length>=8)return;
                                  seen[x.videoId]=true;
                                  var thumbs=x.thumbnails||[];
                                  thumbs.sort(function(a,b){return (b.width||0)-(a.width||0);});
                                  list.push({
                                    id:x.videoId,title:cleanTitle(x.title),
                                    thumbnail:(thumbs[0]&&thumbs[0].url)||'',
                                    duration:x.duration||formatSeconds(x.lengthSeconds)||'',
                                    artistName:cleanTitle(x.artistName||''),
                                    artistUrl:x.artistUrl||'',
                                    artistThumbnail:x.artistThumbnail||''
                                  });
                                });
                                if(list.length){
                                  TikLBotMusicSearch.onResults(requestId,JSON.stringify(list));
                                  return true;
                                }
                                return false;
                              }
                              function scan(){
                                if(location.pathname.indexOf('/watch')===0){
                                  var d=window.ytInitialPlayerResponse&&window.ytInitialPlayerResponse.videoDetails;
                                  if(d&&send([{videoId:d.videoId,title:d.title,thumbnails:d.thumbnail&&d.thumbnail.thumbnails,lengthSeconds:d.lengthSeconds,artistName:d.author||'',artistUrl:d.channelId?('https://www.youtube.com/channel/'+d.channelId):''}]))return true;
                                }
                                var found=[],data=window.ytInitialData;
                                function walk(o){
                                  if(!o||typeof o!=='object')return;
                                  if(o.videoRenderer&&o.videoRenderer.videoId){
                                    var v=o.videoRenderer;
                                    var owner=(v.ownerText&&v.ownerText.runs&&v.ownerText.runs[0])||{};
                                    var channel=(owner.navigationEndpoint&&owner.navigationEndpoint.browseEndpoint)||{};
                                    var channelThumb=v.channelThumbnailSupportedRenderers&&v.channelThumbnailSupportedRenderers.channelThumbnailWithLinkRenderer;
                                    var channelThumbs=channelThumb&&channelThumb.thumbnail&&channelThumb.thumbnail.thumbnails||[];
                                    channelThumbs.sort(function(a,b){return (b.width||0)-(a.width||0);});
                                    found.push({videoId:v.videoId,title:rendererTitle(v),thumbnails:(v.thumbnail&&v.thumbnail.thumbnails)||[],duration:rendererDuration(v),artistName:owner.text||'',artistUrl:channel.canonicalBaseUrl?('https://www.youtube.com'+channel.canonicalBaseUrl):(channel.browseId?('https://www.youtube.com/channel/'+channel.browseId):''),artistThumbnail:channelThumbs[0]&&channelThumbs[0].url||''});
                                  }
                                  Object.keys(o).forEach(function(k){if(k!=='videoRenderer')walk(o[k]);});
                                }
                                walk(data);
                                found=found.filter(function(item){return item&&item.title&&!isDuration(item.title);});
                                if(!found.length){
                                  document.querySelectorAll('a#video-title,a[href*="watch?v="]').forEach(function(a){
                                    var m=(a.href||'').match(/[?&]v=([^&]+)/);if(!m)return;
                                    var card=a.closest('ytd-video-renderer,ytd-rich-item-renderer,ytm-video-with-context-renderer')||a.parentElement;
                                    var im=card&&card.querySelector('img');
                                    var titleNode=card&&(card.querySelector('a#video-title')||card.querySelector('#video-title')||card.querySelector('h3'));
                                    var title=cleanTitle(titleNode&&(titleNode.getAttribute('title')||titleNode.getAttribute('aria-label')||titleNode.textContent));
                                    if(!title||isDuration(title))title=cleanTitle(a.getAttribute('title')||a.getAttribute('aria-label'));
                                    if(!title||isDuration(title))return;
                                    var durationNode=card&&card.querySelector('ytd-thumbnail-overlay-time-status-renderer, .ytd-thumbnail-overlay-time-status-renderer');
                                    var ownerLink=card&&card.querySelector('ytd-channel-name a, #channel-name a, a[href^="/channel/"], a[href^="/@"]');
                                    var ownerName=ownerLink?cleanTitle(ownerLink.textContent):'';
                                    found.push({videoId:m[1],title:title,thumbnails:im?[{url:im.currentSrc||im.src,width:640}]:[],duration:durationNode?(durationNode.innerText||'').trim():'',artistName:ownerName,artistUrl:ownerLink?new URL(ownerLink.href,location.origin).href:'',artistThumbnail:''});
                                  });
                                }
                                return send(found);
                              }
                              function poll(){
                                attempts++;
                                if(scan())return;
                                if(attempts<30)setTimeout(poll,500);
                                else TikLBotMusicSearch.onResults(requestId,JSON.stringify([]));
                              }
                              poll();
                            })();
                        """.trimIndent()
                        view.evaluateJavascript(script, null)
                    }
                }
                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onResults(requestId: Int, json: String) {
                        if (requestId != searchRequestId.get() || completedSearchId.getAndSet(requestId) == requestId) return
                        val tracks = runCatching {
                            val items = JSONArray(json)
                            (0 until minOf(items.length(), 8)).mapNotNull { index ->
                                val item = items.optJSONObject(index) ?: return@mapNotNull null
                                val id = item.optString("id")
                                if (id.length != 11 || !id.matches(Regex("[A-Za-z0-9_-]{11}"))) return@mapNotNull null
                                DjMusicTrack(
                                    videoId = id,
                                    title = item.optString("title").ifBlank { "Video de YouTube" },
                                    thumbnailUrl = item.optString("thumbnail").ifBlank { "https://i.ytimg.com/vi/$id/hqdefault.jpg" },
                                    duration = item.optString("duration"),
                                    requestedBy = searchRequester.get(),
                                    artistName = item.optString("artistName"),
                                    artistUrl = item.optString("artistUrl"),
                                    artistThumbnailUrl = item.optString("artistThumbnail")
                                )
                            }
                        }.getOrDefault(emptyList())
                        post {
                            if (requestId != searchRequestId.get()) return@post
                            searching = false
                            DjMusicController.completeSearch(searchQuery.get(), searchRequester.get())
                            if (tracks.isNotEmpty()) {
                                if (searchRequester.get() == "Tú") {
                                    searchResults = tracks
                                    DjMusicController.setMessage("Se encontraron ${tracks.size} resultados. Elige uno.")
                                } else {
                                    DjMusicController.addTrack(tracks.first())
                                }
                            } else {
                                DjMusicController.setMessage("No se encontraron resultados legibles. Prueba otro título o URL.")
                            }
                        }
                    }
                }, "TikLBotMusicSearch")
                searchView = this
            }
        },
        update = { searchView = it }
    )
}


@Composable
private fun YouTubeVectorMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRoundRect(
            color = Color(0xFFFF0033),
            topLeft = Offset.Zero,
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(size.height * .24f)
        )
        val play = Path().apply {
            moveTo(size.width * .42f, size.height * .27f)
            lineTo(size.width * .42f, size.height * .73f)
            lineTo(size.width * .72f, size.height * .50f)
            close()
        }
        drawPath(play, Color.White)
    }
}

@Composable
private fun DJShortcutLine(command: String, description: String) {
    val palette = LocalAppThemeColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            color = palette.secondary.copy(alpha = .12f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, palette.secondary.copy(alpha = .26f))
        ) {
            Text(
                command,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                color = palette.secondary,
                fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.labelLarge
            )
        }
        Text(description, color = Color.White.copy(alpha = .88f), style = MaterialTheme.typography.bodySmall)
    }
}
