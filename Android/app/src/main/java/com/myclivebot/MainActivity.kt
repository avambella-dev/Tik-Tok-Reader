package com.myclivebot

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.Bundle
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.FileProvider
import android.content.ClipData
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.myclivebot.ui.shell.FloatingBottomNavigationBar
import com.myclivebot.ui.components.SectionHeader
import com.myclivebot.ui.components.GlassCard
import com.myclivebot.ui.settings.SettingSwitch
import com.myclivebot.ui.settings.LiveSettingSwitch
import com.myclivebot.ui.settings.EditableStringList
import com.myclivebot.ui.settings.CustomCommandEditor
import com.myclivebot.ui.settings.CustomCommandEntry
import com.myclivebot.ui.settings.SettingsCategoryNavigator
import com.myclivebot.ui.home.LiveCommentUi
import com.myclivebot.ui.home.LiveChatPanel
import com.myclivebot.core.ChatCommandParser
import com.myclivebot.core.DjMusicController
import com.myclivebot.core.PiperSpeechEngine
import com.myclivebot.core.PiperVoiceCatalog
import com.myclivebot.core.ReaderSettings
import com.myclivebot.core.LiveRankEntry
import com.myclivebot.core.LiveSessionStatsSnapshot
import com.myclivebot.core.TikFinityVoiceCatalog
import com.myclivebot.core.EdgeTtsVoiceCatalog
import com.myclivebot.core.TikTokTtsVoiceCatalog
import com.myclivebot.core.SherpaSpeechEngine
import com.myclivebot.core.SherpaCustomVoiceStore
import com.myclivebot.core.SherpaCustomVoiceProfile
import com.myclivebot.core.TikTokProfileLookup
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

private const val MAX_VISIBLE_LIVE_COMMENTS = 300
private const val MAX_TRACKED_LIVE_COMMENT_IDS = 2_000

@Composable
private fun DesignSvgIcon(
    kind: String,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    contentDescription: String? = null
) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val stroke = 1.65f * unit
        val linePaint = androidx.compose.ui.graphics.drawscope.Stroke(
            width = stroke,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round
        )
        val p = androidx.compose.ui.graphics.Path()
        if (kind == "connections") {
            p.moveTo(12f * unit, 12f * unit); p.lineTo(12f * unit, 5f * unit)
            p.moveTo(12f * unit, 12f * unit); p.lineTo(6f * unit, 17f * unit)
            p.moveTo(12f * unit, 12f * unit); p.lineTo(18f * unit, 17f * unit)
            p.moveTo(12f * unit, 4f * unit); p.lineTo(12.01f * unit, 4f * unit)
            p.moveTo(5f * unit, 18f * unit); p.lineTo(5.01f * unit, 18f * unit)
            p.moveTo(19f * unit, 18f * unit); p.lineTo(19.01f * unit, 18f * unit)
            drawPath(p, tint, style = linePaint)
        } else {
            drawCircle(tint, 4f * unit, androidx.compose.ui.geometry.Offset(12f * unit, 8f * unit), style = linePaint)
            p.moveTo(4f * unit, 21f * unit)
            p.cubicTo(5f * unit, 16f * unit, 19f * unit, 16f * unit, 20f * unit, 21f * unit)
            drawPath(p, tint, style = linePaint)
        }
    }
}

