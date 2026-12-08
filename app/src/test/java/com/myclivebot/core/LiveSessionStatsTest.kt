package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveSessionStatsTest {
    @Test fun donorRankingAddsDiamondValueAndOnlyComboIncrements() {
        val stats = LiveSessionStats()
        stats.record(
            LiveEvent(
                LiveEventType.GIFT, "Ana", "x2", userId = "ana",
                giftGroupId = "combo-1", giftName = "Rose", giftDiamondValue = 1L
            )
        )
        stats.record(
            LiveEvent(
                LiveEventType.GIFT, "Ana", "x5", userId = "ana",
                giftGroupId = "combo-1", giftName = "Rose", giftDiamondValue = 1L
            )
        )
        stats.record(
            LiveEvent(
                LiveEventType.GIFT, "Luis", "x2", userId = "luis",
                giftName = "Galaxy", giftDiamondValue = 30L
            )
        )

        val ranking = stats.snapshot().topDonors
        assertEquals(listOf("Luis", "Ana"), ranking.map { it.displayName })
        assertEquals(listOf(60L, 5L), ranking.map { it.total })
    }

    @Test fun likesAddTheEventIncrementAndTrackTheGlobalTotal() {
        val stats = LiveSessionStats()
        stats.record(LiveEvent(LiveEventType.LIKE, "Ana", userId = "ana", likeCount = 12L))
        stats.record(LiveEvent(LiveEventType.LIKE, "Ana", userId = "ana", likeCount = 8L))
        stats.record(LiveEvent(LiveEventType.LIKE, "Luis", userId = "luis", likeCount = 5L))

        val snapshot = stats.snapshot()
        assertEquals(25L, snapshot.totalLikes)
        assertEquals(listOf(20L, 5L), snapshot.topLikes.map { it.total })
    }

    @Test fun resetStartsACompletelyNewLiveSession() {
        val stats = LiveSessionStats()
        stats.record(LiveEvent(LiveEventType.GIFT, "Ana", "x3", userId = "ana", giftDiamondValue = 2L))
        stats.record(LiveEvent(LiveEventType.LIKE, "Ana", userId = "ana", likeCount = 40L))

        stats.reset()

        val snapshot = stats.snapshot()
        assertEquals(emptyList<LiveRankEntry>(), snapshot.topDonors)
        assertEquals(emptyList<LiveRankEntry>(), snapshot.topLikes)
        assertEquals(0L, snapshot.totalLikes)
    }
}
