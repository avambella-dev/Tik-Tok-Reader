package com.myclivebot.core

import java.util.LinkedHashMap
import java.util.Locale

data class LiveRankEntry(
    val userId: String,
    val displayName: String,
    val total: Long
)

data class LiveSessionStatsSnapshot(
    val topDonors: List<LiveRankEntry>,
    val topLikes: List<LiveRankEntry>,
    val totalLikes: Long,
    val commentsReceived: Long = 0L,
    val newFollowers: Long = 0L,
    val shares: Long = 0L,
    val totalDiamonds: Long = 0L,
    val recentFollowers: List<String> = emptyList()
)

/**
 * Session-only LIVE counters. This tracker is deliberately independent from
 * CommentPipeline and SpeechQueueWorker so rankings never add work to TTS.
 */
class LiveSessionStats {
    private data class UserTotal(var name: String, var total: Long)
    private data class GiftCombo(var repeatCount: Long, val diamondValue: Long)

    private val donors = LinkedHashMap<String, UserTotal>()
    private val likes = LinkedHashMap<String, UserTotal>()
    private val giftCombos = LinkedHashMap<String, GiftCombo>()
    private var totalLikes = 0L
    private var commentsReceived = 0L
    private var shares = 0L
    private var totalDiamonds = 0L
    private var newFollowers = 0L
    private val followerIds = LinkedHashMap<String, String>()
    private val recentFollowers = ArrayList<String>()

    companion object {
        private const val MAX_TRACKED_GIFT_COMBOS = 20_000
    }

    @Synchronized
    fun reset() {
        donors.clear()
        likes.clear()
        giftCombos.clear()
        totalLikes = 0L
        commentsReceived = 0L
        shares = 0L
        totalDiamonds = 0L
        newFollowers = 0L
        followerIds.clear()
        recentFollowers.clear()
    }

    @Synchronized
    fun recordComment() {
        commentsReceived = safeAdd(commentsReceived, 1L)
    }

    @Synchronized
    fun record(event: LiveEvent) {
        val displayName = event.displayName.trim().ifBlank { "Usuario" }
        val key = event.userId.trim().ifBlank { displayName.lowercase(Locale.ROOT) }
            .lowercase(Locale.ROOT)
        if (key.isBlank()) return

        when (event.type) {
            LiveEventType.FOLLOW -> {
                if (!followerIds.containsKey(key)) {
                    followerIds[key] = displayName
                    newFollowers = safeAdd(newFollowers, 1L)
                    recentFollowers.add(0, displayName)
                    while (recentFollowers.size > 10) recentFollowers.removeAt(recentFollowers.lastIndex)
                    while (followerIds.size > 20_000) {
                        val iterator = followerIds.keys.iterator()
                        if (iterator.hasNext()) { iterator.next(); iterator.remove() } else break
                    }
                }
            }
            LiveEventType.SHARE -> shares = safeAdd(shares, 1L)
            LiveEventType.GIFT -> {
                val unitDiamonds = event.giftDiamondValue.coerceAtLeast(0L)
                if (unitDiamonds <= 0L) return
                val repeatCount = GiftAlertRules.repeatCount(event).toLong().coerceAtLeast(1L)
                val groupId = event.giftGroupId.trim()
                val increment = if (groupId.isBlank()) {
                    safeMultiply(unitDiamonds, repeatCount)
                } else {
                    val comboKey = "$key|${event.giftName.lowercase(Locale.ROOT)}|$groupId"
                    val previous = giftCombos[comboKey]
                    if (previous == null) {
                        giftCombos[comboKey] = GiftCombo(repeatCount, unitDiamonds)
                        while (giftCombos.size > MAX_TRACKED_GIFT_COMBOS) {
                            val iterator = giftCombos.keys.iterator()
                            if (iterator.hasNext()) {
                                iterator.next()
                                iterator.remove()
                            } else break
                        }
                        safeMultiply(unitDiamonds, repeatCount)
                    } else if (repeatCount > previous.repeatCount) {
                        val delta = repeatCount - previous.repeatCount
                        giftCombos[comboKey] = GiftCombo(repeatCount, previous.diamondValue)
                        safeMultiply(previous.diamondValue, delta)
                    } else {
                        0L
                    }
                }
                if (increment > 0L) {
                    addTo(donors, key, displayName, increment)
                    totalDiamonds = safeAdd(totalDiamonds, increment)
                }
            }
            LiveEventType.LIKE -> {
                val increment = event.likeCount.coerceAtLeast(0L)
                if (increment > 0L) {
                    addTo(likes, key, displayName, increment)
                    totalLikes = safeAdd(totalLikes, increment)
                }
            }
            else -> Unit
        }
    }

    @Synchronized
    fun snapshot(): LiveSessionStatsSnapshot {
        fun ranked(source: Map<String, UserTotal>) = source.entries
            .map { (key, value) -> LiveRankEntry(key, value.name, value.total) }
            .sortedWith(compareByDescending<LiveRankEntry> { it.total }.thenBy { it.displayName.lowercase(Locale.ROOT) })
            .take(10)
        return LiveSessionStatsSnapshot(
            topDonors = ranked(donors),
            topLikes = ranked(likes),
            totalLikes = totalLikes,
            commentsReceived = commentsReceived,
            newFollowers = newFollowers,
            shares = shares,
            totalDiamonds = totalDiamonds,
            recentFollowers = recentFollowers.toList()
        )
    }

    private fun addTo(
        target: MutableMap<String, UserTotal>,
        key: String,
        displayName: String,
        increment: Long
    ) {
        val current = target[key]
        if (current == null) target[key] = UserTotal(displayName, increment)
        else {
            current.name = displayName
            current.total = safeAdd(current.total, increment)
        }
    }

    private fun safeMultiply(left: Long, right: Long): Long =
        if (right != 0L && left > Long.MAX_VALUE / right) Long.MAX_VALUE else left * right

    private fun safeAdd(left: Long, right: Long): Long =
        if (Long.MAX_VALUE - left < right) Long.MAX_VALUE else left + right
}