private fun tikTokAvatarImageRequest(context: Context, url: String?): ImageRequest? {
    val safeUrl = url?.trim()?.takeIf { it.startsWith("https://") } ?: return null
    return ImageRequest.Builder(context)
        .data(safeUrl)
        .setHeader("Referer", "https://www.tiktok.com/")
        .setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
        .memoryCacheKey("tiktok-profile-avatar-v3:$safeUrl")
        .diskCacheKey("tiktok-profile-avatar-v3:$safeUrl")
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .networkCachePolicy(CachePolicy.ENABLED)
        .crossfade(true)
        .build()
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguages.wrapContext(newBase))
    }

    private val readerStatus = mutableStateOf("Detenido")
    private val liveComments = mutableStateListOf<LiveCommentUi>()
    private val panelStats = mutableStateOf(LiveSessionStatsSnapshot(emptyList(), emptyList(), 0L))
    private val liveHistory = mutableStateListOf<LiveHistoryRecord>()
    private val liveCommentIds = LinkedHashSet<String>()
    private val voiceMutedFromService = mutableStateOf(false)
    private var statusReceiverRegistered = false
    private var liveChatGeneration = 0L
    private var clearHistoryOnFirstStart = false
    private var chatClearJob: Job? = null
    private var liveHistoryLoadJob: Job? = null
    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BotForegroundService.ACTION_STATUS -> {
                    readerStatus.value = intent.getStringExtra(BotForegroundService.EXTRA_STATUS) ?: return
                    voiceMutedFromService.value = intent.getBooleanExtra(BotForegroundService.EXTRA_MUTED, voiceMutedFromService.value)
                }
                BotForegroundService.ACTION_COMMENT -> {
                    val message = intent.getStringExtra(BotForegroundService.EXTRA_COMMENT_TEXT).orEmpty()
                    val commentId = intent.getStringExtra(BotForegroundService.EXTRA_COMMENT_ID).orEmpty()
                    if (message.isNotBlank() && commentId.isNotBlank()) {
                        insertLiveComment(
                            LiveCommentUi(
                                id = commentId,
                                username = intent.getStringExtra(BotForegroundService.EXTRA_COMMENT_USERNAME).orEmpty(),
                                message = message,
                                avatarUrl = intent.getStringExtra(BotForegroundService.EXTRA_COMMENT_AVATAR),
                                replyToDisplayName = intent.getStringExtra(BotForegroundService.EXTRA_REPLY_TO)?.takeIf { it.isNotBlank() },
                                receivedAt = intent.getLongExtra(BotForegroundService.EXTRA_COMMENT_TIME, System.currentTimeMillis()),
                                isModerator = intent.getBooleanExtra(BotForegroundService.EXTRA_COMMENT_IS_MODERATOR, false),
                                isFollower = intent.getBooleanExtra(BotForegroundService.EXTRA_COMMENT_IS_FOLLOWER, false),
                            )
                        )
                    }
                }
                BotForegroundService.ACTION_PANEL_STATS -> {
                    val raw = intent.getStringExtra(BotForegroundService.EXTRA_PANEL_STATS).orEmpty()
                    runCatching {
                        val json = JSONObject(raw)
                        fun entries(key: String): List<LiveRankEntry> {
                            val array = json.optJSONArray(key) ?: return emptyList()
                            return (0 until array.length()).mapNotNull { index ->
                                val item = array.optJSONObject(index) ?: return@mapNotNull null
                                LiveRankEntry(
                                    userId = item.optString("userId"),
                                    displayName = item.optString("displayName", "Usuario"),
                                    total = item.optLong("total").coerceAtLeast(0L)
                                )
                            }
                        }
                        val recent = json.optJSONArray("recentFollowers") ?: JSONArray()
                        panelStats.value = LiveSessionStatsSnapshot(
                            topDonors = entries("topDonors"),
                            topLikes = entries("topLikes"),
                            totalLikes = json.optLong("totalLikes").coerceAtLeast(0L),
                            commentsReceived = json.optLong("commentsReceived").coerceAtLeast(0L),
                            newFollowers = json.optLong("newFollowers").coerceAtLeast(0L),
                            shares = json.optLong("shares").coerceAtLeast(0L),
                            totalDiamonds = json.optLong("totalDiamonds").coerceAtLeast(0L),
                            recentFollowers = (0 until recent.length()).map { recent.optString(it) }.filter { it.isNotBlank() }
                        )
                    }
                }
                BotForegroundService.ACTION_HISTORY_UPDATED -> {
                    liveHistoryLoadJob?.cancel()
                    liveHistoryLoadJob = lifecycleScope.launch(Dispatchers.IO) {
                        val records = LiveHistoryStore(this@MainActivity).load()
                        withContext(Dispatchers.Main.immediate) {
                            liveHistory.clear()
                            liveHistory.addAll(records)
                        }
                    }
                }
                BotForegroundService.ACTION_COMMENT_SKIPPED -> {
                    val commentId = intent.getStringExtra(BotForegroundService.EXTRA_COMMENT_ID).orEmpty()
                    val index = liveComments.indexOfFirst { it.id == commentId }
                    if (index >= 0) liveComments[index] = liveComments[index].copy(skipped = true)
                }
            }
        }
    }
    private fun clearLiveChat(clearPersistentHistory: Boolean = true) {
        // Invalidate history reads already in flight so they cannot restore
        // old messages after a user-initiated clear.
        liveChatGeneration++
        liveComments.clear()
        liveCommentIds.clear()
        if (clearPersistentHistory) {
            // Chain clears so a later history read cannot race ahead of a
            // pending database deletion.
            val previousClear = chatClearJob
            chatClearJob = lifecycleScope.launch(Dispatchers.IO) {
                previousClear?.join()
                val store = LiveChatHistoryStore(this@MainActivity)
                try {
                    store.clear()
                } finally {
                    store.close()
                }
            }
        }
    }

    private fun insertLiveComment(comment: LiveCommentUi) {
        if (!liveCommentIds.add(comment.id)) return
        while (liveCommentIds.size > MAX_TRACKED_LIVE_COMMENT_IDS) {
            val iterator = liveCommentIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else break
        }
        var low = 0
        var high = liveComments.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (liveComments[middle].receivedAt <= comment.receivedAt) low = middle + 1
            else high = middle
        }
        liveComments.add(low, comment)
        // The chat UI only needs a recent rolling window. Persistent history
        // remains in SQLite and is not deleted by this in-memory limit.
        while (liveComments.size > MAX_VISIBLE_LIVE_COMMENTS) {
            liveComments.removeAt(0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupTrace.mark("MainActivity.onCreate.begin")
        installSplashScreen()
        super.onCreate(savedInstanceState)
        StartupTrace.mark("MainActivity.onCreate.afterSuper")
        enableImmersiveFullscreen()
        // A cold launch clears old session history asynchronously in onStart.
        // The foreground LIVE service itself is never stopped or modified.
        clearHistoryOnFirstStart = savedInstanceState == null
        setContent {
            var showBrandSplash by remember { mutableStateOf(true) }
            var homeReady by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxSize()) {
                BotApp(
                    onHomeReady = { homeReady = true },
                    startupWorkEnabled = !showBrandSplash,
                    externalStatus = readerStatus.value,
                    liveComments = liveComments,
                    liveStats = panelStats.value,
                    liveHistory = liveHistory,
                    externalMuted = voiceMutedFromService.value,
                    onStart = { username, settings ->
                        liveComments.clear()
                        liveCommentIds.clear()
                        val intent = Intent(this@MainActivity, BotForegroundService::class.java)
                            .setAction(BotForegroundService.ACTION_START)
                            .putExtra(BotForegroundService.EXTRA_USERNAME, username)
                            .putExtra(BotForegroundService.EXTRA_READ_USERNAME, settings.readUsername)
                            .putExtra(BotForegroundService.EXTRA_USE_PROFILE_USERNAME, settings.useProfileUsername)
                            .putStringArrayListExtra(BotForegroundService.EXTRA_BLOCKED_WORDS, ArrayList(settings.blockedWords))
                            .putStringArrayListExtra(BotForegroundService.EXTRA_IGNORED_USERS, ArrayList(settings.ignoredUsers))
                            .putExtra(BotForegroundService.EXTRA_MAX_QUEUE, settings.maxQueueSize)
                            .putExtra(BotForegroundService.EXTRA_IGNORE_EMOJIS, settings.ignoreEmojis)
                            .putExtra(BotForegroundService.EXTRA_IGNORE_SYMBOLS, settings.ignoreSymbols)
                            .putExtra(BotForegroundService.EXTRA_ONLY_USERNAME, settings.onlyUsername)
                            .putExtra(BotForegroundService.EXTRA_VOLUME, settings.volume)
                            .putExtra(BotForegroundService.EXTRA_SPEED, settings.speed)
                            .putExtra(BotForegroundService.EXTRA_VOICE_ID, settings.voiceId)
                            .putExtra(BotForegroundService.EXTRA_SPEECH_PROVIDER, settings.speechProvider)
                            .putExtra(BotForegroundService.EXTRA_API_VOICE_ID, settings.apiVoiceId)
                            .putExtra(BotForegroundService.EXTRA_API_RANDOM_VOICE, settings.apiRandomVoice)
                            .putExtra(BotForegroundService.EXTRA_TIKFINITY_CHANNEL_ID, settings.tikFinityChannelId)
                            .putExtra(BotForegroundService.EXTRA_EDGE_VOICE_ID, settings.edgeVoiceId)
                            .putExtra(BotForegroundService.EXTRA_TIKTOK_VOICE_ID, settings.tikTokVoiceId)
                            .putExtra(BotForegroundService.EXTRA_SHERPA_VOICE_ID, settings.sherpaVoiceId)
                            .putExtra(BotForegroundService.EXTRA_FOLLOWER_ONLY, settings.followerOnlyChat)
                            .putExtra(BotForegroundService.EXTRA_READ_FOLLOWS, settings.readFollows)
                            .putExtra(BotForegroundService.EXTRA_READ_GIFTS, settings.readGifts)
                            .putExtra(BotForegroundService.EXTRA_READ_SHARES, settings.readShares)
                            .putExtra(BotForegroundService.EXTRA_SHARE_FOLLOWER_ONLY, settings.shareFollowerOnly)
                            .putExtra(BotForegroundService.EXTRA_READ_JOINS, settings.readJoins)
                            .putExtra(BotForegroundService.EXTRA_JOIN_FOLLOWER_ONLY, settings.joinFollowerOnly)
                            .putExtra(BotForegroundService.EXTRA_READ_LIKES, settings.readLikes)
                            .putExtra(BotForegroundService.EXTRA_RANDOM_VOICES, settings.randomVoices)
                            .putExtra(BotForegroundService.EXTRA_COMMANDS_ENABLED, settings.customCommandsEnabled)
                            .putStringArrayListExtra(BotForegroundService.EXTRA_CUSTOM_COMMANDS, ArrayList(settings.customCommands.map { "${it.key}=${it.value}" }))
                            .putExtra(BotForegroundService.EXTRA_WELCOME_ENABLED, settings.welcomeEnabled)
                            .putExtra(BotForegroundService.EXTRA_WELCOME_TEMPLATE, settings.welcomeTemplate)
                            .putExtra(BotForegroundService.EXTRA_GIFT_MINIMUM_REPEAT, settings.giftMinimumRepeatCount)
                            .putExtra(BotForegroundService.EXTRA_GIFT_TEMPLATE, settings.giftAlertTemplate)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                    },
                    onUpdateSettings = { settings ->
                        val intent = Intent(this@MainActivity, BotForegroundService::class.java)
                            .setAction(BotForegroundService.ACTION_UPDATE_SETTINGS)
                            .putExtra(BotForegroundService.EXTRA_READ_USERNAME, settings.readUsername)
                            .putExtra(BotForegroundService.EXTRA_USE_PROFILE_USERNAME, settings.useProfileUsername)
                            .putStringArrayListExtra(BotForegroundService.EXTRA_BLOCKED_WORDS, ArrayList(settings.blockedWords))
                            .putStringArrayListExtra(BotForegroundService.EXTRA_IGNORED_USERS, ArrayList(settings.ignoredUsers))
                            .putExtra(BotForegroundService.EXTRA_MAX_QUEUE, settings.maxQueueSize)
                            .putExtra(BotForegroundService.EXTRA_IGNORE_EMOJIS, settings.ignoreEmojis)
                            .putExtra(BotForegroundService.EXTRA_IGNORE_SYMBOLS, settings.ignoreSymbols)
                            .putExtra(BotForegroundService.EXTRA_ONLY_USERNAME, settings.onlyUsername)
                            .putExtra(BotForegroundService.EXTRA_VOLUME, settings.volume)
                            .putExtra(BotForegroundService.EXTRA_SPEED, settings.speed)
                            .putExtra(BotForegroundService.EXTRA_VOICE_ID, settings.voiceId)
                            .putExtra(BotForegroundService.EXTRA_SPEECH_PROVIDER, settings.speechProvider)
                            .putExtra(BotForegroundService.EXTRA_API_VOICE_ID, settings.apiVoiceId)
                            .putExtra(BotForegroundService.EXTRA_API_RANDOM_VOICE, settings.apiRandomVoice)
                            .putExtra(BotForegroundService.EXTRA_TIKFINITY_CHANNEL_ID, settings.tikFinityChannelId)
                            .putExtra(BotForegroundService.EXTRA_EDGE_VOICE_ID, settings.edgeVoiceId)
                            .putExtra(BotForegroundService.EXTRA_TIKTOK_VOICE_ID, settings.tikTokVoiceId)
                            .putExtra(BotForegroundService.EXTRA_SHERPA_VOICE_ID, settings.sherpaVoiceId)
                            .putExtra(BotForegroundService.EXTRA_FOLLOWER_ONLY, settings.followerOnlyChat)
                            .putExtra(BotForegroundService.EXTRA_READ_FOLLOWS, settings.readFollows)
                            .putExtra(BotForegroundService.EXTRA_READ_GIFTS, settings.readGifts)
                            .putExtra(BotForegroundService.EXTRA_READ_SHARES, settings.readShares)
                            .putExtra(BotForegroundService.EXTRA_SHARE_FOLLOWER_ONLY, settings.shareFollowerOnly)
                            .putExtra(BotForegroundService.EXTRA_READ_JOINS, settings.readJoins)
                            .putExtra(BotForegroundService.EXTRA_JOIN_FOLLOWER_ONLY, settings.joinFollowerOnly)
                            .putExtra(BotForegroundService.EXTRA_READ_LIKES, settings.readLikes)
                            .putExtra(BotForegroundService.EXTRA_RANDOM_VOICES, settings.randomVoices)
                            .putExtra(BotForegroundService.EXTRA_COMMANDS_ENABLED, settings.customCommandsEnabled)
                            .putStringArrayListExtra(BotForegroundService.EXTRA_CUSTOM_COMMANDS, ArrayList(settings.customCommands.map { "${it.key}=${it.value}" }))
                            .putExtra(BotForegroundService.EXTRA_WELCOME_ENABLED, settings.welcomeEnabled)
                            .putExtra(BotForegroundService.EXTRA_WELCOME_TEMPLATE, settings.welcomeTemplate)
                            .putExtra(BotForegroundService.EXTRA_GIFT_MINIMUM_REPEAT, settings.giftMinimumRepeatCount)
                            .putExtra(BotForegroundService.EXTRA_GIFT_TEMPLATE, settings.giftAlertTemplate)
                        startService(intent)
                    },
                    onStop = {
                        readerStatus.value = "Detenido"
                        clearLiveChat()
                        startService(Intent(this@MainActivity, BotForegroundService::class.java).setAction(BotForegroundService.ACTION_STOP))
                    },
                    onClearChat = { clearLiveChat() },
                    onSkipComment = { commentId ->
                        startService(
                            Intent(this@MainActivity, BotForegroundService::class.java)
                                .setAction(BotForegroundService.ACTION_SKIP_COMMENT)
                                .putExtra(BotForegroundService.EXTRA_COMMENT_ID, commentId)
                        )
                    },
                    onSetMuted = { muted ->
                        startService(Intent(this@MainActivity, BotForegroundService::class.java)
                            .setAction(BotForegroundService.ACTION_SET_MUTE)
                            .putExtra(BotForegroundService.EXTRA_MUTED, muted))
                    },
                    onTestVoice = { settings ->
                        val intent = Intent(this@MainActivity, BotForegroundService::class.java)
                            .setAction(BotForegroundService.ACTION_TEST_VOICE)
                            .putExtra(BotForegroundService.EXTRA_VOICE_ID, settings.voiceId)
                            .putExtra(BotForegroundService.EXTRA_SPEECH_PROVIDER, settings.speechProvider)
                            .putExtra(BotForegroundService.EXTRA_API_VOICE_ID, settings.apiVoiceId)
                            .putExtra(BotForegroundService.EXTRA_API_RANDOM_VOICE, settings.apiRandomVoice)
                            .putExtra(BotForegroundService.EXTRA_TIKFINITY_CHANNEL_ID, settings.tikFinityChannelId)
                            .putExtra(BotForegroundService.EXTRA_EDGE_VOICE_ID, settings.edgeVoiceId)
                            .putExtra(BotForegroundService.EXTRA_TIKTOK_VOICE_ID, settings.tikTokVoiceId)
                            .putExtra(BotForegroundService.EXTRA_SHERPA_VOICE_ID, settings.sherpaVoiceId)
                            .putExtra(BotForegroundService.EXTRA_VOLUME, settings.volume)
                            .putExtra(BotForegroundService.EXTRA_SPEED, settings.speed)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                    },
                    onDownloadVoice = { voiceId, onProgress, callback ->
                        lifecycleScope.launch {
                            runCatching {
                                when (voiceId) {
                                    SherpaSpeechEngine.POCKET_MODEL_KEY -> SherpaSpeechEngine.downloadPocketModel(this@MainActivity) { percent, stage ->
                                        runOnUiThread { onProgress(percent, stage) }
                                    }
                                    else -> PiperSpeechEngine.downloadVoice(this@MainActivity, voiceId) { percent, stage ->
                                        runOnUiThread { onProgress(percent, stage) }
                                    }
                                }
                            }
                                .onSuccess { runOnUiThread { callback(null) } }
                                .onFailure { error ->
                                    runOnUiThread { callback(error.message ?: "Error descargando la voz") }
                                }
                        }
                    },
                    onDeleteVoice = { voiceId, callback ->
                        lifecycleScope.launch {
                            runCatching { PiperSpeechEngine.deleteVoice(this@MainActivity, voiceId) }
                                .onSuccess { runOnUiThread { callback(null) } }
                                .onFailure { error ->
                                    runOnUiThread { callback(error.message ?: "No se pudo eliminar la voz") }
                                }
                        }
                    }
                )
                if (showBrandSplash) {
                    // Keep an opaque black backing layer throughout the intro
                    // fade, so Home is revealed only after the transition ends.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                    ) {
                        IntroAnimation(
                            appLista = homeReady,
                            onTerminado = { showBrandSplash = false }
                        )
                    }
                }
            }
        }
        StartupTrace.mark("MainActivity.setContent.submitted")
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveFullscreen()
    }

    private fun enableImmersiveFullscreen() {
        // Keep system bars visible while allowing Compose to draw edge-to-edge.
        // Scaffold and the navigation bar apply the corresponding safe insets.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        WindowInsetsControllerCompat(window, window.decorView).let { controller ->
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    override fun onStart() {
        super.onStart()
        val preferences = getSharedPreferences("tiklbot_preferences", Context.MODE_PRIVATE)
        readerStatus.value = preferences.getString("reader_status", readerStatus.value).orEmpty()
        voiceMutedFromService.value = preferences.getBoolean("voice_muted", false)

        val shouldClearOldHistory = clearHistoryOnFirstStart
        clearHistoryOnFirstStart = false
        lifecycleScope.launch {
            // Complete pending/manual or cold-launch clears before registering
            // the receiver and restoring history. This prevents old rows from
            // racing with newly arriving LIVE comments.
            chatClearJob?.join()
            if (shouldClearOldHistory) {
                withContext(Dispatchers.IO) {
                    val store = LiveChatHistoryStore(this@MainActivity)
                    try {
                        store.clear()
                    } finally {
                        store.close()
                    }
                }
            }

            if (!statusReceiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(BotForegroundService.ACTION_STATUS)
                    addAction(BotForegroundService.ACTION_COMMENT)
                    addAction(BotForegroundService.ACTION_COMMENT_SKIPPED)
                    addAction(BotForegroundService.ACTION_PANEL_STATS)
                    addAction(BotForegroundService.ACTION_HISTORY_UPDATED)
                }
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                else {
                    @Suppress("DEPRECATION")
                    registerReceiver(statusReceiver, filter)
                }
                statusReceiverRegistered = true
            }

            val generationAtLoad = liveChatGeneration
            val history = withContext(Dispatchers.IO) {
                val store = LiveChatHistoryStore(this@MainActivity)
                try {
                    store.getAll(MAX_VISIBLE_LIVE_COMMENTS)
                } finally {
                    store.close()
                }
            }
            // A manual clear/STOP may happen while the database read is active.
            if (generationAtLoad == liveChatGeneration) {
                history.forEach { comment ->
                    insertLiveComment(
                        LiveCommentUi(
                            id = comment.id,
                            username = comment.displayName,
                            message = comment.text,
                            avatarUrl = comment.avatarUrl,
                            replyToDisplayName = comment.replyToDisplayName,
                            receivedAt = comment.receivedAt,
                            isModerator = comment.isModerator,
                            isFollower = comment.isFollower == true,
                        )
                    )
                }
            }
            startService(Intent(this@MainActivity, BotForegroundService::class.java).setAction(BotForegroundService.ACTION_REQUEST_STATUS))
        }
    }

    override fun onDestroy() {
        // Avoid synchronous database work during Activity destruction.
        // Task removal and the next cold launch clear the stored session history.
        super.onDestroy()
    }

    override fun onStop() {
        if (statusReceiverRegistered) {
            unregisterReceiver(statusReceiver)
            statusReceiverRegistered = false
        }
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun BotApp(
    onHomeReady: () -> Unit,
    startupWorkEnabled: Boolean,
    externalStatus: String,
    liveComments: SnapshotStateList<LiveCommentUi>,
    liveStats: LiveSessionStatsSnapshot,
    liveHistory: List<LiveHistoryRecord>,
    externalMuted: Boolean,
    onStart: (String, ReaderSettings) -> Unit,
    onStop: () -> Unit,
    onClearChat: () -> Unit,
    onSkipComment: (String) -> Unit,
    onSetMuted: (Boolean) -> Unit,
    onUpdateSettings: (ReaderSettings) -> Unit,
    onTestVoice: (ReaderSettings) -> Unit,
    onDownloadVoice: (String, (Int, String) -> Unit, (String?) -> Unit) -> Unit,
    onDeleteVoice: (String, (String?) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val backgroundScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        withFrameNanos { }
        StartupTrace.mark("Home.firstFrame")
        onHomeReady()
    }
    val prefs = remember { context.getSharedPreferences("tiklbot_preferences", Context.MODE_PRIVATE) }
    LaunchedEffect(startupWorkEnabled) {
        if (startupWorkEnabled) StartupTrace.mark("Startup.deferredWork.enabled")
    }
    var showInitialSetup by remember { mutableStateOf(false) }
    LaunchedEffect(startupWorkEnabled) {
        if (!startupWorkEnabled) return@LaunchedEffect
        delay(5000)
        if (!prefs.getBoolean("initial_setup_completed", false)) showInitialSetup = true
    }
    var selectedThemeId by remember { mutableStateOf(prefs.getString("appearance_theme", "obsidian") ?: "obsidian") }
    var amoledEnabled by remember { mutableStateOf(prefs.getBoolean("amoled_mode", false)) }
    val baseAppTheme = AppThemePresets.byId(selectedThemeId)
    val appTheme = baseAppTheme.copy(
        background = Color.Black,
        panel = Color(0xFF0F0F0F),
        primary = Color.White,
        secondary = Color(0xFFE5E5E5),
        muted = Color(0xFF999999),
        surfaceVariant = Color(0xFF181818),
        glassBorder = Color(0xFF333333),
        gradient = listOf(Color.Black)
    )

    var username by remember { mutableStateOf("") }
    var recentUsernames by remember {
        val storedProfiles = prefs.getString("recent_usernames_order", null)?.split("|")?.filter { it.isNotBlank() }
            ?: prefs.getStringSet("recent_usernames", mutableSetOf<String>()).orEmpty().toList()
        val limitedProfiles = storedProfiles.distinctBy { it.lowercase() }.take(3)
        if (storedProfiles.size != limitedProfiles.size) {
            prefs.edit()
                .putStringSet("recent_usernames", limitedProfiles.toSet())
                .putString("recent_usernames_order", limitedProfiles.joinToString("|"))
                .apply()
        }
        mutableStateOf(limitedProfiles)
    }
    var recentAvatarUrls by remember {
        mutableStateOf(
            prefs.getStringSet("recent_user_avatars", emptySet()).orEmpty().mapNotNull { entry ->
                val parts = entry.split("\t", limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].startsWith("https://")) parts[0] to parts[1] else null
            }.toMap()
        )
    }
    var selectedProfileUsername by remember {
        mutableStateOf(prefs.getString("selected_profile", "").orEmpty().ifBlank { recentUsernames.firstOrNull().orEmpty() })
    }
    var profileAvatarUrl by remember { mutableStateOf<String?>(null) }
    var profileLookupBusy by remember { mutableStateOf(false) }
    var profileSearchNonce by remember { mutableIntStateOf(0) }
    var profileIsLive by remember { mutableStateOf<Boolean?>(null) }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var connectionsMenuExpanded by remember { mutableStateOf(false) }
    val recentLiveStatuses = remember { mutableStateMapOf<String, Boolean?>() }
    val profileLookupSemaphore = remember { Semaphore(2) }
    val normalizedProfileUsername = username.trim().removePrefix("@").substringBefore("/").trim()
    val cachedProfileAvatar = recentAvatarUrls[normalizedProfileUsername]
    val selectedProfileAvatar = recentAvatarUrls[selectedProfileUsername]
    val selectedProfileLive = recentLiveStatuses[selectedProfileUsername]
    LaunchedEffect(startupWorkEnabled, selectedProfileUsername) {
        if (!startupWorkEnabled) return@LaunchedEffect
        prefs.edit().putString("selected_profile", selectedProfileUsername).apply()
        if (selectedProfileUsername.isNotBlank()) {
            val live = profileLookupSemaphore.withPermit { TikTokProfileLookup.fetchLiveStatus(selectedProfileUsername) }
            recentLiveStatuses[selectedProfileUsername] = live
        }
    }
    LaunchedEffect(startupWorkEnabled, normalizedProfileUsername, profileSearchNonce) {
        if (!startupWorkEnabled) return@LaunchedEffect
        profileAvatarUrl = cachedProfileAvatar
            ?: normalizedProfileUsername.takeIf { it.isNotBlank() }?.let { prefs.getString("profile_avatar_cache_$it", null) }
        profileIsLive = null
        if (normalizedProfileUsername.isBlank()) {
            profileLookupBusy = false
        } else {
            profileLookupBusy = true
            delay(450)
            launch {
                profileIsLive = profileLookupSemaphore.withPermit {
                    TikTokProfileLookup.fetchLiveStatus(normalizedProfileUsername)
                }
            }
            val fetchedAvatar = profileLookupSemaphore.withPermit {
                TikTokProfileLookup.fetchAvatarUrl(normalizedProfileUsername)
            }
            if (!fetchedAvatar.isNullOrBlank()) {
                profileAvatarUrl = fetchedAvatar
                prefs.edit().putString("profile_avatar_cache_$normalizedProfileUsername", fetchedAvatar).apply()
                if (recentUsernames.any { it.equals(normalizedProfileUsername, true) }) {
                    recentAvatarUrls = recentAvatarUrls + (normalizedProfileUsername to fetchedAvatar)
                    prefs.edit().putStringSet(
                        "recent_user_avatars",
                        recentAvatarUrls.map { (name, avatar) -> "$name\t$avatar" }.toSet()
                    ).apply()
                }
            }
            profileLookupBusy = false
        }
    }
    LaunchedEffect(startupWorkEnabled, recentUsernames, selectedProfileUsername) {
        if (!startupWorkEnabled) return@LaunchedEffect
        recentUsernames.forEach { recent ->
            launch {
                recentLiveStatuses[recent] = profileLookupSemaphore.withPermit {
                    TikTokProfileLookup.fetchLiveStatus(recent)
                }
                // Load the selected profile too: it was previously skipped here,
                // so profiles restored from preferences could remain without an avatar.
                if (recentAvatarUrls.entries.none { (name, url) ->
                        name.equals(recent, ignoreCase = true) && url.isNotBlank()
                    }) {
                    val avatar = profileLookupSemaphore.withPermit {
                        TikTokProfileLookup.fetchAvatarUrl(recent)
                    }
                    if (!avatar.isNullOrBlank()) {
                        recentAvatarUrls = recentAvatarUrls + (recent to avatar)
                        prefs.edit().putStringSet("recent_user_avatars", recentAvatarUrls.map { (name, url) -> "$name\t$url" }.toSet()).apply()
                    }
                }
            }
        }
    }
    fun saveRecentProfile(cleanUsername: String, avatarUrl: String? = profileAvatarUrl) {
        val exists = recentUsernames.any { it.equals(cleanUsername, true) }
        recentUsernames = if (exists) recentUsernames else (recentUsernames + cleanUsername).take(3)
        if (!avatarUrl.isNullOrBlank()) recentAvatarUrls = recentAvatarUrls + (cleanUsername to avatarUrl)
        selectedProfileUsername = cleanUsername
        username = ""
        prefs.edit()
            .putStringSet("recent_usernames", recentUsernames.toSet())
            .putString("recent_usernames_order", recentUsernames.joinToString("|"))
            .putStringSet("recent_user_avatars", recentAvatarUrls.map { (name, url) -> "$name\t$url" }.toSet())
            .putString("selected_profile", cleanUsername)
            .putString("last_username", cleanUsername)
            .apply()
    }
    fun removeRecentProfile(cleanUsername: String) {
        recentUsernames = recentUsernames.filterNot { it.equals(cleanUsername, true) }
        recentAvatarUrls[cleanUsername]?.let { avatar ->
            backgroundScope.launch(Dispatchers.IO) {
                context.imageLoader.diskCache?.remove(avatar)
            }
        }
        recentAvatarUrls = recentAvatarUrls.filterKeys { !it.equals(cleanUsername, true) }
        recentLiveStatuses.remove(cleanUsername)
        val nextSelected = if (selectedProfileUsername.equals(cleanUsername, true)) recentUsernames.firstOrNull().orEmpty() else selectedProfileUsername
        selectedProfileUsername = nextSelected
        prefs.edit()
            .putStringSet("recent_usernames", recentUsernames.toSet())
            .putString("recent_usernames_order", recentUsernames.joinToString("|"))
            .putStringSet("recent_user_avatars", recentAvatarUrls.map { (name, url) -> "$name\t$url" }.toSet())
            .putString("selected_profile", nextSelected)
            .apply()
    }
    var readUsername by remember { mutableStateOf(prefs.getBoolean("read_username", true)) }
    var readAccountUsername by remember { mutableStateOf(prefs.getBoolean("read_account_username", true)) }
    var onlyUsername by remember { mutableStateOf(prefs.getBoolean("only_username", false)) }
    var ignoreEmojis by remember { mutableStateOf(prefs.getBoolean("ignore_emojis", true)) }
    var ignoreSymbols by remember { mutableStateOf(prefs.getBoolean("ignore_symbols", false)) }
    var followerOnlyChat by remember { mutableStateOf(prefs.getBoolean("follower_only_chat", true)) }
    var readFollows by remember { mutableStateOf(prefs.getBoolean("read_follows", false)) }
    var readGifts by remember { mutableStateOf(prefs.getBoolean("read_gifts", true)) }
    var readShares by remember { mutableStateOf(prefs.getBoolean("read_shares", true)) }
    var shareFollowerOnly by remember { mutableStateOf(prefs.getBoolean("share_follower_only", false)) }
    var readJoins by remember { mutableStateOf(prefs.getBoolean("read_joins", true)) }
    var joinFollowerOnly by remember { mutableStateOf(prefs.getBoolean("join_follower_only", false)) }
    var readLikes by remember { mutableStateOf(prefs.getBoolean("read_likes", true)) }
    var randomVoices by remember { mutableStateOf(prefs.getBoolean("random_voices", false)) }
    var customCommandsEnabled by remember { mutableStateOf(prefs.getBoolean("custom_commands_enabled", false)) }
    var customCommandsText by remember {
        mutableStateOf(
            prefs.getString(
                "custom_commands",
                "!redes=Mis redes están en mi perfil.\n!discord=Únete a mi comunidad de Discord.\n!youtube=Encuentra mis videos en YouTube.\n!horario=Consulta mi horario en el perfil."
            ).orEmpty()
        )
    }
    var customCommandEntries by remember {
        mutableStateOf(loadCustomCommandEntries(customCommandsText, prefs))
    }
    var welcomeEnabled by remember { mutableStateOf(prefs.getBoolean("welcome_enabled", false)) }
    var welcomeTemplate by remember { mutableStateOf(prefs.getString("welcome_template", "¡Bienvenido al LIVE, {user}!").orEmpty()) }
    var giftMinimumRepeat by remember { mutableStateOf(prefs.getInt("gift_minimum_repeat", 1).toString()) }
    var giftAlertTemplate by remember { mutableStateOf(prefs.getString("gift_alert_template", "").orEmpty()) }
    var maxQueue by remember { mutableStateOf(prefs.getInt("max_queue", 30).toString()) }
    var blockedWords by remember { mutableStateOf(prefs.getString("blocked_words", "").orEmpty()) }
    var ignoredUsers by remember { mutableStateOf(prefs.getString("ignored_users", "").orEmpty()) }
    var volume by remember { mutableFloatStateOf(prefs.getFloat("volume", 0.90f).coerceIn(0f, 1f)) }
    var voiceMuted by remember { mutableStateOf(prefs.getBoolean("voice_muted", false)) }
    var speed by remember { mutableFloatStateOf(prefs.getFloat("speed", 1.0f).coerceIn(0.65f, 1.5f)) }
    var voiceId by remember {
        mutableStateOf(prefs.getString("voice_id", PiperVoiceCatalog.DEFAULT_VOICE_ID) ?: PiperVoiceCatalog.DEFAULT_VOICE_ID)
    }
    var speechProvider by remember { mutableStateOf(prefs.getString("speech_provider", "edge") ?: "edge") }
    var apiVoiceId by remember { mutableStateOf(prefs.getString("api_voice_id", "es_mx_002") ?: "es_mx_002") }
    var apiRandomVoice by remember { mutableStateOf(prefs.getBoolean("api_random_voice", false)) }
    var tikFinityChannelId by remember { mutableStateOf(prefs.getString("tikfinity_channel_id", "0") ?: "0") }
    var edgeVoiceId by remember { mutableStateOf(prefs.getString("edge_voice_id", EdgeTtsVoiceCatalog.DEFAULT_VOICE_ID) ?: EdgeTtsVoiceCatalog.DEFAULT_VOICE_ID) }
    var tikTokVoiceId by remember { mutableStateOf(prefs.getString("tiktok_voice_id", TikTokTtsVoiceCatalog.DEFAULT_VOICE_ID) ?: TikTokTtsVoiceCatalog.DEFAULT_VOICE_ID) }
    var sherpaVoiceId by remember { mutableIntStateOf(prefs.getInt("sherpa_voice_id", 5).coerceIn(0, 9)) }
    var pocketInstalled by remember { mutableStateOf(false) }
    var customVoices by remember { mutableStateOf(SherpaCustomVoiceStore.list(context)) }
    var selectedCustomVoiceId by remember { mutableStateOf(SherpaCustomVoiceStore.selectedId(context)) }
    var allowCustomVoiceImport by remember { mutableStateOf(false) }
    var showCustomVoiceImportDialog by remember { mutableStateOf(false) }
    var customVoiceName by remember { mutableStateOf("Mi voz personalizada") }
    var importingCustomVoice by remember { mutableStateOf(false) }
    var showDeleteCustomVoiceDialog by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf("") }
    val customVoiceAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importingCustomVoice = true
            voiceError = ""
            backgroundScope.launch {
                try {
                    val profile = withContext(Dispatchers.IO) {
                        SherpaCustomVoiceStore.importSample(context, uri, customVoiceName)
                    }
                    customVoices = SherpaCustomVoiceStore.list(context)
                    selectedCustomVoiceId = profile.id
                    SherpaCustomVoiceStore.select(context, profile.id)
                    allowCustomVoiceImport = false
                    voiceError = "Voz «${profile.name}» creada y guardada en este dispositivo."
                } catch (error: Exception) {
                    voiceError = error.message ?: "No se pudo importar la muestra de voz."
                } finally {
                    importingCustomVoice = false
                }
            }
        }
    }
    var apiVoiceMenuExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Detenido") }
    var voiceInstalled by remember(voiceId) { mutableStateOf(false) }
    var voiceInstallStatuses by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(startupWorkEnabled, voiceId) {
        if (!startupWorkEnabled) return@LaunchedEffect
        voiceInstalled = withContext(Dispatchers.IO) {
            PiperSpeechEngine.isVoiceInstalled(context, voiceId)
        }
    }
    LaunchedEffect(startupWorkEnabled) {
        if (!startupWorkEnabled) return@LaunchedEffect
        val state = withContext(Dispatchers.IO) {
            SherpaSpeechEngine.isPocketModelInstalled(context) to SherpaCustomVoiceStore.list(context)
        }
        pocketInstalled = state.first
        customVoices = state.second
        selectedCustomVoiceId = SherpaCustomVoiceStore.selectedId(context)
    }
    val selectedProviderReady = when (speechProvider) {
        "piper" -> voiceInstalled
        "sherpa" -> pocketInstalled && selectedCustomVoiceId != null
        else -> true
    }
    var downloading by remember { mutableStateOf(false) }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(voiceMenuExpanded) {
        if (voiceMenuExpanded) {
            voiceInstallStatuses = withContext(Dispatchers.IO) {
                PiperVoiceCatalog.voices.associate { voice ->
                    voice.id to PiperSpeechEngine.isVoiceInstalled(context, voice.id)
                }
            }
        }
    }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var downloadStage by remember { mutableStateOf("") }
    var showDeleteVoiceDialog by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDjMusic by remember { mutableStateOf(false) }
    var musicScreenInitialized by remember { mutableStateOf(false) }
    var showVoiceControls by remember { mutableStateOf(false) }
    var showConnectionPlatforms by remember { mutableStateOf(false) }
    var showConnectionProfiles by remember { mutableStateOf(false) }
    var showProfileSearchSheet by remember { mutableStateOf(false) }
    val voiceSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val profilesSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showPanelHistory by remember { mutableStateOf(false) }
    var selectedHomeActivityTab by remember { mutableStateOf("Chat") }
    var selectedSettingsCategory by remember { mutableStateOf<String?>(null) }
  var selectedSettingsGroup by remember { mutableStateOf<String?>(null) }
    var showAppearanceSubpage by remember { mutableStateOf(false) }
    var appLanguageTag by remember { mutableStateOf(prefs.getString("app_language", "es") ?: "es") }
    var languageMenuExpanded by remember { mutableStateOf(false) }
    var settingsSearchQuery by remember { mutableStateOf("") }
    var cacheClearedMessage by remember { mutableStateOf("") }
    var showComingSoonDialog by remember { mutableStateOf(false) }
    var comingSoonSection by remember { mutableStateOf("") }
    var appUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var autoCheckUpdatesOnOpen by remember { mutableStateOf(prefs.getBoolean("auto_update_check_on_open", true)) }
    var autoUpdateCheckPerformed by remember { mutableStateOf(false) }
    var diagnosticExportBusy by remember { mutableStateOf(false) }
    var diagnosticExportError by remember { mutableStateOf("") }
    var appUpdateStatus by remember { mutableStateOf(if (prefs.getBoolean("auto_update_check_on_open", true)) "Buscando actualizaciones oficiales…" else "Comprobación automática desactivada. Puedes comprobar manualmente.") }
    var appUpdateBusy by remember { mutableStateOf(false) }
    var showAppUpdateDialog by remember { mutableStateOf(false) }
    var downloadedUpdatePath by remember { mutableStateOf<String?>(null) }
    val updateScope = rememberCoroutineScope()
    val homeScrollState = rememberScrollState()
    val settingsListState = rememberLazyListState()
    LaunchedEffect(showSettings, selectedSettingsCategory, selectedSettingsGroup, showAppearanceSubpage) {
        if (showSettings) settingsListState.scrollToItem(0)
    }

    fun buildReaderSettings(): ReaderSettings = ReaderSettings(
        readUsername = readUsername,
        useProfileUsername = readAccountUsername,
        blockedWords = splitList(blockedWords).toSet(),
        ignoredUsers = splitList(ignoredUsers).toSet(),
        maxQueueSize = maxQueue.toIntOrNull()?.coerceIn(5, 100) ?: 30,
        ignoreEmojis = ignoreEmojis,
        ignoreSymbols = ignoreSymbols,
        onlyUsername = onlyUsername,
        volume = volume,
        speed = speed,
        voiceId = voiceId,
        speechProvider = speechProvider,
        apiVoiceId = apiVoiceId,
        apiRandomVoice = apiRandomVoice,
        tikFinityChannelId = tikFinityChannelId.trim().ifBlank { "0" },
        edgeVoiceId = edgeVoiceId,
        tikTokVoiceId = tikTokVoiceId,
        sherpaVoiceId = sherpaVoiceId,
        followerOnlyChat = followerOnlyChat,
        readFollows = readFollows,
        readGifts = readGifts,
        readShares = readShares,
        shareFollowerOnly = shareFollowerOnly,
        readJoins = readJoins,
        joinFollowerOnly = joinFollowerOnly,
        readLikes = readLikes,
        randomVoices = randomVoices,
        customCommandsEnabled = customCommandsEnabled,
        customCommands = if (customCommandsEnabled) ChatCommandParser.parseConfig(customCommandsText) else emptyMap(),
        welcomeEnabled = welcomeEnabled,
        welcomeTemplate = welcomeTemplate,
        giftMinimumRepeatCount = giftMinimumRepeat.toIntOrNull()?.coerceIn(1, 999) ?: 1,
        giftAlertTemplate = giftAlertTemplate
    )

    fun startAppUpdate() {
        val update = appUpdate ?: return
        updateScope.launch {
            appUpdateBusy = true
            appUpdateStatus = "Descargando y verificando la actualización…"
            try {
                val cached = downloadedUpdatePath?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
                val apk = cached ?: withContext(Dispatchers.IO) {
                    AppUpdateManager.downloadAndVerify(context, update)
                }.also { downloadedUpdatePath = it.absolutePath }
                val installerOpened = AppUpdateManager.installOrOpenPermissionSettings(context, apk)
                appUpdateStatus = if (installerOpened) {
                    "Instalador de Android abierto. Confirma la actualización para conservar tus datos."
                } else {
                    "Autoriza a Tik Tok Reader a instalar aplicaciones y vuelve aquí para pulsar INSTALAR ACTUALIZACIÓN."
                }
                if (installerOpened) showAppUpdateDialog = false
            } catch (error: Exception) {
                appUpdateStatus = "No se pudo actualizar: ${error.message ?: "error desconocido"}"
            } finally {
                appUpdateBusy = false
            }
        }
    }

    fun checkAppUpdateManually() {
        updateScope.launch {
            appUpdateBusy = true
            appUpdateStatus = "Comprobando la versión instalada contra GitHub Releases…"
            try {
                val latest = withContext(Dispatchers.IO) { AppUpdateManager.checkForUpdate(context) }
                appUpdate = latest
                downloadedUpdatePath = null
                appUpdateStatus = if (latest == null) {
                    "No hay una versión más reciente. Tu versionCode está actualizado."
                } else {
                    "Nueva versión ${latest.versionName} (código ${latest.versionCode}) disponible."
                }
                showAppUpdateDialog = latest != null
            } catch (error: Exception) {
                DiagnosticsLogger.recordException(context, "Comprobación de actualizaciones", error)
                appUpdate = null
                downloadedUpdatePath = null
                showAppUpdateDialog = false
                appUpdateStatus = "No se pudo consultar GitHub. Comprueba tu conexión e inténtalo de nuevo. Detalle: ${error.message ?: "error desconocido"}"
            } finally {
                appUpdateBusy = false
            }
        }
    }

    fun exportDiagnosticReport() {
        updateScope.launch {
            diagnosticExportBusy = true
            diagnosticExportError = ""
            try {
                val reportFile = withContext(Dispatchers.IO) {
                    val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                    val recentLogs = runCatching {
                        ProcessBuilder("logcat", "-d", "-t", "250", "--pid=${android.os.Process.myPid()}")
                            .redirectErrorStream(true)
                            .start()
                            .inputStream.bufferedReader().use { it.readText() }
                    }.getOrElse { "No fue posible leer el registro local: ${it.message ?: "acceso no disponible"}" }
                    val sensitiveLogLine = Regex("""(?i)(comment|username|display.?name|avatar|cookie|ttwid|authorization|token|password|secret|webhook|api[_-]?key)""")
                    val sanitizedLogs = recentLogs.lineSequence()
                        .map { line ->
                            if (sensitiveLogLine.containsMatchIn(line)) "[REDACTED — línea con posible dato privado]"
                            else line
                        }
                        .toList()
                        .takeLast(250)
                        .joinToString("\n")
                    val exceptionReports = DiagnosticsLogger.readRecentExceptions(context)
                    val report = buildString {
                        appendLine("TIK TOK READER — INFORME DE DIAGNÓSTICO")
                        appendLine("Generado: ${System.currentTimeMillis()}")
                        appendLine("Aplicación: ${packageInfo.versionName} (${packageInfo.versionCode})")
                        appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL}")
                        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                        appendLine("Estado LIVE: $status")
                        appendLine("Proveedor de voz: " + if (speechProvider == "sherpa") "Clonador de voz" else speechProvider)
                        appendLine("Tema: $selectedThemeId")
                        appendLine("Estado del actualizador: $appUpdateStatus")
                        appendLine()
                        appendLine("PRIVACIDAD")
                        appendLine("Se filtran del registro líneas que contienen etiquetas habituales de nombres, comentarios, cookies o credenciales.")
                        appendLine("Los informes de excepciones también se filtran y se guardan localmente en el almacenamiento privado de la app.")
                        appendLine("Revisa el archivo antes de compartirlo para confirmar que no contiene información que prefieras mantener privada.")
                        appendLine()
                        appendLine("CIERRES INESPERADOS Y EXCEPCIONES (hasta 10 informes)")
                        appendLine(exceptionReports)
                        appendLine()
                        appendLine("REGISTRO RECIENTE DE LA APP (hasta 250 líneas)")
                        appendLine(sanitizedLogs.ifBlank { "No hay registros recientes disponibles." })
                    }
                    val directory = File(context.cacheDir, "diagnostics").apply { mkdirs() }
                    File(directory, "tik-tok-reader-diagnostico-${System.currentTimeMillis()}.txt").apply { writeText(report) }
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", reportFile)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Informe de diagnóstico — Tik Tok Reader")
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(context.contentResolver, "Informe de diagnóstico", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(shareIntent, "Compartir informe de diagnóstico"))
            } catch (error: Exception) {
                DiagnosticsLogger.recordException(context, "Exportar informe de diagnóstico", error)
                diagnosticExportError = "No se pudo generar el informe: ${error.message ?: "error desconocido"}"
            } finally {
                diagnosticExportBusy = false
            }
        }
    }

    val updaterLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(updaterLifecycleOwner, startupWorkEnabled) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (startupWorkEnabled && event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !appUpdateBusy) {
                if (downloadedUpdatePath != null && (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls())) {
                    startAppUpdate()
                } else if (autoCheckUpdatesOnOpen && !autoUpdateCheckPerformed) {
                    autoUpdateCheckPerformed = true
                    checkAppUpdateManually()
                }
            }
        }
        updaterLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { updaterLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(externalStatus) { status = externalStatus }
    LaunchedEffect(startupWorkEnabled, selectedProfileUsername) {
        if (startupWorkEnabled) prefs.edit().putString("last_username", selectedProfileUsername).apply()
    }
    LaunchedEffect(startupWorkEnabled, voiceMuted) {
        if (startupWorkEnabled) prefs.edit().putBoolean("voice_muted", voiceMuted).apply()
    }
    LaunchedEffect(externalMuted) { voiceMuted = externalMuted }
    LaunchedEffect(startupWorkEnabled, readUsername, readAccountUsername, onlyUsername, ignoreEmojis, ignoreSymbols, followerOnlyChat, readFollows, readGifts, readShares, shareFollowerOnly, readJoins, joinFollowerOnly, readLikes, randomVoices, maxQueue, blockedWords, ignoredUsers, volume, speed, voiceId, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId, sherpaVoiceId) {
        if (!startupWorkEnabled) return@LaunchedEffect
        prefs.edit()
            .putBoolean("follower_only_chat", followerOnlyChat)
            .putBoolean("read_follows", readFollows)
            .putBoolean("read_gifts", readGifts)
            .putBoolean("read_shares", readShares)
            .putBoolean("share_follower_only", shareFollowerOnly)
            .putBoolean("read_joins", readJoins)
            .putBoolean("join_follower_only", joinFollowerOnly)
            .putBoolean("read_likes", readLikes)
            .putBoolean("random_voices", randomVoices)
            .putString("speech_provider", speechProvider)
            .putString("api_voice_id", apiVoiceId)
            .putBoolean("api_random_voice", apiRandomVoice)
            .putString("tikfinity_channel_id", tikFinityChannelId)
            .putString("edge_voice_id", edgeVoiceId)
            .putString("tiktok_voice_id", tikTokVoiceId)
            .putInt("sherpa_voice_id", sherpaVoiceId)
            .apply()
    }

    LaunchedEffect(startupWorkEnabled, readUsername, readAccountUsername, onlyUsername, ignoreEmojis, ignoreSymbols, maxQueue, blockedWords, ignoredUsers, volume, speed, voiceId, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId, sherpaVoiceId) {
        if (!startupWorkEnabled) return@LaunchedEffect
        prefs.edit()
            .putBoolean("read_username", readUsername)
            .putBoolean("read_account_username", readAccountUsername)
            .putBoolean("only_username", onlyUsername)
            .putBoolean("ignore_emojis", ignoreEmojis)
            .putBoolean("ignore_symbols", ignoreSymbols)
            .putInt("max_queue", maxQueue.toIntOrNull()?.coerceIn(5, 100) ?: 30)
            .putString("blocked_words", blockedWords)
            .putString("ignored_users", ignoredUsers)
            .putFloat("volume", volume)
            .putFloat("speed", speed)
            .putString("voice_id", voiceId)
            .putString("edge_voice_id", edgeVoiceId)
            .putString("tiktok_voice_id", tikTokVoiceId)
            .apply()
    }

    LaunchedEffect(startupWorkEnabled, customCommandsEnabled, customCommandsText, customCommandEntries, welcomeEnabled, welcomeTemplate, giftMinimumRepeat, giftAlertTemplate) {
        if (!startupWorkEnabled) return@LaunchedEffect
        customCommandEntries.forEach { entry ->
            prefs.edit().putString("custom_command_title_${entry.trigger}", entry.title).apply()
        }
        prefs.edit()
            .putBoolean("custom_commands_enabled", customCommandsEnabled)
            .putString("custom_commands", customCommandsText)
            .putBoolean("welcome_enabled", welcomeEnabled)
            .putString("welcome_template", welcomeTemplate)
            .putInt("gift_minimum_repeat", giftMinimumRepeat.toIntOrNull()?.coerceIn(1, 999) ?: 1)
            .putString("gift_alert_template", giftAlertTemplate)
            .apply()
    }

    val selectedVoice = PiperVoiceCatalog.find(voiceId)
    val apiVoiceItems = when (speechProvider) {
        "edge" -> EdgeTtsVoiceCatalog.voices.map { Triple(it.id, it.name, it.description) }
        "tiktok" -> TikTokTtsVoiceCatalog.voices.map { Triple(it.id, it.name, it.description) }
        else -> TikFinityVoiceCatalog.voices.map { Triple(it.id, it.name, it.description) }
    }
    val selectedApiVoiceId = when (speechProvider) { "edge" -> edgeVoiceId; "tiktok" -> tikTokVoiceId; else -> apiVoiceId }
    val selectedApiVoiceName = apiVoiceItems.firstOrNull { it.first == selectedApiVoiceId }?.second ?: apiVoiceItems.first().second
    val connected = status.contains("Conectado", true) && !status.contains("no se pudo", true)
    LaunchedEffect(
        connected, readUsername, readAccountUsername, onlyUsername, ignoreEmojis, ignoreSymbols, followerOnlyChat,
        readFollows, readGifts, readShares, shareFollowerOnly, readJoins, joinFollowerOnly, readLikes,
        randomVoices, maxQueue, blockedWords, ignoredUsers,
        speed, voiceId, voiceInstalled, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId, sherpaVoiceId, customCommandsEnabled, customCommandsText,
        welcomeEnabled, welcomeTemplate, giftMinimumRepeat, giftAlertTemplate
    ) {
        if (connected && selectedProviderReady) {
            delay(180)
            onUpdateSettings(buildReaderSettings())
        }
    }
    // Volume changes are applied immediately to the active AudioTrack; don't debounce slider input.
    LaunchedEffect(volume, connected, selectedProviderReady) {
        if (connected && selectedProviderReady) onUpdateSettings(buildReaderSettings())
    }
    val pulse by animateFloatAsState(if (connected) 1f else 0.72f, label = "statusPulse")

    CompositionLocalProvider(LocalAppThemeColors provides appTheme) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White, onPrimary = Color.Black,
            secondary = Color.White, onSecondary = Color.Black,
            primaryContainer = Color.White, onPrimaryContainer = Color.Black,
            secondaryContainer = Color.White, onSecondaryContainer = Color.Black,
            tertiaryContainer = Color.White, onTertiaryContainer = Color.Black,
            background = Color.Black, onBackground = Color.White,
            surface = appTheme.panel, onSurface = Color.White,
            surfaceVariant = appTheme.surfaceVariant, onSurfaceVariant = appTheme.muted
        )
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null
            ) { focusManager.clearFocus() }
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = Color.White,
                topBar = {
                    if (!showSettings && !showDjMusic) {
                    TopAppBar(
                        title = {
                            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                                Text(
                                    if (appLanguageTag.startsWith("es")) "Inicio" else "Home",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                    lineHeight = 28.sp,
                                    maxLines = 1
                                )
                                Text(
                                    "Tik Tok Reader",
                                    color = Color(0xFF8E8E93),
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 1
                                )
                            }
                        },
                        actions = {
                            val profileAvatarScale by animateFloatAsState(
                                targetValue = if (showConnectionProfiles) 0.94f else 1f,
                                animationSpec = tween(durationMillis = 180),
                                label = "profileAvatarPress"
                            )
                            Row(
                                modifier = Modifier.padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box {
                                    Surface(
                                        onClick = { connectionsMenuExpanded = false; showConnectionPlatforms = true },
                                        modifier = Modifier.size(44.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color(0xFF0F0F0F),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222)),
                                        shadowElevation = 0.dp
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            DesignSvgIcon("connections", Modifier.size(22.dp), Color.White, stringResource(R.string.home_connections_accessibility))
                                            Box(
                                                Modifier.align(Alignment.BottomEnd).padding(5.dp).size(5.dp)
                                                    .clip(CircleShape).background(if (connected) Color.White else Color(0xFF8E8E93))
                                                    .border(1.dp, appTheme.panel, CircleShape)
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = connectionsMenuExpanded,
                                        onDismissRequest = { connectionsMenuExpanded = false },
                                        modifier = Modifier
                                            .background(
                                                appTheme.panel,
                                                RoundedCornerShape(20.dp)
                                            )
                                            .border(1.dp, appTheme.secondary.copy(alpha = .25f), RoundedCornerShape(20.dp))
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(stringResource(R.string.home_connections), modifier = Modifier.weight(1f), color = appTheme.secondary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.sp)
                                            Text(stringResource(R.string.home_platforms), color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                        }
                                        HorizontalDivider(color = Color.White.copy(alpha = .10f))
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Image(painterResource(R.drawable.platform_tiktok), contentDescription = "TikTok", modifier = Modifier.size(23.dp))
                                                    Text("TikTok", modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                                    Icon(Icons.Default.CheckCircle, null, tint = appTheme.secondary, modifier = Modifier.size(18.dp))
                                                }
                                            },
                                            onClick = { connectionsMenuExpanded = false }
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Image(painterResource(R.drawable.platform_twitch), contentDescription = "Twitch", modifier = Modifier.size(23.dp))
                                                    Text("Twitch", modifier = Modifier.weight(1f), color = appTheme.muted)
                                                    Text(stringResource(R.string.home_coming_soon), color = appTheme.muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                }
                                            },
                                            enabled = false,
                                            onClick = {}
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Image(painterResource(R.drawable.platform_kick), contentDescription = "Kick", modifier = Modifier.size(23.dp))
                                                    Text("Kick", modifier = Modifier.weight(1f), color = appTheme.muted)
                                                    Text(stringResource(R.string.home_coming_soon_badge), color = appTheme.muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                }
                                            },
                                            enabled = false,
                                            onClick = {}
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Image(painterResource(R.drawable.platform_youtube), contentDescription = "YouTube", modifier = Modifier.size(23.dp))
                                                    Text("YouTube", modifier = Modifier.weight(1f), color = appTheme.muted)
                                                    Text("PRÓXIMAMENTE", color = appTheme.muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                }
                                            },
                                            enabled = false,
                                            onClick = {}
                                        )
                                    }
                                }
                                Box {
                                Surface(
                                    modifier = Modifier.padding(end = 2.dp).size(44.dp)
                                        .graphicsLayer { scaleX = profileAvatarScale; scaleY = profileAvatarScale }
                                        .clickable { profileMenuExpanded = false; showConnectionProfiles = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFF0F0F0F),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        DesignSvgIcon("profile", Modifier.size(22.dp), Color.White, stringResource(R.string.home_profiles))
                                        if (selectedProfileLive == true) Box(
                                            Modifier.align(Alignment.BottomEnd).padding(5.dp).size(6.dp).clip(CircleShape)
                                                .background(Color.White).border(1.dp, Color(0xFF0F0F0F), CircleShape)
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = profileMenuExpanded,
                                    onDismissRequest = { profileMenuExpanded = false },
                                    modifier = Modifier
                                        .background(
                                            appTheme.panel,
                                            RoundedCornerShape(22.dp)
                                        )
                                        .border(1.dp, appTheme.glassBorder, RoundedCornerShape(22.dp))
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(stringResource(R.string.home_profiles), color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = .9.sp)
                                            Text(stringResource(R.string.home_switch_account), color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                        }
                                        Surface(shape = RoundedCornerShape(20.dp), color = appTheme.primary.copy(alpha = .16f), border = androidx.compose.foundation.BorderStroke(1.dp, appTheme.primary.copy(alpha = .30f))) {
                                            Text("${recentUsernames.size}/3", modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = Color.White.copy(alpha = .10f))
                                    if (recentUsernames.isEmpty()) DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_add_profile_connection)) },
                                        onClick = { profileMenuExpanded = false },
                                        enabled = false
                                    ) else recentUsernames.forEach { recent ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                                    AsyncImage(model = tikTokAvatarImageRequest(context, recentAvatarUrls[recent]), contentDescription = null, modifier = Modifier.size(34.dp).clip(CircleShape).background(appTheme.surfaceVariant), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                                    Column(Modifier.weight(1f)) {
                                                        Text("@$recent", fontWeight = if (recent.equals(selectedProfileUsername, true)) FontWeight.Bold else FontWeight.Normal)
                                                        Text(if (recentLiveStatuses[recent] == true) "EN LIVE" else if (recentLiveStatuses[recent] == false) "FUERA DE LIVE" else "Estado sin consultar", style = MaterialTheme.typography.labelSmall, color = appTheme.muted)
                                                    }
                                                    if (recent.equals(selectedProfileUsername, true)) Icon(Icons.Default.Check, null, tint = appTheme.primary)
                                                }
                                            },
                                            trailingIcon = {
                                                IconButton(onClick = { removeRecentProfile(recent) }) { Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.home_delete_profile_accessibility, recent), tint = appTheme.muted) }
                                            },
                                            onClick = { selectedProfileUsername = recent; username = ""; profileMenuExpanded = false }
                                        )
                                    }
                                }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().background(Color.Black),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Black,
                            titleContentColor = Color.White,
                            actionIconContentColor = appTheme.secondary
                        )
                    )
                    }
                },
                bottomBar = {
                    FloatingBottomNavigationBar(
                        selectedHome = !showSettings && !showDjMusic,
                        selectedDjMusic = showDjMusic,
                        selectedSoundEffects = false,
                        selectedSettings = showSettings,
                        onHomeClick = { showSettings = false; showDjMusic = false },
                        onDjMusicClick = { musicScreenInitialized = true; showSettings = false; showDjMusic = true },
                        onSettingsClick = { showSettings = true; showDjMusic = false; selectedSettingsCategory = null; selectedSettingsGroup = null; showAppearanceSubpage = false; settingsSearchQuery = "" },
                        onSoundEffectsClick = {
                            comingSoonSection = "Sonidos"
                            showComingSoonDialog = true
                        }
                    )
                }
            ) { padding ->
                // Respect status/navigation bars and the measured bottom navigation height.
                Box(Modifier.fillMaxSize().padding(padding)) {
                    if (showConnectionPlatforms) {
                        ModalBottomSheet(
                            onDismissRequest = { showConnectionPlatforms = false },
                            containerColor = Color(0xFF0F0F0F), contentColor = Color.White,
                            scrimColor = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                            dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 10.dp).size(38.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444))) }
                        ) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Plataformas", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                Text("Elige dónde leer tu chat", color = Color(0xFF8E8E93), fontSize = 13.sp)
                                listOf("TikTok" to "Disponible", "Twitch" to "Próximamente", "Kick" to "Próximamente", "YouTube" to "Próximamente").forEach { (platform, availability) ->
                                    val available = platform == "TikTok"
                                    Surface(onClick = { if (available) showConnectionPlatforms = false }, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(14.dp), color = if (available) Color(0xFF161616) else Color.Transparent, border = androidx.compose.foundation.BorderStroke(if (available) 1.dp else 0.dp, if (available) Color(0xFF333333) else Color.Transparent)) {
                                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) { Text(platform.first().toString(), color = Color.White, fontWeight = FontWeight.Bold) }
                                            Text(platform, modifier = Modifier.weight(1f), color = if (available) Color.White else Color(0xFF777777), fontWeight = FontWeight.SemiBold)
                                            Text(if (available) "Disponible ✓" else availability, color = Color(0xFF8E8E93), fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showConnectionProfiles) {
                        ModalBottomSheet(
                            onDismissRequest = { showConnectionProfiles = false },
                            sheetState = profilesSheetState,
                            containerColor = Color(0xFF0F0F0F), contentColor = Color.White,
                            scrimColor = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                            dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 10.dp).size(38.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444))) }
                        ) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Tus perfiles", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                        Text("Cambia de cuenta al instante", color = Color(0xFF8E8E93), fontSize = 13.sp)
                                    }
                                    Text(recentUsernames.size.toString() + "/3", color = Color(0xFF8E8E93), fontSize = 12.sp)
                                }
                                recentUsernames.forEach { profileName ->
                                    val selected = profileName.equals(selectedProfileUsername, true)
                                    Surface(onClick = { if (!connected) { selectedProfileUsername = profileName; username = ""; showConnectionProfiles = false } }, modifier = Modifier.fillMaxWidth().height(62.dp), shape = RoundedCornerShape(15.dp), color = if (selected) Color(0xFF161616) else Color.Transparent, border = androidx.compose.foundation.BorderStroke(if (selected) 1.dp else 0.dp, if (selected) Color.White else Color.Transparent)) {
                                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) {
                                                val avatar = recentAvatarUrls[profileName]
                                                if (!avatar.isNullOrBlank()) AsyncImage(model = tikTokAvatarImageRequest(context, avatar), contentDescription = null, modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                                else Text(profileName.firstOrNull()?.uppercase() ?: "?", color = Color.White, fontWeight = FontWeight.Bold)
                                            }
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text("@" + profileName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                                Text(if (selected) "En uso" else if (recentLiveStatuses[profileName] == true) "Transmitiendo en LIVE" else "Toca para cambiar", color = Color(0xFF8E8E93), fontSize = 12.sp)
                                            }
                                            if (selected) Icon(Icons.Default.Check, null, tint = Color.White)
                                        }
                                    }
                                }
                                if (recentUsernames.size < 3) {
                                    OutlinedButton(onClick = { showConnectionProfiles = false; username = ""; showProfileSearchSheet = true }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White)) {
                                        Icon(Icons.Default.Add, null, tint = Color.White); Spacer(Modifier.width(8.dp)); Text("Agregar perfil", color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    if (showProfileSearchSheet) {
                        ModalBottomSheet(
                            onDismissRequest = { showProfileSearchSheet = false; username = "" },
                            containerColor = Color(0xFF0F0F0F), contentColor = Color.White,
                            scrimColor = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                            dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 10.dp).size(38.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444))) }
                        ) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Agregar perfil", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                Text("Busca una cuenta pública de TikTok", color = Color(0xFF8E8E93), fontSize = 13.sp)
                                Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF161616)).border(1.dp, Color(0xFF333333), RoundedCornerShape(14.dp)).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("@", color = Color(0xFF8E8E93), fontWeight = FontWeight.Bold)
                                    androidx.compose.foundation.text.BasicTextField(value = username, onValueChange = { username = it }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focusManager.clearFocus(); keyboardController?.hide(); if (normalizedProfileUsername.isNotBlank()) profileSearchNonce++ }), decorationBox = { innerTextField -> Box(contentAlignment = Alignment.CenterStart) { if (username.isBlank()) Text("usuario de TikTok", color = Color(0xFF777777), fontSize = 14.sp); innerTextField() } }, modifier = Modifier.weight(1f))
                                    Button(onClick = { focusManager.clearFocus(); keyboardController?.hide(); if (normalizedProfileUsername.isNotBlank()) profileSearchNonce++ }, enabled = normalizedProfileUsername.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black), contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.height(38.dp), shape = RoundedCornerShape(11.dp)) { Text("Buscar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                }
                                if (normalizedProfileUsername.isNotBlank()) {
                                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp), color = Color(0xFF161616), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF292929))) {
                                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SubcomposeAsyncImage(model = tikTokAvatarImageRequest(context, profileAvatarUrl), contentDescription = "Avatar de " + normalizedProfileUsername, modifier = Modifier.size(46.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentScale = androidx.compose.ui.layout.ContentScale.Crop, loading = { Icon(Icons.Default.AccountCircle, null, tint = Color(0xFF8E8E93), modifier = Modifier.fillMaxSize()) }, error = { Icon(Icons.Default.AccountCircle, null, tint = Color(0xFF8E8E93), modifier = Modifier.fillMaxSize()) })
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text("@" + normalizedProfileUsername, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                Text(when { profileLookupBusy -> "Buscando perfil…"; profileIsLive == true -> "EN LIVE AHORA"; profileIsLive == false -> "FUERA DE LIVE"; else -> "Perfil listo para agregar" }, color = Color(0xFF8E8E93), fontSize = 11.sp)
                                            }
                                            Button(onClick = { saveRecentProfile(normalizedProfileUsername, profileAvatarUrl); showProfileSearchSheet = false }, enabled = !profileLookupBusy && !recentUsernames.any { it.equals(normalizedProfileUsername, true) } && recentUsernames.size < 3, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black, disabledContainerColor = Color(0xFF1C1C1C), disabledContentColor = Color(0xFF8E8E93)), contentPadding = PaddingValues(horizontal = 11.dp), modifier = Modifier.height(40.dp), shape = RoundedCornerShape(11.dp)) { Text("Agregar", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                        }
                                    }
                                    if (recentUsernames.any { it.equals(normalizedProfileUsername, true) }) Text("Este perfil ya está guardado.", color = Color(0xFF8E8E93), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    if (showVoiceControls) {
                        ModalBottomSheet(
                            onDismissRequest = { showVoiceControls = false },
                            sheetState = voiceSheetState,
                            containerColor = Color(0xFF0F0F0F),
                            contentColor = Color.White,
                            scrimColor = Color.Black.copy(alpha = 0.64f),
                            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                            dragHandle = {
                                Box(
                                    Modifier.padding(top = 12.dp, bottom = 2.dp)
                                        .size(width = 36.dp, height = 4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color(0xFF333333))
                                )
                            }
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Text("Voz", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Volumen", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text("${(volume * 100).toInt()}%", color = Color(0xFF8E8E93), fontSize = 13.sp)
                                }
                                Slider(
                                    value = volume,
                                    onValueChange = {
                                        volume = it
                                        prefs.edit().putFloat("volume", it).apply()
                                    },
                                    valueRange = 0f..1f
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Velocidad de lectura", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(String.format(java.util.Locale.US, "%.2fx", speed), color = Color(0xFF8E8E93), fontSize = 13.sp)
                                }
                                Slider(
                                    value = speed,
                                    onValueChange = {
                                        speed = it
                                        prefs.edit().putFloat("speed", it).apply()
                                    },
                                    valueRange = 0.65f..1.5f
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Lenta", color = Color(0xFF8E8E93), fontSize = 12.sp)
                                    Text("Rápida", color = Color(0xFF8E8E93), fontSize = 12.sp)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(
                                        onClick = {
                                            voiceMuted = !voiceMuted
                                            prefs.edit().putBoolean("voice_muted", voiceMuted).apply()
                                            onSetMuted(voiceMuted)
                                        },
                                        modifier = Modifier.weight(1f).height(44.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color(0xFF0F0F0F),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF333333))
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(if (voiceMuted) "Activar voz" else "Silenciar voz", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Surface(
                                        onClick = { onTestVoice(buildReaderSettings()) },
                                        modifier = Modifier.weight(1f).height(44.dp),
                                        enabled = selectedProviderReady && !downloading,
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color.White,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                            Icon(Icons.Default.VolumeUp, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(7.dp))
                                            Text("Probar voz", color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showComingSoonDialog) {
                        AlertDialog(
                            onDismissRequest = { showComingSoonDialog = false },
                            title = { Text(stringResource(R.string.common_coming_soon)) },
                            text = { Text(stringResource(R.string.common_coming_soon_desc, comingSoonSection)) },
                            confirmButton = {
                                TextButton(onClick = { showComingSoonDialog = false }) {
                                    Text(stringResource(R.string.common_understood))
                                }
                            },
                            containerColor = appTheme.panel,
                            titleContentColor = Color.White,
                            textContentColor = appTheme.muted
                        )
                    }
                    // Create the DJ screen and its WebViews only after the first visit.
                    // Once initialized, keep it composed while other tabs are displayed.
                    if (musicScreenInitialized) {
                        DJMusicScreen(
                            Modifier.fillMaxSize().then(if (showDjMusic) Modifier else Modifier.alpha(0f))
                        )
                    }
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                    if (showDjMusic) {
                        Spacer(Modifier.fillMaxSize())
                    } else if (!showSettings) {
                        Box(Modifier.fillMaxSize()) {
                            Column(
                                Modifier.fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Conexión", color = Color(0xFF8E8E93), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                    val orbTransition = rememberInfiniteTransition(label = "connectionOrb")
                                    val orbPhase by orbTransition.animateFloat(0f, (Math.PI * 2).toFloat(), infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "connectionOrbPhase")
                                    var connectSliderValue by remember { mutableFloatStateOf(0f) }
                                    val connectingNow = status.contains("conectando", true) || status.contains("preparando", true)
                                    val connectionError = status.contains("error", true) || status.contains("no se pudo", true) || status.contains("falló", true)
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(20.dp),
                                        color = Color(0xFF0B0B0B),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (connected) Color.White else Color(0xFF222222)),
                                        shadowElevation = 0.dp
                                    ) {
                                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                                OutlinedButton(
                                                    onClick = { showConnectionPlatforms = true },
                                                    shape = RoundedCornerShape(18.dp),
                                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2A2A2A)),
                                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                                    modifier = Modifier.height(36.dp)
                                                ) { Text("TikTok LIVE  ▾", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                                Surface(
                                                    shape = RoundedCornerShape(18.dp),
                                                    color = if (connected) Color.White else Color(0xFF111111),
                                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (connected) Color.White else Color(0xFF2A2A2A))
                                                ) {
                                                    Text(
                                                        when { connected -> "● Conectado"; connectingNow -> "Conectando…"; connectionError -> "Error"; selectedProfileUsername.isBlank() -> "Sin perfil"; else -> "Desconectado" },
                                                        color = if (connected) Color.Black else Color(0xFF8E8E93),
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                                    )
                                                }
                                            }
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Box(Modifier.size(116.dp), contentAlignment = Alignment.Center) {
                                                    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                                                        val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
                                                        val radius = size.minDimension * 0.39f
                                                        repeat(72) { index ->
                                                            val angle = index / 72f * (Math.PI * 2).toFloat()
                                                            val wave = if (connected) kotlin.math.abs(kotlin.math.sin(index * 0.55f + orbPhase * 3f) * kotlin.math.sin(index * 0.17f - orbPhase))
                                                                else if (connectingNow) kotlin.math.max(0f, kotlin.math.cos(angle - orbPhase * 3f)).let { it * it * it } else 0.08f
                                                            val length = size.minDimension * (0.025f + wave * 0.14f)
                                                            drawLine(
                                                                Color.White.copy(alpha = if (connected || connectingNow) 0.45f + wave * 0.55f else 0.28f),
                                                                androidx.compose.ui.geometry.Offset(center.x + kotlin.math.cos(angle) * radius, center.y + kotlin.math.sin(angle) * radius),
                                                                androidx.compose.ui.geometry.Offset(center.x + kotlin.math.cos(angle) * (radius + length), center.y + kotlin.math.sin(angle) * (radius + length)),
                                                                strokeWidth = 2.dp.toPx(),
                                                                cap = androidx.compose.ui.graphics.StrokeCap.Round
                                                            )
                                                        }
                                                        if (connected) drawCircle(Color.White.copy(alpha = 0.12f + (kotlin.math.sin(orbPhase) + 1f) * 0.07f), radius = radius * 0.72f)
                                                    }
                                                    Box(Modifier.size(54.dp).clip(CircleShape).background(Color(0xFF101010)).border(3.dp, Color.Black, CircleShape), contentAlignment = Alignment.Center) {
                                                        if (!selectedProfileAvatar.isNullOrBlank()) {
                                                            AsyncImage(model = tikTokAvatarImageRequest(context, selectedProfileAvatar), contentDescription = "Avatar de " + selectedProfileUsername, modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                                        } else {
                                                            Text(selectedProfileUsername.firstOrNull()?.uppercase() ?: "T", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                                                        }
                                                    }
                                                    if (connected) {
                                                        Surface(Modifier.align(Alignment.BottomCenter).offset(y = 3.dp), shape = RoundedCornerShape(12.dp), color = Color.White, border = androidx.compose.foundation.BorderStroke(2.dp, Color.Black)) {
                                                            Text("LIVE", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                                                        }
                                                    }
                                                }
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text(if (selectedProfileUsername.isNotBlank()) "@" + selectedProfileUsername else "Sin perfil", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                    Text(
                                                        when {
                                                            connected -> "Leyendo tu chat LIVE"
                                                            connectingNow -> "Estableciendo conexión…"
                                                            connectionError -> status
                                                            selectedProfileUsername.isBlank() -> "Agrega un perfil para comenzar"
                                                            selectedProfileLive == true -> "Este perfil está transmitiendo"
                                                            selectedProfileLive == false -> "No está transmitiendo ahora"
                                                            else -> "Listo para conectar"
                                                        },
                                                        color = Color(0xFF8E8E93), fontSize = 12.sp, lineHeight = 16.sp
                                                    )
                                                }
                                            }
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("Perfiles", color = Color(0xFF8E8E93), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                Text(recentUsernames.size.toString() + "/3", color = Color(0xFF8E8E93), fontSize = 11.sp)
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                                                recentUsernames.forEach { profileName ->
                                                    val isSelected = profileName.equals(selectedProfileUsername, true)
                                                    Surface(
                                                        onClick = { if (!connected) { selectedProfileUsername = profileName; username = "" } },
                                                        modifier = Modifier.size(42.dp),
                                                        shape = CircleShape,
                                                        color = if (isSelected) Color.White else Color(0xFF0F0F0F),
                                                        border = androidx.compose.foundation.BorderStroke(if (isSelected) 2.dp else 1.dp, if (isSelected) Color.White else Color(0xFF2A2A2A))
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            val avatar = recentAvatarUrls[profileName]
                                                            if (!avatar.isNullOrBlank()) AsyncImage(model = tikTokAvatarImageRequest(context, avatar), contentDescription = "Perfil " + profileName, modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                                            else Text(profileName.firstOrNull()?.uppercase() ?: "?", color = if (isSelected) Color.Black else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                                }
                                                Surface(onClick = { showConnectionProfiles = true }, modifier = Modifier.size(42.dp), shape = CircleShape, color = Color(0xFF0F0F0F), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF555555))) {
                                                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Add, contentDescription = "Agregar perfiles", tint = Color.White, modifier = Modifier.size(22.dp)) }
                                                }
                                            }
                                            if (connected) {
                                                HorizontalDivider(color = Color(0xFF222222))
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    listOf("Comentarios" to liveStats.commentsReceived, "Seguidores" to liveStats.newFollowers, "Likes" to liveStats.totalLikes).forEach { (label, total) ->
                                                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                            Text(String.format(java.util.Locale.US, "%,d", total), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                                            Text(label, color = Color(0xFF8E8E93), fontSize = 11.sp, maxLines = 1)
                                                        }
                                                    }
                                                }
                                            }
                                            if (connected) {
                                                Button(onClick = { onStop(); status = "Detenido"; connectSliderValue = 0f }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(27.dp), colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                                                    Icon(Icons.Default.Stop, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(7.dp)); Text("Desconectar", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                }
                                            } else {
                                                val sliderEnabled = selectedProfileUsername.isNotBlank() && !downloading && !connectingNow
                                                val sliderShimmer by orbTransition.animateFloat(
                                                    initialValue = 0f,
                                                    targetValue = 1f,
                                                    animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing)),
                                                    label = "connectSliderShimmer"
                                                )
                                                val density = androidx.compose.ui.platform.LocalDensity.current
                                                BoxWithConstraints(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(54.dp)
                                                        .clip(RoundedCornerShape(34.dp))
                                                        .background(Color(0xFF0F0F0F))
                                                        .border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(34.dp))
                                                        .padding(3.dp)
                                                ) {
                                                    val thumbSize = 46.dp
                                                    val dragRangePx = with(density) { (maxWidth - thumbSize).toPx().coerceAtLeast(1f) }
                                                    Box(
                                                        Modifier
                                                            .fillMaxSize()
                                                            .pointerInput(dragRangePx, sliderEnabled) {
                                                                detectDragGestures(
                                                                    onDragStart = { position ->
                                                                        if (sliderEnabled) connectSliderValue = ((position.x - with(density) { thumbSize.toPx() / 2f }) / dragRangePx).coerceIn(0f, 1f)
                                                                    },
                                                                    onDrag = { change, dragAmount ->
                                                                        change.consume()
                                                                        if (sliderEnabled) connectSliderValue = (connectSliderValue + dragAmount.x / dragRangePx).coerceIn(0f, 1f)
                                                                    },
                                                                    onDragEnd = {
                                                                        if (connectSliderValue >= 0.9f && sliderEnabled) {
                                                                            val clean = selectedProfileUsername.trim().removePrefix("@").substringBefore("/")
                                                                            when {
                                                                                clean.isBlank() -> status = "Agrega y selecciona un perfil de TikTok"
                                                                                !selectedProviderReady -> status = "Descarga primero la voz seleccionada"
                                                                                else -> onStart(clean, buildReaderSettings())
                                                                            }
                                                                        }
                                                                        connectSliderValue = 0f
                                                                    },
                                                                    onDragCancel = { connectSliderValue = 0f }
                                                                )
                                                            }
                                                    ) {
                                                        Box(
                                                            modifier = Modifier.fillMaxSize().padding(start = 40.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Text(
                                                                if (selectedProfileUsername.isBlank()) "Sin perfil" else if (downloading) "Preparando proveedor de voz…" else "Desliza para conectar",
                                                                modifier = Modifier.fillMaxWidth(),
                                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                                fontSize = 14.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                style = androidx.compose.ui.text.TextStyle(
                                                                    brush = Brush.horizontalGradient(
                                                                        colors = listOf(Color(0xFF666666), Color.White, Color(0xFF666666)),
                                                                        startX = sliderShimmer * 520f,
                                                                        endX = sliderShimmer * 520f + 300f
                                                                    )
                                                                )
                                                            )
                                                        }
                                                        Box(
                                                            Modifier
                                                                .offset { androidx.compose.ui.unit.IntOffset((dragRangePx * connectSliderValue).toInt(), 0) }
                                                                .size(thumbSize)
                                                                .clip(CircleShape)
                                                                .background(if (sliderEnabled) Color.White else Color(0xFF777777)),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            androidx.compose.foundation.Canvas(Modifier.size(25.dp)) {
                                                                val stroke = 2.5.dp.toPx()
                                                                val path = androidx.compose.ui.graphics.Path().apply {
                                                                    moveTo(size.width * 0.22f, size.height * 0.18f)
                                                                    lineTo(size.width * 0.58f, size.height * 0.50f)
                                                                    lineTo(size.width * 0.22f, size.height * 0.82f)
                                                                    moveTo(size.width * 0.52f, size.height * 0.18f)
                                                                    lineTo(size.width * 0.88f, size.height * 0.50f)
                                                                    lineTo(size.width * 0.52f, size.height * 0.82f)
                                                                }
                                                                drawPath(path, Color.Black, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    onClick = { showVoiceControls = true },
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFF0F0F0F),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Default.Dashboard, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                        Text("Abrir Panel", modifier = Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color(0xFF8E8E93))
                                    }
                                }

                                Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Actividad", color = Color(0xFF8E8E93), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Color(0xFF0F0F0F), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))) {
                                        Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            listOf("Chat", "Donadores", "Likes", "Historial").forEach { tab ->
                                                val selected = selectedHomeActivityTab == tab
                                                Surface(onClick = { selectedHomeActivityTab = tab }, modifier = Modifier.weight(1f).height(36.dp), shape = RoundedCornerShape(9.dp), color = if (selected) Color.White else Color.Transparent) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Text(tab, color = if (selected) Color.Black else Color(0xFF8E8E93), fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF0F0F0F), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))) {
                                        Column(Modifier.fillMaxWidth()) {
                                            when (selectedHomeActivityTab) {
                                                "Chat" -> {
                                                    val entries = liveComments.asReversed().take(8)
                                                    if (entries.isEmpty()) Text("Los comentarios recibidos aparecerán aquí.", Modifier.fillMaxWidth().padding(16.dp), color = Color(0xFF8E8E93), fontSize = 13.sp)
                                                    else entries.forEachIndexed { index, comment ->
                                                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) {
                                                                if (!comment.avatarUrl.isNullOrBlank()) AsyncImage(model = tikTokAvatarImageRequest(context, comment.avatarUrl), contentDescription = null, modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                                                else Text(comment.username.trim().firstOrNull()?.uppercase() ?: "?", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                                            }
                                                            Column(Modifier.weight(1f).fillMaxHeight().padding(end = 14.dp), verticalArrangement = Arrangement.Center) {
                                                                Text(comment.username.ifBlank { "Usuario" }, color = Color(0xFF8E8E93), fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                                Text(comment.message, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                            }
                                                        }
                                                        if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                                                    }
                                                }
                                                "Donadores" -> {
                                                    val entries = liveStats.topDonors
                                                    if (entries.isEmpty()) Text("Los donadores aparecerán aquí cuando envíen regalos.", Modifier.fillMaxWidth().padding(16.dp), color = Color(0xFF8E8E93), fontSize = 13.sp)
                                                    else entries.forEachIndexed { index, entry ->
                                                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) { Text(entry.displayName.trim().firstOrNull()?.uppercase() ?: "?", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                                                            Text(entry.displayName, Modifier.weight(1f), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                            Text("${entry.total} diamantes", color = Color(0xFF8E8E93), fontSize = 12.sp, maxLines = 1)
                                                        }
                                                        if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                                                    }
                                                }
                                                "Likes" -> {
                                                    val entries = liveStats.topLikes
                                                    if (entries.isEmpty()) Text("La actividad de likes aparecerá aquí durante el LIVE.", Modifier.fillMaxWidth().padding(16.dp), color = Color(0xFF8E8E93), fontSize = 13.sp)
                                                    else entries.forEachIndexed { index, entry ->
                                                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) { Text(entry.displayName.trim().firstOrNull()?.uppercase() ?: "?", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                                                            Text(entry.displayName, Modifier.weight(1f), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                            Text("${entry.total} likes", color = Color(0xFF8E8E93), fontSize = 12.sp, maxLines = 1)
                                                        }
                                                        if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                                                    }
                                                }
                                                "Historial" -> {
                                                    val entries = liveHistory.take(8)
                                                    if (entries.isEmpty()) Text("Las transmisiones finalizadas aparecerán aquí.", Modifier.fillMaxWidth().padding(16.dp), color = Color(0xFF8E8E93), fontSize = 13.sp)
                                                    else entries.forEachIndexed { index, session ->
                                                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)), contentAlignment = Alignment.Center) { Text(session.username.trim().firstOrNull()?.uppercase() ?: "L", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                                Text("@${session.username.ifBlank { "LIVE" }}", color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                                Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(session.startedAt)), color = Color(0xFF8E8E93), fontSize = 12.sp, maxLines = 1)
                                                            }
                                                            Text("${session.commentsReceived} comentarios", color = Color(0xFF8E8E93), fontSize = 12.sp, maxLines = 1)
                                                        }
                                                        if (index != entries.lastIndex) HorizontalDivider(Modifier.padding(start = 62.dp), color = Color(0xFF222222))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                }
                            }
                    } else {
                    LazyColumn(
                        state = settingsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                    item {
                        SettingsCategoryNavigator(
                            selectedSettingsGroup = selectedSettingsGroup,
                            onSelectedSettingsGroupChange = { selectedSettingsGroup = it },
                            selectedSettingsCategory = selectedSettingsCategory,
                            onSelectedSettingsCategoryChange = { selectedSettingsCategory = it },
                            showAppearanceSubpage = showAppearanceSubpage,
                            onShowAppearanceSubpageChange = { showAppearanceSubpage = it },
                            settingsSearchQuery = settingsSearchQuery,
                            onSettingsSearchQueryChange = { settingsSearchQuery = it },
                            onOpenHomeConnections = {
                                showSettings = false
                                showDjMusic = false
                                connectionsMenuExpanded = false
                                showConnectionPlatforms = true
                            },
                            onOpenHomeProfiles = {
                                showSettings = false
                                showDjMusic = false
                                profileMenuExpanded = false
                                showConnectionProfiles = true
                            },
                            onOpenVoiceControls = { showVoiceControls = true },
                            profileCount = recentUsernames.size,
                            voiceSettingsSummary = "${(volume * 100).toInt()}%, ${String.format(java.util.Locale.US, "%.2fx", speed)}"
                        )
                    }
                    if (selectedSettingsCategory == "display_language" && !showAppearanceSubpage) {
                        item {
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { showAppearanceSubpage = true }
                                    .padding(vertical = 12.dp)
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Icon(Icons.Default.Palette, contentDescription = null, tint = appTheme.secondary, modifier = Modifier.size(23.dp))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(stringResource(R.string.settings_appearance), fontWeight = FontWeight.SemiBold)
                                        Text(stringResource(R.string.settings_appearance_desc), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = appTheme.muted)
                                }
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = .075f))
                        }
                        item {
                            SettingsSectionHeading(stringResource(R.string.settings_language), stringResource(R.string.settings_language_desc))
                            Column(settingsCardModifier(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(R.string.settings_language_current), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelMedium)
                                Box {
                                    OutlinedButton(
                                        onClick = { languageMenuExpanded = true },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Text(
                                            AppLanguages.supported.firstOrNull { it.tag == appLanguageTag }?.nativeName ?: "Español",
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(Icons.Default.ExpandMore, contentDescription = null)
                                    }
                                    DropdownMenu(
                                        expanded = languageMenuExpanded,
                                        onDismissRequest = { languageMenuExpanded = false },
                                        modifier = Modifier.heightIn(max = 420.dp)
                                    ) {
                                        AppLanguages.supported.forEach { language ->
                                            DropdownMenuItem(
                                                text = {
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        Text(language.nativeName, modifier = Modifier.weight(1f))
                                                        if (language.tag == appLanguageTag) Icon(Icons.Default.Check, contentDescription = null, tint = appTheme.secondary)
                                                    }
                                                },
                                                onClick = {
                                                    languageMenuExpanded = false
                                                    appLanguageTag = language.tag
                                                    AppLanguages.apply(context, language.tag)
                                                }
                                            )
                                        }
                                    }
                                }
                                Text(stringResource(R.string.settings_language_apply), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (selectedSettingsCategory == "display_language" && showAppearanceSubpage) {
                    item {
                        SettingsSectionHeading(stringResource(R.string.settings_appearance), stringResource(R.string.settings_appearance_header))
                    }
                    item {
                        Column(settingsCardModifier()) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Text(stringResource(R.string.settings_themes_available), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                                AppThemePresets.all.forEach { theme ->
                                    val isSelected = selectedThemeId == theme.id
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(13.dp))
                                            .clickable {
                                                selectedThemeId = theme.id
                                                prefs.edit().putString("appearance_theme", theme.id).apply()
                                            }
                                            .padding(horizontal = 5.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(theme.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                            Text(theme.description, color = appTheme.muted, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            listOf(theme.background, theme.panel, theme.primary, theme.secondary).forEach { swatch ->
                                                Box(Modifier.size(13.dp).clip(CircleShape).background(swatch))
                                            }
                                            if (isSelected) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.settings_theme_selected), tint = theme.secondary, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    if (theme.id != AppThemePresets.all.last().id) {
                                        HorizontalDivider(color = Color.White.copy(alpha = .07f))
                                    }
                                }
                                Text(stringResource(R.string.settings_theme_saved), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider(color = Color.White.copy(alpha = .08f))
                                SettingSwitch(stringResource(R.string.settings_amoled), amoledEnabled) {
                                    amoledEnabled = it
                                    prefs.edit().putBoolean("amoled_mode", it).apply()
                                }
                                Text(stringResource(R.string.settings_amoled_desc), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    }
                    if (selectedSettingsCategory == "storage") {
                        item {
                            SettingsSectionHeading(stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_header))
                            Column(settingsCardModifier()) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(stringResource(R.string.settings_storage_explain), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    OutlinedButton(
                                        onClick = {
                                            backgroundScope.launch {
                                                val result = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        context.cacheDir.deleteRecursively()
                                                        context.imageLoader.memoryCache?.clear()
                                                        context.imageLoader.diskCache?.clear()
                                                    }
                                                }
                                                cacheClearedMessage = result.fold(
                                                    onSuccess = { context.getString(R.string.settings_cache_cleared) },
                                                    onFailure = { context.getString(R.string.settings_cache_failed, it.message ?: "unknown error") }
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteSweep, contentDescription = null)
                                        Text("  " + stringResource(R.string.settings_clear_cache))
                                    }
                                    if (cacheClearedMessage.isNotBlank()) Text(cacheClearedMessage, color = LocalAppThemeColors.current.secondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (selectedSettingsCategory == "app") {
                    item {
                        SettingsSectionHeading(stringResource(R.string.settings_updater_title), stringResource(R.string.settings_updater_desc))
                    }
                    item {
                        Column(settingsCardModifier()) {
                            Column(Modifier.padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = LocalAppThemeColors.current.secondary)
                                    Spacer(Modifier.width(9.dp))
                                    Text(stringResource(R.string.settings_updates_label), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                                }
                                Text(appUpdate?.let { "Nueva versión ${it.versionName} (código ${it.versionCode})" } ?: if (appUpdateStatus.startsWith("No se pudo consultar")) "No se pudo comprobar la versión" else "Estado de actualización", fontWeight = FontWeight.SemiBold)
                                Text(appUpdateStatus, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                SettingSwitch(stringResource(R.string.settings_auto_update), autoCheckUpdatesOnOpen) {
                                    autoCheckUpdatesOnOpen = it
                                    prefs.edit().putBoolean("auto_update_check_on_open", it).apply()
                                    appUpdateStatus = if (it) "Comprobación automática activada." else "Comprobación automática desactivada. Puedes comprobar manualmente."
                                }
                                Text(stringResource(R.string.app_auto_update_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                Button(
                                    onClick = { checkAppUpdateManually() },
                                    enabled = !appUpdateBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    if (appUpdateBusy) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Default.Refresh, contentDescription = null)
                                    Text(if (appUpdateBusy) "  COMPROBANDO…" else "  " + stringResource(R.string.settings_check_updates))
                                }
                                if (appUpdate != null) {
                                    Button(
                                        onClick = { startAppUpdate() },
                                        enabled = !appUpdateBusy,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Default.SystemUpdate, contentDescription = null)
                                        Text(if (downloadedUpdatePath == null) "  ACTUALIZAR DESDE LA APP" else "  INSTALAR ACTUALIZACIÓN")
                                    }
                                }
                                Text(stringResource(R.string.app_install_verification_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider(color = Color.White.copy(alpha = .09f))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Icon(Icons.Default.BugReport, contentDescription = null, tint = LocalAppThemeColors.current.secondary)
                                    Text(stringResource(R.string.settings_diagnostics_label), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                                }
                                Text(stringResource(R.string.settings_diagnostics_desc), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                Button(
                                    onClick = { exportDiagnosticReport() },
                                    enabled = !diagnosticExportBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    if (diagnosticExportBusy) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Default.Share, contentDescription = null)
                                    Text(if (diagnosticExportBusy) "  GENERANDO INFORME…" else "  " + stringResource(R.string.settings_export_diagnostics))
                                }
                                if (diagnosticExportError.isNotBlank()) {
                                    Text(diagnosticExportError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    }
                    if (selectedSettingsCategory == "live") {
                    item {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Lectura y moderación", color = LocalAppThemeColors.current.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF0F0F0F),
                                    shape = RoundedCornerShape(16.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Column {
                                        LiveSettingSwitch(stringResource(R.string.live_read_username), readUsername) { readUsername = it }
                                        LiveSettingSwitch(stringResource(R.string.live_read_account_username), readAccountUsername) { readAccountUsername = it }
                                        Text(stringResource(R.string.live_account_username_help), modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                        LiveSettingSwitch(stringResource(R.string.live_only_username), onlyUsername) { onlyUsername = it }
                                        LiveSettingSwitch(stringResource(R.string.live_ignore_emojis), ignoreEmojis) { ignoreEmojis = it }
                                        LiveSettingSwitch(stringResource(R.string.live_ignore_symbols), ignoreSymbols) { ignoreSymbols = it }
                                        LiveSettingSwitch(stringResource(R.string.live_followers_only), followerOnlyChat) { followerOnlyChat = it }
                                        Text(stringResource(R.string.live_follower_filter_help), modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Avisos", color = LocalAppThemeColors.current.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF0F0F0F),
                                    shape = RoundedCornerShape(16.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Column {
                                        LiveSettingSwitch(stringResource(R.string.live_alert_follows), readFollows) { readFollows = it }
                                        LiveSettingSwitch(stringResource(R.string.live_alert_gifts), readGifts) { readGifts = it }
                                        HorizontalDivider(color = Color(0xFF222222), modifier = Modifier.padding(horizontal = 14.dp))
                                        Text(stringResource(R.string.live_activity_alerts), color = LocalAppThemeColors.current.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 2.dp))
                                        LiveSettingSwitch(stringResource(R.string.live_alert_shares), readShares) { readShares = it }
                                        if (readShares) LiveSettingSwitch(stringResource(R.string.live_shares_followers), shareFollowerOnly) { shareFollowerOnly = it }
                                        LiveSettingSwitch(stringResource(R.string.live_alert_joins), readJoins) { readJoins = it }
                                        if (readJoins) LiveSettingSwitch(stringResource(R.string.live_joins_followers), joinFollowerOnly) { joinFollowerOnly = it }
                                        LiveSettingSwitch(stringResource(R.string.live_alert_likes), readLikes) { readLikes = it }
                                        Text(stringResource(R.string.live_alerts_help), modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                        if (speechProvider == "piper") {
                                            HorizontalDivider(color = Color(0xFF222222), modifier = Modifier.padding(horizontal = 14.dp))
                                            LiveSettingSwitch(stringResource(R.string.live_random_piper), randomVoices) { randomVoices = it }
                                            Text(stringResource(R.string.live_random_piper_help), modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Filtros y cola", color = LocalAppThemeColors.current.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF0F0F0F),
                                    shape = RoundedCornerShape(16.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        EditableStringList(
                                            title = stringResource(R.string.live_blocked_words),
                                            placeholder = stringResource(R.string.live_add_word),
                                            items = splitList(blockedWords),
                                            onItemsChange = { blockedWords = it.joinToString("\\n") }
                                        )
                                        HorizontalDivider(color = Color(0xFF222222))
                                        EditableStringList(
                                            title = stringResource(R.string.live_ignored_users),
                                            placeholder = stringResource(R.string.live_username_placeholder),
                                            items = splitList(ignoredUsers),
                                            onItemsChange = { ignoredUsers = it.joinToString("\\n") }
                                        )
                                        OutlinedTextField(
                                            value = maxQueue,
                                            onValueChange = { maxQueue = it.filter(Char::isDigit).take(3) },
                                            label = { Text(stringResource(R.string.live_queue_size)) },
                                            leadingIcon = { Icon(Icons.Default.Queue, null, tint = LocalAppThemeColors.current.primary) },
                                            modifier = Modifier.fillMaxWidth(),
                                            singleLine = true,
                                            shape = RoundedCornerShape(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.settings_chat_automation_title), color = LocalAppThemeColors.current.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                            Text(stringResource(R.string.settings_chat_automation_desc), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp))
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = Color(0xFF0F0F0F),
                                shape = RoundedCornerShape(16.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SettingSwitch(stringResource(R.string.automation_custom_commands), customCommandsEnabled) { customCommandsEnabled = it }
                                    CustomCommandEditor(
                                        commands = customCommandEntries,
                                        onCommandsChange = { updated ->
                                            customCommandEntries = updated
                                            customCommandsText = updated.joinToString("\\n") { "${it.trigger}=${it.response}" }
                                        }
                                    )
                                    Text(stringResource(R.string.automation_command_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    HorizontalDivider(color = Color(0xFF222222))
                                    SettingSwitch(stringResource(R.string.automation_welcome_toggle), welcomeEnabled) { welcomeEnabled = it }
                                    OutlinedTextField(
                                        value = welcomeTemplate,
                                        onValueChange = { welcomeTemplate = it.take(280) },
                                        label = { Text(stringResource(R.string.automation_welcome_label)) },
                                        supportingText = { Text(stringResource(R.string.automation_welcome_help)) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = false,
                                        minLines = 2,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    HorizontalDivider(color = Color(0xFF222222))
                                    OutlinedTextField(
                                        value = giftMinimumRepeat,
                                        onValueChange = { giftMinimumRepeat = it.filter(Char::isDigit).take(3) },
                                        label = { Text(stringResource(R.string.automation_gift_repeat_label)) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    OutlinedTextField(
                                        value = giftAlertTemplate,
                                        onValueChange = { giftAlertTemplate = it.take(280) },
                                        label = { Text(stringResource(R.string.automation_gift_template_label)) },
                                        placeholder = { Text(stringResource(R.string.automation_gift_template_placeholder)) },
                                        supportingText = { Text(stringResource(R.string.automation_gift_template_help)) },
                                        modifier = Modifier.fillMaxWidth(),
                                        minLines = 2,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    Text(stringResource(R.string.automation_gift_counter_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    }
                    if (selectedSettingsCategory == "voice_provider") {
                    item {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Text(
                                stringResource(R.string.settings_voice_provider_title),
                                color = Color(0xFF8E8E93),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = Color(0xFF0F0F0F),
                                shape = RoundedCornerShape(12.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    listOf("piper" to "Piper", "tikfinity" to "TikFinity", "edge" to "Edge", "tiktok" to "TikTok", "sherpa" to "Clonador").forEach { (provider, label) ->
                                        val selected = speechProvider == provider
                                        Surface(
                                            onClick = { speechProvider = provider },
                                            modifier = Modifier.weight(1f).height(36.dp),
                                            color = if (selected) Color.White else Color.Transparent,
                                            shape = RoundedCornerShape(9.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    label,
                                                    color = if (selected) Color.Black else Color(0xFF8E8E93),
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Text(
                                when (speechProvider) {
                                    "piper" -> "Piper genera voz en el dispositivo y puede funcionar sin internet."
                                    "tikfinity" -> "TikFinity genera audio MP3 mediante su API. Requiere conexión a internet."
                                    "edge" -> "Edge-TTS utiliza las voces neuronales de Microsoft mediante WebSocket seguro."
                                    "sherpa" -> "Clona una voz desde una muestra autorizada. La generación se realiza localmente y no requiere transcripción."
                                    else -> "TikTok TTS genera audio MP3 mediante el servicio de voces de TikTok."
                                },
                                color = Color(0xFF8E8E93),
                                fontSize = 13.sp
                            )
                        }
                    }
                    item {
                        if (speechProvider == "piper") {
                        Text(
                            "Voz seleccionada",
                            color = Color(0xFF8E8E93),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Column(settingsCardModifier()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(
                                    onClick = { voiceMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF0F0F0F),
                                    shape = RoundedCornerShape(16.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Box(
                                            Modifier.size(36.dp).background(Color(0xFF1C1C1C), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = Color.White)
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(selectedVoice.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                            Text(selectedVoice.description, color = Color(0xFF8E8E93), fontSize = 13.sp, maxLines = 2)
                                        }
                                        Icon(Icons.Default.ExpandMore, contentDescription = null, tint = Color(0xFF8E8E93))
                                    }
                                }
                                if (voiceMenuExpanded) {
                                    AlertDialog(
                                        onDismissRequest = { voiceMenuExpanded = false },
                                        title = { Text(stringResource(R.string.voice_select_dialog)) },
                                        text = {
                                            Column(
                                                Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(7.dp)
                                            ) {
                                                PiperVoiceCatalog.voices.forEach { voice ->
                                                    val installed = voiceInstallStatuses[voice.id] == true
                                                    Surface(
                                                        onClick = {
                                                            voiceId = voice.id
                                                            voiceInstalled = installed
                                                            voiceError = ""
                                                            voiceMenuExpanded = false
                                                        },
                                                        color = if (voice.id == voiceId) LocalAppThemeColors.current.primary.copy(alpha = .20f) else Color.White.copy(alpha = .045f),
                                                        shape = RoundedCornerShape(13.dp),
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) {
                                                        Row(
                                                            Modifier.fillMaxWidth().padding(12.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                        ) {
                                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                                Text(voice.name, fontWeight = FontWeight.SemiBold)
                                                                Text(voice.description, style = MaterialTheme.typography.bodySmall, color = LocalAppThemeColors.current.muted)
                                                                Text(if (installed) stringResource(R.string.voice_installed) else stringResource(R.string.voice_not_installed), style = MaterialTheme.typography.labelSmall, color = if (installed) LocalAppThemeColors.current.secondary else LocalAppThemeColors.current.muted)
                                                            }
                                                            if (voice.id == voiceId) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.voice_selected_accessibility), tint = LocalAppThemeColors.current.secondary)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            TextButton(onClick = { voiceMenuExpanded = false }) { Text(stringResource(R.string.common_close)) }
                                        }
                                    )
                                }
                                if (!selectedVoice.official) {
                                    Text(stringResource(R.string.voice_community_notice), color = Color(0xFFFFD18A), style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(color = if (voiceInstalled) LocalAppThemeColors.current.secondary.copy(alpha = .16f) else LocalAppThemeColors.current.primary.copy(alpha = .16f), shape = RoundedCornerShape(50)) {
                                        Text(if (voiceInstalled) stringResource(R.string.voice_installed) else stringResource(R.string.voice_not_installed), modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = if (voiceInstalled) LocalAppThemeColors.current.secondary else LocalAppThemeColors.current.primary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (!voiceInstalled) {
                                        Button(
                                            enabled = !downloading,
                                            onClick = {
                                                downloading = true
                                                voiceError = ""
                                                downloadProgress = 0
                                                downloadStage = "Preparando descarga"
                                                onDownloadVoice(voiceId, { percent, stage ->
                                                    downloadProgress = percent.coerceIn(0, 100)
                                                    downloadStage = stage
                                                }) { error ->
                                                    downloading = false
                                                    if (error == null) {
                                                        downloadProgress = 100
                                                        backgroundScope.launch {
                                                            val installed = withContext(Dispatchers.IO) {
                                                                PiperSpeechEngine.isVoiceInstalled(context, voiceId)
                                                            }
                                                            voiceInstalled = installed
                                                            voiceError = if (installed) "Voz instalada y validada." else "No se pudo validar el modelo."
                                                        }
                                                    } else voiceError = error
                                                }
                                            },
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            if (downloading) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                            else Icon(Icons.Default.Download, null)
                                            Text(if (downloading) " ${downloadProgress}%" else " " + stringResource(R.string.voice_download))
                                        }
                                    }
                                }
                                if (downloading) {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(downloadStage, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                            Text("${downloadProgress}%", color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                        }
                                        LinearProgressIndicator(
                                            progress = downloadProgress / 100f,
                                            modifier = Modifier.fillMaxWidth(),
                                            color = LocalAppThemeColors.current.secondary,
                                            trackColor = Color.White.copy(alpha = .10f)
                                        )
                                    }
                                }
                                if (voiceInstalled) {
                                    Button(
                                        onClick = { showDeleteVoiceDialog = true },
                                        enabled = !downloading && !connected,
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, null)
                                        Text("  " + stringResource(R.string.voice_delete))
                                    }
                                    if (connected) Text(stringResource(R.string.voice_stop_live_before_delete), color = Color(0xFFFFA6A6), style = MaterialTheme.typography.bodySmall)
                                }
                                if (voiceError.isNotBlank()) Text(voiceError, color = if (voiceInstalled) LocalAppThemeColors.current.secondary else Color(0xFFFFA6A6), style = MaterialTheme.typography.bodySmall)
                                Text(stringResource(R.string.voice_catalog_note), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                if (showDeleteVoiceDialog) {
                                    AlertDialog(
                                        onDismissRequest = { showDeleteVoiceDialog = false },
                                        title = { Text(stringResource(R.string.voice_delete_title)) },
                                        text = { Text(stringResource(R.string.voice_delete_confirm, selectedVoice.name)) },
                                        confirmButton = {
                                            TextButton(
                                                onClick = {
                                                    showDeleteVoiceDialog = false
                                                    onDeleteVoice(voiceId) { error ->
                                                        if (error == null) {
                                                            voiceInstalled = false
                                                            voiceError = "Voz eliminada del dispositivo."
                                                        } else voiceError = error
                                                    }
                                                }
                                            ) { Text(stringResource(R.string.voice_delete), color = Color(0xFFFF6B75)) }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { showDeleteVoiceDialog = false }) { Text(stringResource(R.string.common_cancel)) }
                                        }
                                    )
                                }
                            }
                        }
    
                        } else if (speechProvider == "sherpa") {
                            SettingsSectionHeading("Clonador de voz", "Voces personalizadas · español · procesamiento local")
                            Column(settingsCardModifier(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "Importa una muestra limpia de 3 a 20 segundos para crear tu perfil. El modelo funciona sin conexión y no requiere transcripción.",
                                    color = Color(0xFF8E8E93),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(
                                        color = if (pocketInstalled) Color.White.copy(alpha = .12f) else Color(0xFF8E8E93).copy(alpha = .14f),
                                        shape = RoundedCornerShape(50)
                                    ) {
                                        Text(
                                            if (pocketInstalled) "Modelo instalado y verificado" else "Modelo pendiente · 165 MB",
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (!pocketInstalled) {
                                        Button(
                                            enabled = !downloading,
                                            onClick = {
                                                downloading = true
                                                voiceError = ""
                                                downloadProgress = 0
                                                downloadStage = "Preparando modelo de clonación"
                                                onDownloadVoice(SherpaSpeechEngine.POCKET_MODEL_KEY, { percent, stage ->
                                                    downloadProgress = percent.coerceIn(0, 100)
                                                    downloadStage = stage
                                                }) { error ->
                                                    downloading = false
                                                    if (error == null) {
                                                        backgroundScope.launch {
                                                            pocketInstalled = withContext(Dispatchers.IO) {
                                                                SherpaSpeechEngine.isPocketModelInstalled(context)
                                                            }
                                                            voiceError = if (pocketInstalled) "Modelo del clonador instalado y verificado." else "No se pudo validar el modelo."
                                                        }
                                                    } else voiceError = error
                                                }
                                            },
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            if (downloading) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                            else Icon(Icons.Default.Download, null)
                                            Text(if (downloading) " " + downloadProgress + "%" else " Descargar")
                                        }
                                    }
                                }
                                if (downloading) {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(downloadStage, color = Color(0xFF8E8E93), style = MaterialTheme.typography.labelSmall)
                                            Text(downloadProgress.toString() + "%", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                        }
                                        LinearProgressIndicator(
                                            progress = downloadProgress / 100f,
                                            modifier = Modifier.fillMaxWidth(),
                                            color = Color.White,
                                            trackColor = Color.White.copy(alpha = .10f)
                                        )
                                    }
                                }
                                if (voiceError.isNotBlank()) {
                                    Text(voiceError, color = if (pocketInstalled) Color.White else Color(0xFFFFA6A6), style = MaterialTheme.typography.bodySmall)
                                }
                                if (customVoices.isEmpty()) {
                                    Text("Todavía no tienes voces personalizadas.", color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall)
                                }
                                customVoices.forEach { profile ->
                                    Surface(
                                        onClick = {
                                            selectedCustomVoiceId = profile.id
                                            SherpaCustomVoiceStore.select(context, profile.id)
                                        },
                                        color = if (selectedCustomVoiceId == profile.id) Color.White.copy(alpha = .12f) else Color(0xFF0F0F0F),
                                        shape = RoundedCornerShape(12.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.RecordVoiceOver, null, tint = Color.White)
                                            Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(profile.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                                                Text("Clonador · Español · local", color = Color(0xFF8E8E93), style = MaterialTheme.typography.labelSmall)
                                            }
                                            if (selectedCustomVoiceId == profile.id) Icon(Icons.Default.CheckCircle, null, tint = Color.White)
                                        }
                                    }
                                }
                                if (selectedCustomVoiceId == null && customVoices.isNotEmpty()) {
                                    Text("Selecciona un perfil para usarlo en la lectura.", color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        enabled = pocketInstalled && !importingCustomVoice && !downloading,
                                        onClick = { showCustomVoiceImportDialog = true },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(13.dp)
                                    ) {
                                        if (importingCustomVoice) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        else Icon(Icons.Default.Add, null)
                                        Text(if (importingCustomVoice) " Procesando…" else " Añadir voz")
                                    }
                                    if (selectedCustomVoiceId != null) {
                                        OutlinedButton(
                                            onClick = { showDeleteCustomVoiceDialog = true },
                                            shape = RoundedCornerShape(13.dp)
                                        ) {
                                            Icon(Icons.Default.DeleteOutline, null)
                                            Text(" Eliminar")
                                        }
                                    }
                                }
                                if (showCustomVoiceImportDialog) {
                                    AlertDialog(
                                        onDismissRequest = {
                                            showCustomVoiceImportDialog = false
                                            allowCustomVoiceImport = false
                                        },
                                        title = { Text("Crear voz personalizada") },
                                        text = {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Text("Importa una muestra limpia de 3 a 20 segundos, preferentemente con una sola voz y sin música de fondo.", color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall)
                                                OutlinedTextField(
                                                    value = customVoiceName,
                                                    onValueChange = { customVoiceName = it.take(40) },
                                                    label = { Text("Nombre del perfil") },
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                Row(verticalAlignment = Alignment.Top) {
                                                    Checkbox(checked = allowCustomVoiceImport, onCheckedChange = { allowCustomVoiceImport = it })
                                                    Text("Confirmo que soy titular de esta voz o tengo autorización expresa para clonarla y utilizarla.", color = Color.White, style = MaterialTheme.typography.bodySmall)
                                                }
                                                Text("La muestra se guarda únicamente en el almacenamiento privado de la app. Puedes eliminar el perfil cuando quieras.", color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall)
                                            }
                                        },
                                        confirmButton = {
                                            TextButton(
                                                enabled = allowCustomVoiceImport && customVoiceName.isNotBlank(),
                                                onClick = {
                                                    showCustomVoiceImportDialog = false
                                                    customVoiceAudioPicker.launch(arrayOf("audio/*"))
                                                }
                                            ) { Text("Elegir audio") }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = {
                                                showCustomVoiceImportDialog = false
                                                allowCustomVoiceImport = false
                                            }) { Text(stringResource(R.string.common_cancel)) }
                                        }
                                    )
                                }
                                if (showDeleteCustomVoiceDialog) {
                                    val selectedProfile = customVoices.firstOrNull { it.id == selectedCustomVoiceId }
                                    AlertDialog(
                                        onDismissRequest = { showDeleteCustomVoiceDialog = false },
                                        title = { Text("Eliminar voz personalizada") },
                                        text = { Text("Se eliminará «" + (selectedProfile?.name ?: "esta voz") + "» y su muestra local.") },
                                        confirmButton = {
                                            TextButton(onClick = {
                                                selectedCustomVoiceId?.let { id ->
                                                    SherpaCustomVoiceStore.delete(context, id)
                                                    selectedCustomVoiceId = SherpaCustomVoiceStore.selectedId(context)
                                                    customVoices = SherpaCustomVoiceStore.list(context)
                                                }
                                                showDeleteCustomVoiceDialog = false
                                            }) { Text("Eliminar") }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { showDeleteCustomVoiceDialog = false }) { Text(stringResource(R.string.common_cancel)) }
                                        }
                                    )
                                }
                                Text(
                                    "Usa únicamente voces propias o con permiso. No clones ni publiques imitaciones de actores o personas reales sin autorización, ni presentes el audio generado como una grabación auténtica. Pocket TTS: Kyutai, exportación ONNX comunitaria; licencia CC BY 4.0.",
                                    color = Color(0xFF8E8E93),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        } else {
                            SettingsSectionHeading(stringResource(R.string.voice_api_title), when (speechProvider) { "tikfinity" -> stringResource(R.string.voice_tikfinity_desc); "edge" -> stringResource(R.string.voice_edge_desc); else -> stringResource(R.string.voice_tiktok_desc) })
                            Column(settingsCardModifier()) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text(stringResource(R.string.voice_select_api), color = LocalAppThemeColors.current.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                                    OutlinedButton(
                                        onClick = { apiVoiceMenuExpanded = true },
                                        modifier = Modifier.fillMaxWidth().height(54.dp),
                                        shape = RoundedCornerShape(15.dp),
                                        enabled = speechProvider != "tikfinity" || !apiRandomVoice
                                    ) {
                                        Icon(Icons.Default.RecordVoiceOver, null, tint = LocalAppThemeColors.current.primary)
                                        Text("  $selectedApiVoiceName", modifier = Modifier.weight(1f))
                                        Icon(Icons.Default.ExpandMore, null)
                                    }
                                    if (apiVoiceMenuExpanded) {
                                        AlertDialog(
                                            onDismissRequest = { apiVoiceMenuExpanded = false },
                                            title = { Text(stringResource(R.string.voice_api_dialog_title, when (speechProvider) { "tikfinity" -> "TikFinity"; "edge" -> "Edge-TTS"; else -> "TikTok TTS" })) },
                                            text = {
                                                Column(
                                                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                                ) {
                                                    apiVoiceItems.forEach { voice ->
                                                        Surface(
                                                            onClick = {
                                                                when (speechProvider) { "edge" -> edgeVoiceId = voice.first; "tiktok" -> tikTokVoiceId = voice.first; else -> apiVoiceId = voice.first }
                                                                apiVoiceMenuExpanded = false
                                                            },
                                                            color = if (voice.first == selectedApiVoiceId) LocalAppThemeColors.current.primary.copy(alpha = .20f) else Color.White.copy(alpha = .045f),
                                                            shape = RoundedCornerShape(13.dp),
                                                            modifier = Modifier.fillMaxWidth()
                                                        ) {
                                                            Row(
                                                                Modifier.fillMaxWidth().padding(12.dp),
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                                    Text(voice.second, fontWeight = FontWeight.SemiBold)
                                                                    Text(voice.third, style = MaterialTheme.typography.bodySmall, color = LocalAppThemeColors.current.muted)
                                                                    Text(voice.first, style = MaterialTheme.typography.labelSmall, color = LocalAppThemeColors.current.muted)
                                                                }
                                                                if (voice.first == selectedApiVoiceId) Icon(Icons.Default.CheckCircle, contentDescription = "Seleccionada", tint = LocalAppThemeColors.current.secondary)
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                            confirmButton = {
                                                TextButton(onClick = { apiVoiceMenuExpanded = false }) { Text(stringResource(R.string.common_close_upper)) }
                                            }
                                        )
                                    }
                                    if (speechProvider == "tikfinity") {
                                        SettingSwitch(stringResource(R.string.voice_random_enabled), apiRandomVoice) { apiRandomVoice = it }
                                        Text("Cada comentario utilizará una voz TikFinity aleatoria del catálogo.", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                        OutlinedTextField(
                                            value = tikFinityChannelId,
                                            onValueChange = { tikFinityChannelId = it.filter(Char::isDigit).take(24) },
                                            label = { Text(stringResource(R.string.voice_tikfinity_channel_id)) },
                                            supportingText = { Text(stringResource(R.string.common_default_value_zero)) },
                                            modifier = Modifier.fillMaxWidth(),
                                            singleLine = true,
                                            shape = RoundedCornerShape(15.dp)
                                        )
                                    }
                                    Text("Cada proveedor conserva su propia voz seleccionada. Todos utilizan la misma cola FIFO; Piper mantiene sus modelos y ajustes locales independientes.", color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    }
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            AsyncImage(
                                model = "https://avatars.githubusercontent.com/u/319782514?v=4",
                                contentDescription = "Avatar de GitHub avambella-dev",
                                modifier = Modifier.size(46.dp).clip(CircleShape)
                                    .border(
                                        1.5.dp,
                                        Color.White,
                                        CircleShape
                                    ),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop
                            )
                            Text(
                                "@avambella-dev",
                                color = LocalAppThemeColors.current.secondary,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = .4.sp
                            )
                            Text(
                                "TIK TOK READER  •  v0.13.24",
                                color = LocalAppThemeColors.current.muted.copy(alpha = .7f),
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                letterSpacing = 1.sp
                            )
                            var byNameVisibleChars by remember { mutableStateOf(0) }
                            val byName = "BY A. VAMBELLA-DEV"
                            LaunchedEffect(Unit) {
                                for (index in 1..byName.length) {
                                    byNameVisibleChars = index
                                    delay(75)
                                }
                            }
                            Text(
                                text = byName.take(byNameVisibleChars),
                                color = LocalAppThemeColors.current.muted.copy(alpha = .85f),
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                letterSpacing = 1.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    }
                    }
                }
            }
        }
            if (showInitialSetup) {
                InitialSetupDialog(
                    onFinish = {
                        prefs.edit().putBoolean("initial_setup_completed", true).apply()
                        showInitialSetup = false
                    }
                )
            }
            if (showAppUpdateDialog && appUpdate != null) {
                var updateDialogEntered by remember { mutableStateOf(false) }
                val updateDialogScale by animateFloatAsState(
                    targetValue = if (updateDialogEntered) 1f else 0.92f,
                    animationSpec = tween(durationMillis = 360),
                    label = "updateDialogScale"
                )
                val updateDialogAlpha by animateFloatAsState(
                    targetValue = if (updateDialogEntered) 1f else 0f,
                    animationSpec = tween(durationMillis = 300),
                    label = "updateDialogAlpha"
                )
                LaunchedEffect(Unit) { updateDialogEntered = true }
                Dialog(
                    onDismissRequest = { showAppUpdateDialog = false },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp)
                            .widthIn(max = 420.dp)
                            .fillMaxHeight(0.9f)
                            .graphicsLayer {
                                scaleX = updateDialogScale
                                scaleY = updateDialogScale
                                alpha = updateDialogAlpha
                            },
                        shape = RoundedCornerShape(30.dp),
                        color = Color(0xFF0F0F0F),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            Color(0xFF333333)
                        ),
                        shadowElevation = 0.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 22.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(13.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(66.dp)
                                    .background(Color(0xFF64D9C5).copy(alpha = .13f), CircleShape)
                                    .border(1.dp, Color(0xFF8DE5D5).copy(alpha = .42f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.SystemUpdate,
                                    contentDescription = null,
                                    tint = Color(0xFF8DE5D5),
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Text(
                                "Nueva Actualización Disponible",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleLarge,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Surface(
                                color = Color(0xFF64D9C5).copy(alpha = .12f),
                                shape = RoundedCornerShape(18.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF8DE5D5).copy(alpha = .28f))
                            ) {
                                Text(
                                    "Tik Tok Reader ${appUpdate!!.versionName} ya está disponible.",
                                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                                    color = Color(0xFFBDF4E9),
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                            Text(
                                "Descarga e instala la nueva versión directamente desde la aplicación.",
                                color = Color(0xFFB5C0CE),
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            if (appUpdateStatus.isNotBlank()) {
                                Text(
                                    appUpdateStatus,
                                    color = Color(0xFF9AA8B8),
                                    style = MaterialTheme.typography.labelSmall,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showAppUpdateDialog = false },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(15.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .18f))
                                ) {
                                    Text(stringResource(R.string.common_later), color = Color(0xFFD4DCE5))
                                }
                                Button(
                                    onClick = { startAppUpdate() },
                                    modifier = Modifier.weight(1f),
                                    enabled = !appUpdateBusy,
                                    shape = RoundedCornerShape(15.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    if (appUpdateBusy) {
                                        CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Color.Black)
                                    } else {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                                    }
                                    Spacer(Modifier.width(7.dp))
                                    Text(
                                        if (appUpdateBusy) "PROCESANDO…" else if (downloadedUpdatePath == null) "ACTUALIZAR" else "INSTALAR",
                                        fontWeight = FontWeight.Bold
                                    )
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




private fun loadCustomCommandEntries(raw: String, prefs: android.content.SharedPreferences): List<CustomCommandEntry> =
    ChatCommandParser.parseConfig(raw).map { (trigger, response) ->
        CustomCommandEntry(
            title = prefs.getString("custom_command_title_$trigger", trigger).orEmpty().ifBlank { trigger },
            trigger = trigger,
            response = response
        )
    }


private fun splitList(value: String): List<String> =
    value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }



@Composable
private fun InitialSetupDialog(onFinish: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var backgroundAllowed by remember {
        mutableStateOf(isBackgroundActivityUnrestricted(context))
    }
    fun refreshPermissionStates() {
        notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        backgroundAllowed = isBackgroundActivityUnrestricted(context)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshPermissionStates()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Dialog(
        onDismissRequest = onFinish,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        // Match the dialog's system bars to the welcome background so Android
        // does not show contrasting horizontal edges above or below this screen.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.let { window ->
                val welcomeBarColor = android.graphics.Color.BLACK
                window.statusBarColor = welcomeBarColor
                window.navigationBarColor = welcomeBarColor
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    window.navigationBarDividerColor = welcomeBarColor
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                    window.isStatusBarContrastEnforced = false
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = androidx.compose.ui.graphics.RectangleShape,
            color = Color.Black,
            shadowElevation = 0.dp
        ) {
            Column(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp)
            ) {
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 10.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AsyncImage(
                            model = "https://avatars.githubusercontent.com/u/319782514?v=4",
                            contentDescription = "Avatar de GitHub avambella-dev",
                            modifier = Modifier.size(56.dp).clip(CircleShape)
                                .border(1.dp, Color(0xFF333333), CircleShape),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                        )
                    }
                    var greetingVisible by remember { mutableStateOf(false) }
                    var soyVisible by remember { mutableStateOf(false) }
                    var nameVisibleChars by remember { mutableStateOf(0) }
                    val welcomeName = "A. Vambella Dev"
                    LaunchedEffect(Unit) {
                        delay(70)
                        greetingVisible = true
                        delay(320)
                        soyVisible = true
                        for (index in 1..welcomeName.length) {
                            nameVisibleChars = index
                            delay(65)
                        }
                    }
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = if (greetingVisible) "Hola," else " ",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (soyVisible) {
                                Text(
                                    "Soy ",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    welcomeName.take(nameVisibleChars),
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1
                                )
                            }
                        }
                        Text("Bienvenido a Tik Tok Reader", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Prepara tu teléfono para mantener la lectura LIVE estable, incluso con la pantalla apagada.",
                            color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    HorizontalDivider(color = Color(0xFF222222))
                    Text("CONFIGURACIÓN INICIAL", color = Color(0xFF8E8E93), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.sp)
                    InitialSetupRow(
                        icon = Icons.Default.Notifications,
                        title = "Notificaciones",
                        description = "Permite ver el estado del servicio mientras Tik Tok Reader funciona.",
                        status = if (notificationsGranted) "Configurado" else "Pendiente",
                        complete = notificationsGranted,
                        actionLabel = "ABRIR",
                        onClick = { openInitialSetupSettings(context, Settings.ACTION_APP_NOTIFICATION_SETTINGS) }
                    )
                    InitialSetupRow(
                        icon = Icons.Default.Settings,
                        title = "Actividad en segundo plano",
                        description = "Revisa los ajustes de batería y selecciona 'Sin restricciones' o permite la actividad en segundo plano. El modo Ahorro/Optimizado no se marca como permiso activo.",
                        status = if (backgroundAllowed) "Sin restricciones" else "Ahorro o restricción activa",
                        complete = backgroundAllowed,
                        actionLabel = "ABRIR AJUSTES",
                        onClick = { openInitialSetupSettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }
                    )
                    Surface(
                        color = Color(0xFF0F0F0F),
                        shape = RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
                    ) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF8E8E93), modifier = Modifier.size(18.dp))
                            Text(
                                "Después, vuelve a Inicio, selecciona tu perfil de TikTok y pulsa Iniciar LIVE. Algunos teléfonos también requieren activar el inicio automático.",
                                color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Button(
                        onClick = onFinish,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp)
                    ) {
                        Text("LISTO, CONTINUAR", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Default.ArrowForward, contentDescription = null)
                    }
                    TextButton(
                        onClick = onFinish,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF8E8E93))
                    ) {
                        Text("CONFIGURAR MÁS TARDE", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun InitialSetupRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    status: String,
    complete: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Surface(
        color = Color(0xFF0F0F0F),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF222222))
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Surface(color = Color(0xFF1C1C1C), shape = RoundedCornerShape(9.dp), modifier = Modifier.size(34.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Text(title, modifier = Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                Icon(
                    if (complete) Icons.Default.CheckCircle else Icons.Default.Info,
                    contentDescription = status,
                    tint = Color(0xFF8E8E93),
                    modifier = Modifier.size(17.dp)
                )
            }
            Text(description, color = Color(0xFF8E8E93), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(status, modifier = Modifier.weight(1f), color = Color(0xFF8E8E93), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                OutlinedButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 3.dp),
                    modifier = Modifier.height(34.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF333333)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Text(actionLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun openInitialSetupSettings(context: Context, action: String) {
    val target = Intent(action).apply {
        when (action) {
            Settings.ACTION_APP_NOTIFICATION_SETTINGS -> putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> data = Uri.parse("package:${context.packageName}")
        }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(target)
    } catch (_: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

private fun isBackgroundActivityUnrestricted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true

    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return false
    val ignoresBatteryOptimizations = powerManager.isIgnoringBatteryOptimizations(context.packageName)

    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        activityManager?.isBackgroundRestricted == true

    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        ?: return false
    val backgroundMode = appOps.checkOpNoThrow(
        "android:run_in_background",
        android.os.Process.myUid(),
        context.packageName
    )
    val appOpsAllowsBackground = backgroundMode != AppOpsManager.MODE_IGNORED &&
        backgroundMode != AppOpsManager.MODE_ERRORED

    return ignoresBatteryOptimizations && !backgroundRestricted && appOpsAllowsBackground
}



private fun settingsCardModifier(): Modifier = Modifier
    .fillMaxWidth()
    .clip(RoundedCornerShape(16.dp))
    .background(Color(0xFF0F0F0F))
    .border(1.dp, Color(0xFF222222), RoundedCornerShape(16.dp))
    .padding(16.dp)


@Composable
private fun SettingsSectionHeading(title: String, description: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            title,
            color = Color(0xFF8E8E93),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (description.isNotBlank()) {
            Text(
                description,
                color = Color(0xFF8E8E93),
                fontSize = 12.sp
            )
        }
    }
}
