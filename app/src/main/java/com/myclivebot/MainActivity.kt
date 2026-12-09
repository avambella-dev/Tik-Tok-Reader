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
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.content.FileProvider
import android.content.ClipData
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import com.myclivebot.core.TikTokProfileLookup
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

private data class LiveCommentUi(val id: String, val username: String, val message: String, val avatarUrl: String?, val replyToDisplayName: String?, val receivedAt: Long, val isModerator: Boolean = false, val isFollower: Boolean = false, val skipped: Boolean = false)
private data class CustomCommandEntry(val title: String, val trigger: String, val response: String)
private data class SettingsCategory(val id: String, val title: String, val description: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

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
    private val liveCommentIds = HashSet<String>()
    private val voiceMutedFromService = mutableStateOf(false)
    private var statusReceiverRegistered = false
    private var liveChatGeneration = 0L
    private var clearHistoryOnFirstStart = false
    private var chatClearJob: Job? = null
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
                    liveHistory.clear()
                    liveHistory.addAll(LiveHistoryStore(this@MainActivity).load())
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
        var low = 0
        var high = liveComments.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (liveComments[middle].receivedAt <= comment.receivedAt) low = middle + 1
            else high = middle
        }
        liveComments.add(low, comment)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        liveHistory.addAll(LiveHistoryStore(this).load())
        // A cold launch clears old session history asynchronously in onStart.
        // The foreground LIVE service itself is never stopped or modified.
        clearHistoryOnFirstStart = savedInstanceState == null
        if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            var showBrandSplash by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                delay(850)
                showBrandSplash = false
            }
            Box(Modifier.fillMaxSize()) {
            BotApp(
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
                        .putExtra(BotForegroundService.EXTRA_VOLUME, settings.volume)
                        .putExtra(BotForegroundService.EXTRA_SPEED, settings.speed)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                },
                onDownloadVoice = { voiceId, onProgress, callback ->
                    lifecycleScope.launch {
                        runCatching {
                            PiperSpeechEngine.downloadVoice(this@MainActivity, voiceId) { percent, stage ->
                                runOnUiThread { onProgress(percent, stage) }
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
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color(0xFF07090D)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AndroidView(
                                factory = { context ->
                                    ImageView(context).apply {
                                        setImageResource(R.mipmap.ic_launcher)
                                        contentDescription = "Tik Tok Reader"
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    }
                                },
                                modifier = Modifier.size(92.dp)
                            )
                            Spacer(Modifier.height(18.dp))
                            Text("Tik Tok Reader", color = Color(0xFFE3E7EC), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text(stringResource(R.string.splash_tagline), color = Color(0xFF9AA3AE), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                        }
                    }
                }
            }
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
                    store.getAll()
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
    val prefs = remember { context.getSharedPreferences("tiklbot_preferences", Context.MODE_PRIVATE) }
    var showInitialSetup by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1250)
        if (!prefs.getBoolean("initial_setup_completed", false)) showInitialSetup = true
    }
    var selectedThemeId by remember { mutableStateOf(prefs.getString("appearance_theme", "obsidian") ?: "obsidian") }
    var amoledEnabled by remember { mutableStateOf(prefs.getBoolean("amoled_mode", false)) }
    val baseAppTheme = AppThemePresets.byId(selectedThemeId)
    val appTheme = if (amoledEnabled) baseAppTheme.copy(
        background = Color.Black,
        panel = Color(0xFF050505),
        gradient = listOf(Color.Black, Color(0xFF030303), Color.Black, Color(0xFF050505), Color.Black)
    ) else baseAppTheme

    var username by remember { mutableStateOf("") }
    var recentUsernames by remember {
        mutableStateOf((prefs.getString("recent_usernames_order", null)?.split("|")?.filter { it.isNotBlank() } ?: prefs.getStringSet("recent_usernames", mutableSetOf<String>()).orEmpty().toList()).take(8))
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
    var profileIsLive by remember { mutableStateOf<Boolean?>(null) }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var connectionsMenuExpanded by remember { mutableStateOf(false) }
    val recentLiveStatuses = remember { mutableStateMapOf<String, Boolean?>() }
    val normalizedProfileUsername = username.trim().removePrefix("@").substringBefore("/").trim()
    val cachedProfileAvatar = recentAvatarUrls[normalizedProfileUsername]
    val selectedProfileAvatar = recentAvatarUrls[selectedProfileUsername]
    val selectedProfileLive = recentLiveStatuses[selectedProfileUsername]
    LaunchedEffect(selectedProfileUsername) {
        prefs.edit().putString("selected_profile", selectedProfileUsername).apply()
        if (selectedProfileUsername.isNotBlank()) recentLiveStatuses[selectedProfileUsername] = TikTokProfileLookup.fetchLiveStatus(selectedProfileUsername)
    }
    LaunchedEffect(normalizedProfileUsername) {
        profileAvatarUrl = cachedProfileAvatar
            ?: normalizedProfileUsername.takeIf { it.isNotBlank() }?.let { prefs.getString("profile_avatar_cache_$it", null) }
        profileIsLive = null
        if (normalizedProfileUsername.isBlank()) {
            profileLookupBusy = false
        } else {
            profileLookupBusy = true
            delay(450)
            launch { profileIsLive = TikTokProfileLookup.fetchLiveStatus(normalizedProfileUsername) }
            val fetchedAvatar = TikTokProfileLookup.fetchAvatarUrl(normalizedProfileUsername)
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
    LaunchedEffect(recentUsernames) {
        recentUsernames.forEach { recent ->
            launch {
                recentLiveStatuses[recent] = TikTokProfileLookup.fetchLiveStatus(recent)
                if (recentAvatarUrls[recent].isNullOrBlank()) {
                    val avatar = TikTokProfileLookup.fetchAvatarUrl(recent)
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
        recentUsernames = if (exists) recentUsernames else (recentUsernames + cleanUsername).take(8)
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
        recentAvatarUrls[cleanUsername]?.let { context.imageLoader.diskCache?.remove(it) }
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
    var apiVoiceMenuExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Detenido") }
    var voiceInstalled by remember(voiceId) { mutableStateOf(PiperSpeechEngine.isVoiceInstalled(context, voiceId)) }
    val selectedProviderReady = speechProvider != "piper" || voiceInstalled
    var downloading by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf("") }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var downloadStage by remember { mutableStateOf("") }
    var showDeleteVoiceDialog by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDjMusic by remember { mutableStateOf(false) }
    var showPanel by remember { mutableStateOf(false) }
    var showPanelHistory by remember { mutableStateOf(false) }
    var selectedSettingsCategory by remember { mutableStateOf<String?>(null) }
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
                        appendLine("Proveedor de voz: $speechProvider")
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
    DisposableEffect(updaterLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !appUpdateBusy) {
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
    LaunchedEffect(selectedProfileUsername) { prefs.edit().putString("last_username", selectedProfileUsername).apply() }
    LaunchedEffect(voiceMuted) { prefs.edit().putBoolean("voice_muted", voiceMuted).apply() }
    LaunchedEffect(externalMuted) { voiceMuted = externalMuted }
    LaunchedEffect(readUsername, readAccountUsername, onlyUsername, ignoreEmojis, ignoreSymbols, followerOnlyChat, readFollows, readGifts, readShares, shareFollowerOnly, readJoins, joinFollowerOnly, readLikes, randomVoices, maxQueue, blockedWords, ignoredUsers, volume, speed, voiceId, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId) {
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
            .apply()
    }

    LaunchedEffect(readUsername, readAccountUsername, onlyUsername, ignoreEmojis, ignoreSymbols, maxQueue, blockedWords, ignoredUsers, volume, speed, voiceId, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId) {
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

    LaunchedEffect(customCommandsEnabled, customCommandsText, customCommandEntries, welcomeEnabled, welcomeTemplate, giftMinimumRepeat, giftAlertTemplate) {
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
        speed, voiceId, voiceInstalled, speechProvider, apiVoiceId, apiRandomVoice, tikFinityChannelId, edgeVoiceId, tikTokVoiceId, customCommandsEnabled, customCommandsText,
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
    val gradientTransition = rememberInfiniteTransition(label = "neonGlassBackground")
    val gradientPhase by gradientTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 18000, easing = LinearEasing), repeatMode = RepeatMode.Reverse),
        label = "neonGradientPhase"
    )

    CompositionLocalProvider(LocalAppThemeColors provides appTheme) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = appTheme.primary, secondary = appTheme.secondary,
            background = appTheme.background, surface = appTheme.panel,
            onBackground = Color(0xFFF0F1F3), onSurface = Color(0xFFF0F1F3),
            surfaceVariant = appTheme.surfaceVariant, onSurfaceVariant = appTheme.muted
        )
    ) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                // Read animation state in the draw phase so the whole UI is not recomposed every frame.
                drawRect(
                    Brush.linearGradient(
                        colors = appTheme.gradient,
                        start = Offset(0f, gradientPhase * 1150f),
                        end = Offset(1250f, 1800f - gradientPhase * 1150f)
                    )
                )
            }
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = Color(0xFFF0F1F3),
                topBar = {
                    TopAppBar(
                        title = {
                            var animatedBrandTitle by remember { mutableStateOf("Tik Tok Reader") }
                            LaunchedEffect(Unit) {
                                val target = "Tik Tok Reader"
                                val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
                                val random = kotlin.random.Random(System.currentTimeMillis())
                                repeat(22) {
                                    val chars = target.toCharArray()
                                    repeat(5) {
                                        val index = random.nextInt(chars.size)
                                        if (chars[index] != ' ') chars[index] = alphabet[random.nextInt(alphabet.length)]
                                    }
                                    animatedBrandTitle = String(chars)
                                    delay(42)
                                }
                                val revealed = target.toCharArray()
                                val order = target.indices.filter { target[it] != ' ' }.shuffled(random)
                                for (index in order) {
                                    revealed[index] = target[index]
                                    animatedBrandTitle = String(revealed)
                                    delay(48)
                                }
                                animatedBrandTitle = target
                            }
                            Text(
                                animatedBrandTitle,
                                modifier = Modifier.graphicsLayer {
                                    val motion = gradientPhase - .5f
                                    rotationZ = motion * .65f
                                    scaleX = 1f + (gradientPhase * .008f)
                                    scaleY = 1f + (gradientPhase * .008f)
                                },
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-.45).sp,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = Color.White,
                                    fontFamily = FontFamily.SansSerif,
                                    shadow = Shadow(
                                        color = Color(0xFF9B5CFF).copy(alpha = .45f + gradientPhase * .35f),
                                        blurRadius = 7f + gradientPhase * 8f
                                    )
                                )
                            )
                        },
                        actions = {
                            val profileAvatarScale by animateFloatAsState(
                                targetValue = if (profileMenuExpanded) 0.94f else 1f,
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
                                        onClick = { connectionsMenuExpanded = !connectionsMenuExpanded },
                                        modifier = Modifier.size(36.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color.White.copy(alpha = .045f),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, appTheme.secondary.copy(alpha = .28f)),
                                        shadowElevation = 5.dp
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Hub, contentDescription = stringResource(R.string.home_connections_accessibility), tint = appTheme.secondary, modifier = Modifier.size(18.dp))
                                            Box(
                                                Modifier.align(Alignment.BottomEnd).padding(5.dp).size(5.dp)
                                                    .clip(CircleShape).background(Color(0xFF36D6A0))
                                                    .border(1.dp, appTheme.panel, CircleShape)
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = connectionsMenuExpanded,
                                        onDismissRequest = { connectionsMenuExpanded = false },
                                        modifier = Modifier
                                            .background(
                                                Brush.linearGradient(listOf(appTheme.panel, appTheme.surfaceVariant, appTheme.panel)),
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
                                        .clickable { profileMenuExpanded = !profileMenuExpanded },
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = .07f),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (selectedProfileLive == true) Color(0xFFFF5555).copy(alpha = .8f) else appTheme.secondary.copy(alpha = .42f))
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        if (!selectedProfileAvatar.isNullOrBlank()) AsyncImage(
                                            model = tikTokAvatarImageRequest(context, selectedProfileAvatar),
                                            contentDescription = stringResource(R.string.home_selected_profile_accessibility, selectedProfileUsername),
                                            modifier = Modifier.fillMaxSize().clip(CircleShape),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                        ) else Icon(Icons.Default.AccountCircle, null, tint = LocalAppThemeColors.current.secondary, modifier = Modifier.size(27.dp))
                                        if (selectedProfileLive == true) Box(
                                            Modifier.align(Alignment.BottomEnd).padding(1.dp).size(10.dp).clip(CircleShape)
                                                .background(Color(0xFFFF4141)).border(1.5.dp, appTheme.panel, CircleShape)
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = profileMenuExpanded,
                                    onDismissRequest = { profileMenuExpanded = false },
                                    modifier = Modifier
                                        .background(
                                            Brush.linearGradient(listOf(appTheme.panel, appTheme.surfaceVariant, appTheme.panel)),
                                            RoundedCornerShape(22.dp)
                                        )
                                        .border(1.dp, Brush.linearGradient(listOf(appTheme.primary.copy(alpha = .48f), appTheme.secondary.copy(alpha = .28f), Color.White.copy(alpha = .10f))), RoundedCornerShape(22.dp))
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
                                            Text("${recentUsernames.size}/8", modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = appTheme.panel.copy(alpha = .94f),
                            titleContentColor = Color(0xFFF0F1F3),
                            actionIconContentColor = appTheme.secondary
                        )
                    )
                },
                bottomBar = {
                    FloatingBottomNavigationBar(
                        selectedHome = !showSettings && !showDjMusic && !showPanel,
                        selectedDjMusic = showDjMusic,
                        selectedSettings = showSettings,
                        selectedPanel = showPanel,
                        onHomeClick = { showSettings = false; showDjMusic = false; showPanel = false },
                        onDjMusicClick = { showSettings = false; showDjMusic = true; showPanel = false },
                        onSettingsClick = { showSettings = true; showDjMusic = false; showPanel = false; selectedSettingsCategory = null; showAppearanceSubpage = false; settingsSearchQuery = "" },
                        onPanelClick = {
                            showSettings = false
                            showDjMusic = false
                            showPanel = true
                        },
                        onSoundEffectsClick = {
                            comingSoonSection = "Sound Effects"
                            showComingSoonDialog = true
                        }
                    )
                }
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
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
                    // Keep the DJ screen and both WebViews alive while other tabs are displayed.
                    // The normal page is drawn above it whenever DJ Music is not selected.
                    DJMusicScreen(
                        Modifier.fillMaxSize().then(if (showDjMusic) Modifier else Modifier.alpha(0f))
                    )
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                    if (showDjMusic) {
                        Spacer(Modifier.fillMaxSize())
                    } else if (showPanel) {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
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
                                    onClick = { showPanelHistory = false },
                                    label = { Text("En vivo") },
                                    leadingIcon = { Icon(Icons.Default.GraphicEq, null) }
                                )
                                FilterChip(
                                    selected = showPanelHistory,
                                    onClick = { showPanelHistory = true },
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
                                        Slider(value = volume, onValueChange = { volume = it }, valueRange = 0f..1f)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.panel_reading_speed), fontWeight = FontWeight.SemiBold)
                                            Spacer(Modifier.weight(1f))
                                            Text(String.format(java.util.Locale.US, "%.2fx", speed), color = LocalAppThemeColors.current.secondary, fontWeight = FontWeight.Bold)
                                        }
                                        Slider(value = speed, onValueChange = { speed = it }, valueRange = 0.65f..1.5f)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(stringResource(R.string.panel_slow), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                            Text(stringResource(R.string.panel_fast), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { voiceMuted = !voiceMuted; onSetMuted(voiceMuted) },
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
                                        Icon(Icons.Default.Favorite, contentDescription = null, tint = Color(0xFFFF6B86))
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
                    } else if (!showSettings) {
                        Box(Modifier.fillMaxSize()) {
                            // Decorative 3D glass orbit: background-only, no impact on LIVE logic.
                            Box(
                                Modifier.align(Alignment.TopEnd).offset(x = 92.dp, y = (-58).dp)
                                    .size(238.dp)
                                    .graphicsLayer {
                                        rotationZ = gradientPhase * 360f
                                        rotationX = 58f
                                        cameraDistance = 22f * density
                                    }
                                    .border(
                                        1.dp,
                                        Brush.sweepGradient(
                                            listOf(
                                                appTheme.secondary.copy(alpha = .02f),
                                                appTheme.secondary.copy(alpha = .55f),
                                                Color.White.copy(alpha = .16f),
                                                appTheme.primary.copy(alpha = .52f),
                                                appTheme.secondary.copy(alpha = .02f)
                                            )
                                        ),
                                        CircleShape
                                    )
                            ) {
                                Box(
                                    Modifier.align(Alignment.Center).size(174.dp)
                                        .background(
                                            Brush.radialGradient(
                                                listOf(
                                                    appTheme.secondary.copy(alpha = .23f),
                                                    appTheme.primary.copy(alpha = .12f),
                                                    Color.Transparent
                                                )
                                            ),
                                            CircleShape
                                        )
                                        .border(1.dp, appTheme.secondary.copy(alpha = .12f), CircleShape)
                                )
                                Box(
                                    Modifier.align(Alignment.Center).size(112.dp)
                                        .background(
                                            Brush.radialGradient(
                                                listOf(Color.White.copy(alpha = .10f), appTheme.primary.copy(alpha = .09f), Color.Transparent)
                                            ),
                                            CircleShape
                                        )
                                )
                            }
                            Column(
                                Modifier.fillMaxSize().verticalScroll(homeScrollState)
                                    .padding(horizontal = 20.dp, vertical = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(22.dp)
                            ) {
                                // Home status and primary controls, kept directly on the full-screen background.
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Icon(Icons.Default.GraphicEq, null, tint = appTheme.secondary, modifier = Modifier.size(22.dp))
                                        Text(stringResource(R.string.home_control_center), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                                        Spacer(Modifier.weight(1f))
                                        Box(
                                            Modifier.size(9.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }
                                                .clip(CircleShape)
                                                .background(if (connected) appTheme.secondary else appTheme.primary)
                                        )
                                        Text(if (connected) "ACTIVO" else "EN ESPERA", color = if (connected) appTheme.secondary else appTheme.muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                    Text(status, style = MaterialTheme.typography.titleSmall, color = appTheme.secondary, fontWeight = FontWeight.SemiBold)
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = Color(0xFFFF4655).copy(alpha = .13f),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF6474).copy(alpha = .34f))
                                    ) {
                                        Text(
                                            when (speechProvider) {
                                                "tikfinity" -> "TIKFINITY API · CONTROL EN VIVO"
                                                "edge" -> "EDGE-TTS · CONTROL EN VIVO"
                                                "tiktok" -> "TIKTOK TTS · CONTROL EN VIVO"
                                                else -> "PIPER OFFLINE · CONTROL EN VIVO"
                                            },
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                            color = Color(0xFFFF7884),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = .65.sp
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Surface(
                                            onClick = {
                                                val clean = selectedProfileUsername.trim().removePrefix("@").substringBefore("/")
                                                when {
                                                    clean.isBlank() -> status = "Agrega y selecciona un perfil de TikTok"
                                                    !selectedProviderReady -> status = "Descarga primero la voz seleccionada"
                                                    else -> onStart(clean, buildReaderSettings())
                                                }
                                            },
                                            modifier = Modifier.weight(1f).height(58.dp),
                                            enabled = !downloading,
                                            shape = RoundedCornerShape(18.dp),
                                            color = Color.Transparent,
                                            border = androidx.compose.foundation.BorderStroke(1.dp, appTheme.secondary.copy(alpha = .58f)),
                                            shadowElevation = 12.dp
                                        ) {
                                            Box(
                                                Modifier.fillMaxSize().background(
                                                    Brush.linearGradient(
                                                        listOf(
                                                            appTheme.primary.copy(alpha = .96f),
                                                            appTheme.secondary.copy(alpha = .98f),
                                                            appTheme.primary.copy(alpha = .88f)
                                                        )
                                                    )
                                                ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(25.dp))
                                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                        Text(stringResource(R.string.home_start_live), color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge, letterSpacing = .8.sp)
                                                        Text(stringResource(R.string.home_live_connect), color = Color.White.copy(alpha = .78f), style = MaterialTheme.typography.labelSmall)
                                                    }
                                                }
                                            }
                                        }
                                        Surface(
                                            onClick = { onStop(); status = "Detenido" },
                                            modifier = Modifier.weight(1f).height(58.dp),
                                            shape = RoundedCornerShape(18.dp),
                                            color = Color.White.copy(alpha = .035f),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF6474).copy(alpha = .48f))
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxSize(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(Icons.Default.StopCircle, null, tint = Color(0xFFFF7884), modifier = Modifier.size(24.dp))
                                                Spacer(Modifier.width(9.dp))
                                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                    Text(stringResource(R.string.home_stop_live), color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge, letterSpacing = .8.sp)
                                                    Text(stringResource(R.string.home_live_disconnect), color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                    }
                                }

                                GlassCard {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                        Text("RECUENTO EN EL LIVE", color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(String.format(java.util.Locale.US, "%,d", liveStats.commentsReceived), color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineSmall)
                                                Text("Comentarios recibidos", color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                            }
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(String.format(java.util.Locale.US, "%,d", liveStats.newFollowers), color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineSmall)
                                                Text("Seguidores nuevos", color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }

                                // Profile search stays fully functional; only its presentation is simplified.
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Text("01", color = appTheme.secondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(stringResource(R.string.home_tiktok_connection), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                            Text(stringResource(R.string.home_search_add_profile), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                        Icon(Icons.Default.PersonSearch, null, tint = appTheme.secondary, modifier = Modifier.size(23.dp))
                                    }
                                    OutlinedTextField(
                                        value = username,
                                        onValueChange = { username = it },
                                        label = { Text(stringResource(R.string.home_tiktok_username)) },
                                        placeholder = { Text(stringResource(R.string.home_search_profile_placeholder)) },
                                        leadingIcon = { Icon(Icons.Default.Search, null, tint = appTheme.secondary) },
                                        trailingIcon = {
                                            if (username.isNotBlank()) {
                                                IconButton(onClick = { username = "" }) {
                                                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_clear_search))
                                                }
                                            }
                                        },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(16.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = appTheme.secondary,
                                            unfocusedBorderColor = appTheme.glassBorder.copy(alpha = .75f),
                                            focusedContainerColor = Color.White.copy(alpha = .045f),
                                            unfocusedContainerColor = Color.White.copy(alpha = .025f),
                                            cursorColor = appTheme.secondary
                                        )
                                    )
                                    if (normalizedProfileUsername.isNotBlank()) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            SubcomposeAsyncImage(
                                                model = tikTokAvatarImageRequest(context, profileAvatarUrl),
                                                contentDescription = "Avatar de @$normalizedProfileUsername",
                                                modifier = Modifier.size(58.dp).clip(CircleShape)
                                                    .background(appTheme.surfaceVariant),
                                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                                loading = {
                                                    Icon(Icons.Default.AccountCircle, null, tint = appTheme.secondary, modifier = Modifier.fillMaxSize())
                                                },
                                                error = {
                                                    Icon(Icons.Default.AccountCircle, null, tint = appTheme.secondary, modifier = Modifier.fillMaxSize())
                                                }
                                            )
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(
                                                    "@$normalizedProfileUsername",
                                                    color = Color.White,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    when {
                                                        profileLookupBusy -> "Buscando perfil…"
                                                        profileIsLive == true -> "● EN LIVE AHORA"
                                                        profileIsLive == false -> "FUERA DE LIVE"
                                                        else -> "Perfil listo para agregar"
                                                    },
                                                    color = if (profileIsLive == true) Color(0xFFFF5555) else appTheme.muted,
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                            FilledTonalIconButton(
                                                onClick = { saveRecentProfile(normalizedProfileUsername, profileAvatarUrl) },
                                                enabled = !profileLookupBusy &&
                                                    !recentUsernames.any { it.equals(normalizedProfileUsername, true) } &&
                                                    recentUsernames.size < 8,
                                                modifier = Modifier.size(42.dp),
                                                shape = RoundedCornerShape(13.dp),
                                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                    containerColor = Color(0xFF64D9C5),
                                                    contentColor = Color(0xFF10201F),
                                                    disabledContainerColor = Color.White.copy(alpha = .07f),
                                                    disabledContentColor = appTheme.muted
                                                )
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.home_add_profile_accessibility))
                                            }
                                        }
                                        if (recentUsernames.any { it.equals(normalizedProfileUsername, true) }) {
                                            Text(stringResource(R.string.home_profile_already_added), color = appTheme.muted, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    Text(
                                        "Tus perfiles guardados aparecen al tocar el avatar de la esquina superior. Las fotos se conservan en caché.",
                                        color = appTheme.muted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }

                                HorizontalDivider(color = Color.White.copy(alpha = .12f))
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Text("02", color = appTheme.secondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black)
                                        Text(stringResource(R.string.home_live_chat), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                        Spacer(Modifier.weight(1f))
                                        Icon(Icons.Default.Forum, null, tint = appTheme.secondary, modifier = Modifier.size(20.dp))
                                    }
                                    LiveChatPanel(
                                        liveComments = liveComments,
                                        onSkipComment = onSkipComment,
                                        onClearChat = onClearChat,
                                        modifier = Modifier
                                    )
                                }
                            }
                        }
                    } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                    item {
                        val categories = listOf(
                            SettingsCategory("display_language", stringResource(R.string.settings_display), stringResource(R.string.settings_display_desc), Icons.Default.Palette),
                            SettingsCategory("storage", stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_desc), Icons.Default.Storage),
                            SettingsCategory("app", stringResource(R.string.settings_app), stringResource(R.string.settings_app_desc), Icons.Default.Settings),
                            SettingsCategory("voice_provider", stringResource(R.string.settings_voice), stringResource(R.string.settings_voice_desc), Icons.Default.RecordVoiceOver),
                            SettingsCategory("live", stringResource(R.string.settings_live), stringResource(R.string.settings_live_desc), Icons.Default.Forum)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (selectedSettingsCategory == null) {
                                Text(stringResource(R.string.settings_label), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                                Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                OutlinedTextField(
                                    value = settingsSearchQuery,
                                    onValueChange = { settingsSearchQuery = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    shape = RoundedCornerShape(15.dp),
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    placeholder = { Text(stringResource(R.string.settings_search)) },
                                    trailingIcon = {
                                        if (settingsSearchQuery.isNotBlank()) IconButton(onClick = { settingsSearchQuery = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_clear_search))
                                        }
                                    }
                                )
                                categories.filter {
                                    settingsSearchQuery.isBlank() ||
                                        it.title.contains(settingsSearchQuery, true) ||
                                        it.description.contains(settingsSearchQuery, true)
                                }.forEach { category ->
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { selectedSettingsCategory = category.id; showAppearanceSubpage = false; settingsSearchQuery = "" }
                                            .padding(vertical = 11.dp)
                                    ) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Icon(category.icon, contentDescription = null, tint = appTheme.secondary, modifier = Modifier.size(23.dp))
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(category.title, fontWeight = FontWeight.SemiBold)
                                                Text(category.description, color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                            }
                                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = appTheme.muted)
                                        }
                                    }
                                    HorizontalDivider(color = Color.White.copy(alpha = .075f))
                                }
                                if (categories.none { settingsSearchQuery.isBlank() || it.title.contains(settingsSearchQuery, true) || it.description.contains(settingsSearchQuery, true) }) {
                                    Text(stringResource(R.string.settings_no_categories), color = appTheme.muted, style = MaterialTheme.typography.bodySmall)
                                }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    IconButton(onClick = {
                                        if (selectedSettingsCategory == "display_language" && showAppearanceSubpage) {
                                            showAppearanceSubpage = false
                                        } else {
                                            selectedSettingsCategory = null
                                            showAppearanceSubpage = false
                                            settingsSearchQuery = ""
                                        }
                                    }) {
                                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(if (showAppearanceSubpage) R.string.settings_back_display else R.string.settings_back_categories))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.settings_label), color = appTheme.secondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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
                            SectionHeader("02", stringResource(R.string.settings_language), stringResource(R.string.settings_language_desc))
                            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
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
                        SectionHeader("01", stringResource(R.string.settings_appearance), stringResource(R.string.settings_appearance_header))
                    }
                    item {
                        Column(Modifier.fillMaxWidth()) {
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
                            SectionHeader("02", stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_header))
                            Column(Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(stringResource(R.string.settings_storage_explain), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.cacheDir.deleteRecursively()
                                                context.imageLoader.memoryCache?.clear()
                                                context.imageLoader.diskCache?.clear()
                                            }.onSuccess {
                                                cacheClearedMessage = context.getString(R.string.settings_cache_cleared)
                                            }.onFailure {
                                                cacheClearedMessage = context.getString(R.string.settings_cache_failed, it.message ?: "unknown error")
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
                        SectionHeader("02", stringResource(R.string.settings_updater_title), stringResource(R.string.settings_updater_desc))
                    }
                    item {
                        Column(Modifier.fillMaxWidth()) {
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
                        SectionHeader("03", stringResource(R.string.settings_live_reading_title), stringResource(R.string.settings_live_reading_desc))
                    }
                    item {
                        Column(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingSwitch(stringResource(R.string.live_read_username), readUsername) { readUsername = it }
                                SettingSwitch(stringResource(R.string.live_read_account_username), readAccountUsername) { readAccountUsername = it }
                                Text(stringResource(R.string.live_account_username_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                SettingSwitch(stringResource(R.string.live_only_username), onlyUsername) { onlyUsername = it }
                                SettingSwitch(stringResource(R.string.live_ignore_emojis), ignoreEmojis) { ignoreEmojis = it }
                                SettingSwitch(stringResource(R.string.live_ignore_symbols), ignoreSymbols) { ignoreSymbols = it }
                                SettingSwitch(stringResource(R.string.live_followers_only), followerOnlyChat) { followerOnlyChat = it }
                                SettingSwitch(stringResource(R.string.live_alert_follows), readFollows) { readFollows = it }
                                SettingSwitch(stringResource(R.string.live_alert_gifts), readGifts) { readGifts = it }
                                HorizontalDivider(color = Color.White.copy(alpha = .09f))
                                Text(stringResource(R.string.live_activity_alerts), color = LocalAppThemeColors.current.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                                SettingSwitch(stringResource(R.string.live_alert_shares), readShares) { readShares = it }
                                if (readShares) SettingSwitch(stringResource(R.string.live_shares_followers), shareFollowerOnly) { shareFollowerOnly = it }
                                SettingSwitch(stringResource(R.string.live_alert_joins), readJoins) { readJoins = it }
                                if (readJoins) SettingSwitch(stringResource(R.string.live_joins_followers), joinFollowerOnly) { joinFollowerOnly = it }
                                SettingSwitch(stringResource(R.string.live_alert_likes), readLikes) { readLikes = it }
                                Text(stringResource(R.string.live_alerts_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                if (speechProvider == "piper") {
                                    SettingSwitch(stringResource(R.string.live_random_piper), randomVoices) { randomVoices = it }
                                    Text(stringResource(R.string.live_random_piper_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(stringResource(R.string.live_follower_filter_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider(color = Color.White.copy(alpha = .09f))
                                EditableStringList(
                                    title = stringResource(R.string.live_blocked_words),
                                    placeholder = stringResource(R.string.live_add_word),
                                    items = splitList(blockedWords),
                                    onItemsChange = { blockedWords = it.joinToString("\n") }
                                )
                                EditableStringList(
                                    title = stringResource(R.string.live_ignored_users),
                                    placeholder = stringResource(R.string.live_username_placeholder),
                                    items = splitList(ignoredUsers),
                                    onItemsChange = { ignoredUsers = it.joinToString("\n") }
                                )
                                OutlinedTextField(value = maxQueue, onValueChange = { maxQueue = it.filter(Char::isDigit).take(3) }, label = { Text(stringResource(R.string.live_queue_size)) }, leadingIcon = { Icon(Icons.Default.Queue, null, tint = LocalAppThemeColors.current.primary) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp))
                            }
                        }
                    }
                    item {
                        SectionHeader("04", stringResource(R.string.settings_chat_automation_title), stringResource(R.string.settings_chat_automation_desc))
                    }
                    item {
                        Column(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SettingSwitch(stringResource(R.string.automation_custom_commands), customCommandsEnabled) { customCommandsEnabled = it }
                                CustomCommandEditor(
                                    commands = customCommandEntries,
                                    onCommandsChange = { updated ->
                                        customCommandEntries = updated
                                        customCommandsText = updated.joinToString("\n") { "${it.trigger}=${it.response}" }
                                    }
                                )
                                Text(stringResource(R.string.automation_command_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider(color = Color.White.copy(alpha = .09f))
                                SettingSwitch(stringResource(R.string.automation_welcome_toggle), welcomeEnabled) { welcomeEnabled = it }
                                OutlinedTextField(
                                    value = welcomeTemplate,
                                    onValueChange = { welcomeTemplate = it.take(280) },
                                    label = { Text(stringResource(R.string.automation_welcome_label)) },
                                    supportingText = { Text(stringResource(R.string.automation_welcome_help)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = false,
                                    minLines = 2,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                HorizontalDivider(color = Color.White.copy(alpha = .09f))
                                OutlinedTextField(
                                    value = giftMinimumRepeat,
                                    onValueChange = { giftMinimumRepeat = it.filter(Char::isDigit).take(3) },
                                    label = { Text(stringResource(R.string.automation_gift_repeat_label)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                OutlinedTextField(
                                    value = giftAlertTemplate,
                                    onValueChange = { giftAlertTemplate = it.take(280) },
                                    label = { Text(stringResource(R.string.automation_gift_template_label)) },
                                    placeholder = { Text(stringResource(R.string.automation_gift_template_placeholder)) },
                                    supportingText = { Text(stringResource(R.string.automation_gift_template_help)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 2,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                Text(stringResource(R.string.automation_gift_counter_help), color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    }
                    if (selectedSettingsCategory == "voice_provider") {
                    item {
                        SectionHeader("05", stringResource(R.string.settings_voice_provider_title), stringResource(R.string.settings_voice_provider_desc))
                    }
                    item {
                        Column(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf("piper" to "Piper", "tikfinity" to "TikFinity", "edge" to "Edge", "tiktok" to "TikTok").forEach { (provider, label) ->
                                        Button(
                                            onClick = { speechProvider = provider },
                                            modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 8.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = if (speechProvider == provider) LocalAppThemeColors.current.primary else Color.White.copy(alpha = .08f), contentColor = Color.White),
                                            shape = RoundedCornerShape(12.dp)
                                        ) { Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                                    }
                                }
                                Text(
                                    when (speechProvider) {
                                        "piper" -> "Piper genera voz en el dispositivo y puede funcionar sin internet."
                                        "tikfinity" -> "TikFinity genera audio MP3 mediante su API. Requiere conexión a internet."
                                        "edge" -> "Edge-TTS utiliza las voces neuronales de Microsoft mediante WebSocket seguro."
                                        else -> "TikTok TTS genera audio MP3 mediante el servicio de voces de TikTok."
                                    }, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    item {
                        if (speechProvider == "piper") {
                        SectionHeader("06", stringResource(R.string.voice_piper_catalog), stringResource(R.string.voice_piper_catalog_desc))
                        Column(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Text(stringResource(R.string.voice_select), color = LocalAppThemeColors.current.secondary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                                OutlinedButton(
                                    onClick = { voiceMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth().height(54.dp),
                                    shape = RoundedCornerShape(15.dp)
                                ) {
                                    Icon(Icons.Default.RecordVoiceOver, null, tint = LocalAppThemeColors.current.primary)
                                    Text("  ${selectedVoice.name}", modifier = Modifier.weight(1f))
                                    Icon(Icons.Default.ExpandMore, null)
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
                                                    val installed = PiperSpeechEngine.isVoiceInstalled(context, voice.id)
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
                                Text(selectedVoice.description, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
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
                                                        voiceInstalled = PiperSpeechEngine.isVoiceInstalled(context, voiceId)
                                                        voiceError = if (voiceInstalled) "Voz instalada y validada." else "No se pudo validar el modelo."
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
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3263E), contentColor = Color.White),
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
    
                        } else {
                            SectionHeader("06", stringResource(R.string.voice_api_title), when (speechProvider) { "tikfinity" -> stringResource(R.string.voice_tikfinity_desc); "edge" -> stringResource(R.string.voice_edge_desc); else -> stringResource(R.string.voice_tiktok_desc) })
                            Column(Modifier.fillMaxWidth()) {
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
                                        Brush.linearGradient(listOf(Color(0xFF64D9C5), Color(0xFF75A9FF))),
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
                                "TIK TOK READER  •  v0.13.23",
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
                            .graphicsLayer {
                                scaleX = updateDialogScale
                                scaleY = updateDialogScale
                                alpha = updateDialogAlpha
                            },
                        shape = RoundedCornerShape(30.dp),
                        color = Color(0xE817202B),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            Brush.linearGradient(
                                listOf(
                                    Color(0xFF8DE5D5).copy(alpha = .72f),
                                    Color.White.copy(alpha = .18f),
                                    Color(0xFF75A9FF).copy(alpha = .38f)
                                )
                            )
                        ),
                        shadowElevation = 28.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color.White.copy(alpha = .075f),
                                            Color(0xFF101923).copy(alpha = .18f),
                                            Color(0xFF64D9C5).copy(alpha = .045f)
                                        )
                                    )
                                )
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
                                        containerColor = Color(0xFF64D9C5),
                                        contentColor = Color(0xFF10201E)
                                    )
                                ) {
                                    if (appUpdateBusy) {
                                        CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Color(0xFF10201E))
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

@Composable
private fun LiveChatPanel(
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
                                                Surface(color = Color(0xFF7657D8).copy(alpha = .22f), shape = RoundedCornerShape(6.dp)) {
                                                    Text("Moderador", modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = Color(0xFFC6B5FF), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            if (comment.isFollower) {
                                                Surface(color = Color(0xFF168C91).copy(alpha = .22f), shape = RoundedCornerShape(6.dp)) {
                                                    Text("Follower", modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = Color(0xFF77E3E0), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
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
                                shadowElevation = 8.dp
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

@Composable
private fun FloatingBottomNavigationBar(
    selectedHome: Boolean,
    selectedDjMusic: Boolean,
    selectedSettings: Boolean,
    selectedPanel: Boolean,
    onHomeClick: () -> Unit,
    onDjMusicClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onPanelClick: () -> Unit,
    onSoundEffectsClick: () -> Unit
) {
    val appTheme = LocalAppThemeColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .shadow(14.dp, CircleShape)
            .border(1.dp, appTheme.glassBorder, CircleShape),
        shape = CircleShape,
        color = appTheme.panel,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedHome,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Home",
                icon = { Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onHomeClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedDjMusic,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "DJ Music",
                icon = { Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onDjMusicClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedSettings,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Settings",
                icon = { Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(22.dp)) },
                onClick = onSettingsClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = selectedPanel,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Panel",
                icon = { Icon(Icons.Default.Dashboard, contentDescription = null, modifier = Modifier.size(21.dp)) },
                onClick = onPanelClick
            )
            FloatingBottomNavigationItem(
                modifier = Modifier.weight(1f),
                selected = false,
                selectedColor = appTheme.secondary,
                inactiveColor = appTheme.muted,
                indicatorColor = appTheme.primary,
                label = "Sound Effects",
                icon = { Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(21.dp)) },
                onClick = onSoundEffectsClick
            )
        }
    }
}

@Composable
private fun FloatingBottomNavigationItem(
    modifier: Modifier = Modifier,
    selected: Boolean,
    selectedColor: Color,
    inactiveColor: Color,
    indicatorColor: Color,
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val itemColor = if (selected) selectedColor else inactiveColor
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides itemColor) {
            icon()
        }
        Text(
            text = label,
            color = itemColor,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            lineHeight = 11.sp,
            maxLines = 1,
            softWrap = false
        )
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .size(width = 16.dp, height = 2.5.dp)
                .clip(CircleShape)
                .background(if (selected) indicatorColor else Color.Transparent)
        )
    }
}

@Composable
private fun GlassCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        content = content
    )
}

@Composable
private fun SectionHeader(number: String, title: String, subtitle: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(number, color = LocalAppThemeColors.current.primary, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge)
        Column {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = LocalAppThemeColors.current.muted, style = MaterialTheme.typography.bodySmall)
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

@Composable
private fun CustomCommandEditor(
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

private fun splitList(value: String): List<String> =
    value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }


@Composable
private fun EditableStringList(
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
private fun SettingSwitch(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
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
                val welcomeBarColor = android.graphics.Color.rgb(16, 21, 29)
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
            color = Color(0xFF10151D),
            shadowElevation = 0.dp
        ) {
            Column(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp)
            ) {
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AsyncImage(
                            model = "https://avatars.githubusercontent.com/u/319782514?v=4",
                            contentDescription = "Avatar de GitHub avambella-dev",
                            modifier = Modifier.size(76.dp).clip(CircleShape)
                                .border(2.dp, Brush.linearGradient(listOf(Color(0xFF64D9C5), Color(0xFF75A9FF))), CircleShape),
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
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = if (greetingVisible) "Hola," else " ",
                            color = Color(0xFF8DE5D5),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleLarge,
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
                                    style = MaterialTheme.typography.headlineSmall
                                )
                                Text(
                                    welcomeName.take(nameVisibleChars),
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    style = MaterialTheme.typography.headlineSmall,
                                    maxLines = 1
                                )
                            }
                        }
                        Text("Bienvenido a Tik Tok Reader", color = Color(0xFF8DE5D5), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Vamos a preparar tu teléfono para mantener la lectura LIVE estable, incluso cuando la pantalla esté apagada.",
                            color = Color(0xFFADB8C7), style = MaterialTheme.typography.bodySmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = .10f))
                    Text("CONFIGURACIÓN INICIAL", color = Color(0xFF8DE5D5), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.1.sp)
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
                    Surface(color = Color.White.copy(alpha = .045f), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF8DE5D5), modifier = Modifier.size(19.dp))
                            Text(
                                "Después, vuelve a Home, selecciona tu perfil de TikTok y pulsa Iniciar LIVE. En algunos teléfonos también existe un ajuste de inicio automático del fabricante.",
                                color = Color(0xFFADB8C7), style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Button(
                        onClick = onFinish,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(17.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF16A34A),
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 1.dp)
                    ) {
                        Text("LISTO, CONTINUAR", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Default.ArrowForward, contentDescription = null)
                    }
                    TextButton(
                        onClick = onFinish,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFB8C4D1))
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
        color = Color.White.copy(alpha = .045f),
        shape = RoundedCornerShape(17.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (complete) Color(0xFF64D9C5).copy(alpha = .28f) else Color.White.copy(alpha = .08f))
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(icon, contentDescription = null, tint = Color(0xFF8DE5D5), modifier = Modifier.size(20.dp))
                Text(title, modifier = Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold)
                Icon(
                    if (complete) Icons.Default.CheckCircle else Icons.Default.Info,
                    contentDescription = status,
                    tint = if (complete) Color(0xFF64D9C5) else Color(0xFFFFC66D),
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(description, color = Color(0xFFADB8C7), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(status, modifier = Modifier.weight(1f), color = if (complete) Color(0xFF64D9C5) else Color(0xFFFFC66D), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 13.dp, vertical = 5.dp)) {
                    Text(actionLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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

