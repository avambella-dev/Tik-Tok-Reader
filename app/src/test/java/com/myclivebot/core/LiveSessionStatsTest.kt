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

    @Test fun donorAndLikeRankingsAreLimitedToTheTopTen() {
        val stats = LiveSessionStats()
        (1..12).forEach { number ->
            stats.record(
                LiveEvent(
                    LiveEventType.GIFT, "Donor$number", "x$number",
                    userId = "donor-$number", giftDiamondValue = 1L
                )
            )
            stats.record(
                LiveEvent(
                    LiveEventType.LIKE, "Liker$number",
                    userId = "liker-$number", likeCount = number.toLong()
                )
            )
        }

        val snapshot = stats.snapshot()
        assertEquals(10, snapshot.topDonors.size)
        assertEquals("Donor12", snapshot.topDonors.first().displayName)
        assertEquals("Donor3", snapshot.topDonors.last().displayName)
        assertEquals(10, snapshot.topLikes.size)
        assertEquals("Liker12", snapshot.topLikes.first().displayName)
        assertEquals("Liker3", snapshot.topLikes.last().displayName)
    }

    @Test fun tracksCommentsNewFollowersSharesAndRecentFollowerNames() {
        val stats = LiveSessionStats()
        stats.recordComment()
        stats.recordComment()
        stats.record(LiveEvent(LiveEventType.FOLLOW, "Ana", userId = "ana"))
        stats.record(LiveEvent(LiveEventType.FOLLOW, "Ana", userId = "ana"))
        stats.record(LiveEvent(LiveEventType.FOLLOW, "Luis", userId = "luis"))
        stats.record(LiveEvent(LiveEventType.SHARE, "Ana", userId = "ana"))
        stats.record(LiveEvent(LiveEventType.SHARE, "Luis", userId = "luis"))

        val snapshot = stats.snapshot()
        assertEquals(2L, snapshot.commentsReceived)
        assertEquals(2L, snapshot.newFollowers)
        assertEquals(2L, snapshot.shares)
        assertEquals(listOf("Luis", "Ana"), snapshot.recentFollowers)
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
