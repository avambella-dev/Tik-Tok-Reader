package com.myclivebot.core

import java.io.Closeable
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class CommentHandlingResult { ACCEPTED, FILTERED, RETRY }

data class LivePipelineStats(
    val commentsReceived: Long,
    val commentsFiltered: Long,
    val commentsQueued: Long,
    val eventsReceived: Long,
    val eventsQueued: Long,
    val speechQueueSize: Int,
    val commentQueueWaitLastMs: Long = 0L,
    val commentQueueWaitMaxMs: Long = 0L,
    val commentsStarted: Long = 0L
)

/** Incoming TikTok events are filtered against the latest settings without reconnecting. */
class CommentPipeline(
    private val filter: CommentFilter,
    private val speechQueue: SpeechQueueWorker,
    initialSettings: ReaderSettings,
    private val followBatchWindowMs: Long = DEFAULT_FOLLOW_BATCH_WINDOW_MS,
    private val giftBatchWindowMs: Long = DEFAULT_GIFT_BATCH_WINDOW_MS,
    private val alertRetryDelayMs: Long = DEFAULT_ALERT_RETRY_DELAY_MS
) : Closeable {
    private val settings = AtomicReference(initialSettings)
    private val welcomeTracker = WelcomeMessageTracker()
    private val shareAlertTracker = ShareAlertTracker()
    private val likeAlertTracker = LikeAlertTracker()
    private val speakerTracker = CommentSpeakerTracker()
    private val commentsReceived = AtomicLong()
    private val commentsFiltered = AtomicLong()
    private val commentsQueued = AtomicLong()
    private val eventsReceived = AtomicLong()
    private val eventsQueued = AtomicLong()
    private val alertLock = Any()
    private val alertScheduler =
        ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "TikLBot-Alert-Batching").apply { isDaemon = true }
        }.apply {
            // Remove cancelled debounce tasks immediately during rapid event bursts.
            removeOnCancelPolicy = true
        }
    private val pendingFollows = LinkedHashMap<String, String>()
    // A follower is announced at most once during this LIVE session, even across batches.
    private val announcedFollows = LinkedHashSet<String>()
    private val pendingGifts = LinkedHashMap<String, GiftBatchItem>()
    // Keep completed combo counts briefly so late cumulative updates cannot replay a spoken batch.
    private val announcedGiftGroups = LinkedHashMap<String, AnnouncedGiftGroup>()
    private var pendingGiftOverflowUsers = 0
    private var pendingGiftOverflowCount = 0L
    private var followFlush: ScheduledFuture<*>? = null
    private var giftFlush: ScheduledFuture<*>? = null
    @Volatile private var closed = false

    private data class GiftBatchItem(
        val displayName: String,
        val giftName: String,
        var count: Long,
        val groupCounts: MutableMap<String, Long> = LinkedHashMap()
    )

    private data class AnnouncedGiftGroup(
        val count: Long,
        val announcedAtMs: Long
    )

    companion object {
        const val DEFAULT_FOLLOW_BATCH_WINDOW_MS = 4_000L
        const val DEFAULT_GIFT_BATCH_WINDOW_MS = 3_000L
        const val DEFAULT_ALERT_RETRY_DELAY_MS = 500L
        private const val MAX_BATCH_USERS = 1_000
        // 15 gift announcements plus an optional overflow notice fit the default priority lane.
        private const val MAX_GIFT_ITEMS_PER_FLUSH = 15
        private const val MAX_GIFT_GROUPS_PER_USER = 512
        private const val MAX_ANNOUNCED_GIFT_GROUPS = 10_000
        private const val ANNOUNCED_GIFT_GROUP_TTL_MS = 30L * 60L * 1_000L
        private const val MAX_ANNOUNCED_FOLLOWERS = 10_000
        private const val MAX_NAMES_IN_ALERT = 3
    }

    fun updateSettings(next: ReaderSettings) {
        settings.set(next)
    }

    fun onComment(comment: LiveComment): CommentHandlingResult {
        if (closed) return CommentHandlingResult.RETRY
        commentsReceived.incrementAndGet()
        val current = settings.get()
        if (!filter.shouldRead(comment, current)) {
            commentsFiltered.incrementAndGet()
            return CommentHandlingResult.FILTERED
        }
        // Preview the welcome without consuming it. The welcome and comment
        // are committed together only if the speech queue accepts both.
        val welcomeSpeech = welcomeTracker.previewMessageFor(
            comment,
            current,
            filter.usernameForSpeech(comment, current)
        )?.let { welcome ->
            filter.toSpeech(
                comment.copy(text = welcome),
                current.copy(readUsername = false, onlyUsername = false)
            )
        }

        // A speaker is named once when they take the floor. Consecutive comments
        // from that same person omit the name until another accepted speaker appears.
        val announceSpeaker = speakerTracker.shouldAnnounce(comment)

        // Commands are local speech responses only; this app does not send chat messages.
        val commandResponse = if (current.customCommandsEnabled) {
            ChatCommandParser.responseFor(
                comment.text,
                filter.usernameForSpeech(comment, current),
                current.customCommands,
                comment.isModerator
            )
        } else null
        val replyDisplayName = comment.replyToDisplayName?.takeIf { it.isNotBlank() }
        val replyProfileUsername = comment.replyToProfileUsername?.takeIf { it.isNotBlank() }
        val replyTarget = if (current.useProfileUsername) {
            replyProfileUsername ?: replyDisplayName
        } else {
            replyDisplayName ?: replyProfileUsername
        }
        val replyTargetNames = listOfNotNull(replyDisplayName, replyProfileUsername).distinct()
        val speechComment = when {
            commandResponse != null -> comment.copy(
                text = commandResponse,
                replyToDisplayName = null,
                replyToProfileUsername = null
            )
            replyTarget != null -> {
                val cleanReplyText = replyTargetNames.fold(comment.text) { text, targetName ->
                    val replyMention = Regex("(?i)@${Regex.escape(targetName)}(?![\\p{L}\\p{N}_])")
                    text.replace(replyMention, "")
                }.replace(Regex("\\s+"), " ").trim()
                val safeSpeaker = filter.usernameForSpeech(comment, current)
                val safeTarget = filter.usernameForSpeech(
                    replyDisplayName ?: replyProfileUsername.orEmpty(),
                    replyProfileUsername.orEmpty(),
                    current
                )
                comment.copy(
                    text = if (cleanReplyText.isBlank()) {
                        "${safeSpeaker} le respondió a ${safeTarget}"
                    } else {
                        "${safeSpeaker} le respondió a ${safeTarget}: ${cleanReplyText}"
                    },
                    replyToDisplayName = null,
                    replyToProfileUsername = null
                )
            }
            else -> comment
        }
        val speechSettings = current.copy(
            onlyUsername = if (commandResponse != null || replyTarget != null) false else current.onlyUsername,
            readUsername = current.readUsername && announceSpeaker && replyTarget == null
        )
        val speech = filter.toSpeech(speechComment, speechSettings)
        if (speech.isBlank() && welcomeSpeech == null) {
            // The filter accepted the source text, but sanitization left nothing
            // to say. Treat it as intentionally handled so the frame can be ACKed.
            commentsFiltered.incrementAndGet()
            return CommentHandlingResult.FILTERED
        }
        val queueItems = buildList {
            welcomeSpeech?.let { add(it to null) }
            add(speech to comment.id)
        }
        if (closed) return CommentHandlingResult.RETRY
        val queued = speechQueue.enqueueComments(queueItems)
        if (!queued || closed) return CommentHandlingResult.RETRY
        if (welcomeSpeech != null) welcomeTracker.confirmQueued(comment)
        speakerTracker.markQueued(comment)
        commentsQueued.incrementAndGet()
        return CommentHandlingResult.ACCEPTED
    }

    /** Compatibility helper for callers/tests that only need a queued/not-queued answer. */
    fun onEvent(event: LiveEvent): Boolean = handleEvent(event) == CommentHandlingResult.ACCEPTED

    /** Distinguishes intentionally filtered events from events that must be retried by TikTok. */
    fun handleEvent(event: LiveEvent): CommentHandlingResult {
        eventsReceived.incrementAndGet()
        if (closed) return CommentHandlingResult.RETRY
        val current = settings.get()
        val outcome = when (event.type) {
            LiveEventType.FOLLOW -> queueFollowResult(event, current)
            LiveEventType.GIFT -> queueGiftResult(event, current)
            LiveEventType.SHARE -> {
                val speech = shareAlertTracker.render(event, current)
                if (speech.isNullOrBlank()) CommentHandlingResult.FILTERED else {
                    val accepted = speechQueue.enqueue(speech, priority = true)
                    if (accepted) {
                        shareAlertTracker.confirmQueued(event)
                        CommentHandlingResult.ACCEPTED
                    } else {
                        shareAlertTracker.rollbackIfNotQueued(event)
                        CommentHandlingResult.RETRY
                    }
                }
            }
            LiveEventType.JOIN -> {
                if (!current.readJoins || current.joinFollowerOnly && event.isFollower != true) {
                    CommentHandlingResult.FILTERED
                } else {
                    val speech = "@${ChatCommandParser.spokenUsername(event.displayName).removePrefix("@")} se ha unido al live"
                    if (speechQueue.enqueue(speech, priority = true)) CommentHandlingResult.ACCEPTED
                    else CommentHandlingResult.RETRY
                }
            }
            LiveEventType.LIKE -> {
                val speech = likeAlertTracker.render(event, current)
                if (speech.isNullOrBlank()) CommentHandlingResult.FILTERED else {
                    val accepted = speechQueue.enqueue(speech, priority = true)
                    if (accepted) {
                        likeAlertTracker.confirmQueued(event)
                        CommentHandlingResult.ACCEPTED
                    } else {
                        likeAlertTracker.rollbackIfNotQueued(event)
                        CommentHandlingResult.RETRY
                    }
                }
            }
        }
        if (outcome == CommentHandlingResult.ACCEPTED) eventsQueued.incrementAndGet()
        return outcome
    }

    private fun queueFollowResult(event: LiveEvent, current: ReaderSettings): CommentHandlingResult {
        if (!current.readFollows) return CommentHandlingResult.FILTERED
        val name = ChatCommandParser.spokenUsername(event.displayName)
        val key = event.userId.trim().ifBlank { event.displayName.trim().lowercase() }
        if (key.isBlank()) return CommentHandlingResult.FILTERED
        synchronized(alertLock) {
            if (closed) return CommentHandlingResult.RETRY
            if (pendingFollows.containsKey(key) || announcedFollows.contains(key)) {
                return CommentHandlingResult.FILTERED
            }
            // A full pending batch is temporary backpressure: let the connector retry this event.
            if (pendingFollows.size >= MAX_BATCH_USERS) return CommentHandlingResult.RETRY
            pendingFollows[key] = name
            scheduleFollowFlushLocked(followBatchWindowMs.coerceAtLeast(0L))
        }
        return CommentHandlingResult.ACCEPTED
    }

    private fun queueGiftResult(event: LiveEvent, current: ReaderSettings): CommentHandlingResult {
        if (!GiftAlertRules.shouldAnnounce(event, current)) return CommentHandlingResult.FILTERED
        val name = ChatCommandParser.spokenUsername(event.displayName)
        val key = event.userId.trim().ifBlank { event.displayName.trim().lowercase() }
        if (key.isBlank()) return CommentHandlingResult.FILTERED
        val count = GiftAlertRules.repeatCount(event).toLong()
        val groupId = event.giftGroupId.trim()
        val giftName = event.giftName.trim().ifBlank { "regalo" }
        // Standalone gifts bypass the combo batch, so they are spoken immediately
        // without flushing or interrupting another user's active gift streak.
        if (groupId.isBlank()) {
            val speeches = GiftAlertRules.renderNamedBatchMessages(
                listOf(Triple(name, giftName, count)),
                overflowCount = 0L,
                settings = current
            )
            return if (speeches.isNotEmpty() && speechQueue.enqueuePriorityBatch(speeches)) {
                CommentHandlingResult.ACCEPTED
            } else {
                CommentHandlingResult.RETRY
            }
        }
        synchronized(alertLock) {
            if (closed) return CommentHandlingResult.RETRY
            pruneAnnouncedGiftGroupsLocked(System.currentTimeMillis())
            val batchKey = "$key|" + giftName.lowercase()
            val groupKey = "$batchKey|$groupId"
            val existing = pendingGifts[batchKey]
            val pendingGroupCount = existing?.groupCounts?.get(groupId)
            val announcedGroupCount = if (pendingGroupCount == null) {
                announcedGiftGroups[groupKey]?.count
            } else null
            var added = false
            var duplicateCumulativeUpdate = false

            if (existing != null) {
                when {
                    pendingGroupCount != null && count > pendingGroupCount -> {
                        // This combo is still in the current, not-yet-spoken batch:
                        // replace its cumulative total by adding only the difference.
                        existing.groupCounts[groupId] = count
                        existing.count = addGiftCounts(existing.count, count - pendingGroupCount)
                        added = true
                    }
                    pendingGroupCount != null -> duplicateCumulativeUpdate = true
                    announcedGroupCount != null && count > announcedGroupCount -> {
                        // A previous batch was already spoken. Announce the new
                        // cumulative combo total (e.g. 3 -> 7 means say 7, not 4).
                        if (existing.groupCounts.size < MAX_GIFT_GROUPS_PER_USER) {
                            existing.groupCounts[groupId] = count
                            existing.count = addGiftCounts(existing.count, count)
                            added = true
                        }
                    }
                    announcedGroupCount != null -> duplicateCumulativeUpdate = true
                    existing.groupCounts.size < MAX_GIFT_GROUPS_PER_USER -> {
                        existing.groupCounts[groupId] = count
                        existing.count = addGiftCounts(existing.count, count)
                        added = true
                    }
                }
            } else if (announcedGroupCount != null) {
                if (count > announcedGroupCount && pendingGifts.size < MAX_BATCH_USERS) {
                    val groupCounts = LinkedHashMap<String, Long>()
                    groupCounts[groupId] = count
                    pendingGifts[batchKey] = GiftBatchItem(name, giftName, count, groupCounts)
                    added = true
                } else {
                    duplicateCumulativeUpdate = count <= announcedGroupCount
                }
            } else if (pendingGifts.size < MAX_BATCH_USERS) {
                val groupCounts = LinkedHashMap<String, Long>()
                groupCounts[groupId] = count
                pendingGifts[batchKey] = GiftBatchItem(name, giftName, count, groupCounts)
                added = true
            } else {
                pendingGiftOverflowUsers++
                pendingGiftOverflowCount = if (Long.MAX_VALUE - pendingGiftOverflowCount < count) {
                    Long.MAX_VALUE
                } else pendingGiftOverflowCount + count
                added = true
            }

            if (!added) {
                return if (duplicateCumulativeUpdate) CommentHandlingResult.FILTERED
                else CommentHandlingResult.RETRY
            }
            // Combo gifts wait briefly so cumulative repeat updates can be counted together.
            scheduleGiftFlushLocked(giftBatchWindowMs.coerceAtLeast(0L))
        }
        return CommentHandlingResult.ACCEPTED
    }

    private fun addGiftCounts(current: Long, increment: Long): Long =
        if (Long.MAX_VALUE - current < increment) Long.MAX_VALUE else current + increment

    private fun pruneAnnouncedGiftGroupsLocked(nowMs: Long) {
        val iterator = announcedGiftGroups.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.announcedAtMs > ANNOUNCED_GIFT_GROUP_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private fun scheduleFollowFlushLocked(delayMs: Long) {
        followFlush?.cancel(false)
        followFlush = alertScheduler.schedule(
            { flushFollowBatch() }, delayMs, TimeUnit.MILLISECONDS
        )
    }

    private fun scheduleGiftFlushLocked(delayMs: Long) {
        // Fixed window from the first pending gift: later updates cannot postpone
        // the announcement indefinitely while a combo or a busy room continues.
        if (giftFlush != null) return
        giftFlush = alertScheduler.schedule(
            { flushGiftBatch() }, delayMs, TimeUnit.MILLISECONDS
        )
    }

    private fun flushFollowBatch() {
        synchronized(alertLock) {
            followFlush = null
            if (closed || pendingFollows.isEmpty()) return
            if (!settings.get().readFollows) {
                pendingFollows.clear()
                return
            }
            val total = pendingFollows.size
            val names = pendingFollows.values.take(MAX_NAMES_IN_ALERT)
            val speech = FollowAlertRules.renderBatch(names, total)
            if (speech != null && speechQueue.enqueue(speech, priority = true)) {
                pendingFollows.keys.forEach { announcedFollows.add(it) }
                while (announcedFollows.size > MAX_ANNOUNCED_FOLLOWERS) {
                    val iterator = announcedFollows.iterator()
                    if (iterator.hasNext()) { iterator.next(); iterator.remove() } else break
                }
                pendingFollows.clear()
            } else {
                scheduleFollowFlushLocked(alertRetryDelayMs.coerceAtLeast(100L))
            }
        }
    }

    private fun flushGiftBatch() {
        synchronized(alertLock) {
            giftFlush = null
            if (closed || pendingGifts.isEmpty() && pendingGiftOverflowUsers == 0) return
            if (!settings.get().readGifts) {
                pendingGifts.clear()
                pendingGiftOverflowUsers = 0
                pendingGiftOverflowCount = 0L
                return
            }

            // Send a bounded slice. Unsent users remain pending for the next slice,
            // so a large burst cannot be truncated or silently discarded.
            val selected = pendingGifts.entries.take(MAX_GIFT_ITEMS_PER_FLUSH)
            val isFinalSlice = selected.size == pendingGifts.size
            val items = selected.map { (_, item) ->
                Triple(item.displayName, item.giftName, item.count)
            }
            val overflow = if (isFinalSlice) pendingGiftOverflowCount else 0L
            val speeches = GiftAlertRules.renderNamedBatchMessages(items, overflow, settings.get())

            if (speeches.isNotEmpty() && speechQueue.enqueuePriorityBatch(speeches)) {
                val nowMs = System.currentTimeMillis()
                selected.forEach { (batchKey, item) ->
                    item.groupCounts.forEach { (groupId, count) ->
                        announcedGiftGroups["$batchKey|$groupId"] = AnnouncedGiftGroup(count, nowMs)
                    }
                    pendingGifts.remove(batchKey)
                }
                while (announcedGiftGroups.size > MAX_ANNOUNCED_GIFT_GROUPS) {
                    val iterator = announcedGiftGroups.entries.iterator()
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    } else break
                }
                if (pendingGifts.isEmpty()) {
                    pendingGiftOverflowUsers = 0
                    pendingGiftOverflowCount = 0L
                }
                if (pendingGifts.isNotEmpty() || pendingGiftOverflowUsers > 0) {
                    scheduleGiftFlushLocked(0L)
                }
            } else {
                scheduleGiftFlushLocked(alertRetryDelayMs.coerceAtLeast(100L))
            }
        }
    }

    override fun close() {
        synchronized(alertLock) {
            if (closed) return
            closed = true
            followFlush?.cancel(false)
            giftFlush?.cancel(false)
            followFlush = null
            giftFlush = null
            pendingFollows.clear()
            announcedFollows.clear()
            pendingGifts.clear()
            announcedGiftGroups.clear()
            pendingGiftOverflowUsers = 0
            pendingGiftOverflowCount = 0L
        }
        alertScheduler.shutdownNow()
    }

    fun stats(): LivePipelineStats {
        val latency = speechQueue.commentQueueLatencyMs()
        return LivePipelineStats(
            commentsReceived = commentsReceived.get(),
            commentsFiltered = commentsFiltered.get(),
            commentsQueued = commentsQueued.get(),
            eventsReceived = eventsReceived.get(),
            eventsQueued = eventsQueued.get(),
            speechQueueSize = speechQueue.queuedCount(),
            commentQueueWaitLastMs = latency.first,
            commentQueueWaitMaxMs = latency.second,
            commentsStarted = latency.third
        )
    }
}


/**
 * Tracks the current voice turn in the LIVE chat. The same user keeps the floor
 * until another accepted commenter speaks; returning after an interruption is
 * treated as a new turn and their name is announced again.
 */
class CommentSpeakerTracker {
    private var lastSpeakerKey: String? = null

    private fun keyFor(comment: LiveComment): String =
        comment.userId.trim().takeIf { it.isNotBlank() }
            ?: comment.displayName.trim().lowercase()

    /** Checks the current speaker without consuming the turn before queue acceptance. */
    @Synchronized
    fun shouldAnnounce(comment: LiveComment): Boolean {
        val key = keyFor(comment)
        return key.isNotBlank() && key != lastSpeakerKey
    }

    /** Commits the speaker turn only after the comment was accepted by the speech queue. */
    @Synchronized
    fun markQueued(comment: LiveComment) {
        keyFor(comment).takeIf { it.isNotBlank() }?.let { lastSpeakerKey = it }
    }

    /** Backwards-compatible helper used by existing callers and unit tests. */
    @Synchronized
    fun isNewSpeaker(comment: LiveComment): Boolean {
        val changed = shouldAnnounce(comment)
        if (changed) markQueued(comment)
        return changed
    }
}
