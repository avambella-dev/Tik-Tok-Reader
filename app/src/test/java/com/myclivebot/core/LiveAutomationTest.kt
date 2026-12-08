package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveAutomationTest {
    @Test fun parsesOnlyValidCommandLinesAndNormalizesNames() {
        val commands = ChatCommandParser.parseConfig(
            """
            !Discord=Entra a mi comunidad
            !youtube=Videos nuevos en mi canal
            !bad command=Esto no debe cargarse
            texto sin separador
            !empty=
            """.trimIndent()
        )

        assertEquals(2, commands.size)
        assertEquals("Entra a mi comunidad", commands["!discord"])
        assertFalse(commands.containsKey("!bad command"))
    }

    @Test fun parsesMultipleCommandsTransferredAsSeparateIntentLines() {
        val transferred = listOf(
            "!redes=Mis redes están en mi perfil",
            "!discord=Únete a mi comunidad de Discord",
            "!youtube=Encuentra mis videos en YouTube"
        ).joinToString("\n")
        val commands = ChatCommandParser.parseConfig(transferred)

        assertEquals(3, commands.size)
        assertEquals("Mis redes están en mi perfil", ChatCommandParser.responseFor("!redes", "Ana", commands, isModerator = true))
        assertEquals("Únete a mi comunidad de Discord", ChatCommandParser.responseFor("!discord", "Ana", commands, isModerator = true))
        assertEquals("Encuentra mis videos en YouTube", ChatCommandParser.responseFor("!youtube", "Ana", commands, isModerator = true))
    }

    @Test fun commandMatchesFirstTokenAndExpandsSafeUsername() {
        val commands = ChatCommandParser.parseConfig("!discord=Únete al Discord, {user}.")
        val response = ChatCommandParser.responseFor("!DISCORD ahora", "🔥Ana_99 Pérez✨", commands, isModerator = true)

        assertEquals("Únete al Discord, Ana_99 Pérez.", response)
        assertNull(ChatCommandParser.responseFor("!discordextra", "Ana", commands, isModerator = true))
    }


    @Test fun customCommandsAreIgnoredForNonModerators() {
        val commands = ChatCommandParser.parseConfig("!redes=Mis redes\n!discord=Mi Discord")
        assertNull(ChatCommandParser.responseFor("!redes", "Viewer", commands, isModerator = false))
        assertNull(ChatCommandParser.responseFor("!discord", "Viewer", commands, isModerator = false))
        assertEquals("Mi Discord", ChatCommandParser.responseFor("!discord", "Mod", commands, isModerator = true))
    }


    @Test fun speakerIsAnnouncedOnceUntilAnotherUserTakesTheFloor() {
        val tracker = CommentSpeakerTracker()
        val ana = LiveComment("user-1", "Ana", "hola")
        val luis = LiveComment("user-2", "Luis", "buenas")

        assertTrue(tracker.isNewSpeaker(ana))
        assertFalse(tracker.isNewSpeaker(ana.copy(text = "¿cómo están?")))
        assertTrue(tracker.isNewSpeaker(luis))
        assertTrue(tracker.isNewSpeaker(ana.copy(text = "volví")))
        assertFalse(tracker.isNewSpeaker(ana.copy(text = "otra vez")))
    }

    @Test fun speakerTrackerFallsBackToDisplayNameWhenUserIdIsMissing() {
        val tracker = CommentSpeakerTracker()
        val first = LiveComment("", "Ana", "hola")
        assertTrue(tracker.isNewSpeaker(first))
        assertFalse(tracker.isNewSpeaker(first.copy(text = "otra frase")))
    }

    @Test fun replyCommentAnnouncesTargetWithoutRepeatingTheAtMention() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings(readUsername = true))

        try {
            pipeline.onComment(
                LiveComment(
                    userId = "ana-id",
                    displayName = "Ana",
                    text = "@Karla gracias por el dato",
                    replyToDisplayName = "Karla",
                    profileUsername = "ana_handle",
                    replyToProfileUsername = "karla_handle"
                )
            )
            // The option is off by default, so existing display-name speech is preserved.
            assertEquals(listOf("Ana le respondió a Karla: gracias por el dato"), spoken)
        } finally {
            queue.close()
            scope.cancel()
        }
    }

    @Test fun welcomeRunsOnlyOncePerUserInOneSession() {
        val tracker = WelcomeMessageTracker()
        val settings = ReaderSettings(
            welcomeEnabled = true,
            welcomeTemplate = "¡Qué gusto verte, {user}!"
        )
        val first = LiveComment("42", "Ana_01", "hola")
        val another = LiveComment("43", "Luis", "buenas")

        assertEquals("¡Qué gusto verte, Ana_01!", tracker.messageFor(first, settings))
        assertNull(tracker.messageFor(first.copy(text = "otra vez"), settings))
        assertEquals("¡Qué gusto verte, Luis!", tracker.messageFor(another, settings))
    }

    @Test fun disabledWelcomeDoesNotTrackOrEmit() {
        val tracker = WelcomeMessageTracker()
        val comment = LiveComment("42", "Ana", "hola")

        assertNull(tracker.messageFor(comment, ReaderSettings(welcomeEnabled = false)))
        assertEquals(
            "¡Bienvenido Ana!",
            tracker.messageFor(comment, ReaderSettings(welcomeEnabled = true, welcomeTemplate = "¡Bienvenido {user}!"))
        )
    }

    @Test fun giftThresholdAndTemplateUseOnlyAvailableRepeatCount() {
        val settings = ReaderSettings(
            giftMinimumRepeatCount = 5,
            giftAlertTemplate = "Gracias {user} por los {count} regalos"
        )
        val belowThreshold = LiveEvent(LiveEventType.GIFT, "Mia", "x4")
        val atThreshold = LiveEvent(LiveEventType.GIFT, "Mia_22", "x5")

        assertFalse(GiftAlertRules.shouldAnnounce(belowThreshold, settings))
        assertTrue(GiftAlertRules.shouldAnnounce(atThreshold, settings))
        assertEquals("Gracias Mia_22 por los 5 regalos", GiftAlertRules.render(atThreshold, settings))
    }

    @Test fun namedGiftAnnouncementsIncludeGiftUserAndPluralizedCount() {
        assertEquals(
            "Ana te ha enviado 4 Rositas. Luis te ha enviado una Galaxia.",
            GiftAlertRules.renderNamedBatch(
                listOf(
                    Triple("Ana", "Rosa", 4L),
                    Triple("Luis", "Galaxia", 1L)
                ),
                overflowCount = 0L,
                settings = ReaderSettings(readGifts = true)
            )
        )
    }

    @Test fun namedGiftBatchKeepsLaterSendersInsteadOfTruncatingTheSpeech() {
        val lastSender = "UsuarioFinal" + "A".repeat(80)
        val speech = GiftAlertRules.renderNamedBatch(
            listOf(
                Triple("Ana" + "B".repeat(80), "Galaxia", 1L),
                Triple("Luis" + "C".repeat(80), "Rosita", 6L),
                Triple(lastSender, "Quiéreme", 1L)
            ),
            overflowCount = 0L,
            settings = ReaderSettings(readGifts = true)
        )
        assertTrue(speech!!.contains("$lastSender te ha enviado un Quiéreme."))
    }

    @Test fun singleRoseUsesDiminutiveAndRepeatedRosesKeepTheSenderName() {
        assertEquals(
            "Erika te ha enviado una Rosita.",
            GiftAlertRules.render(
                LiveEvent(LiveEventType.GIFT, "Erika", "x1", giftName = "Rose"),
                ReaderSettings(readGifts = true)
            )
        )
        assertEquals(
            "Erika te ha enviado 6 Rositas.",
            GiftAlertRules.render(
                LiveEvent(LiveEventType.GIFT, "Erika", "x6", giftName = "Rosa"),
                ReaderSettings(readGifts = true)
            )
        )
    }

    @Test fun commonGiftNamesAreNormalizedForSpanishSpeech() {
        assertEquals(
            "Erika te ha enviado un Quiéreme.",
            GiftAlertRules.render(
                LiveEvent(LiveEventType.GIFT, "Erika", "x1", giftName = "Quiereme"),
                ReaderSettings(readGifts = true)
            )
        )
        assertEquals(
            "Luis te ha enviado 2 Galaxias.",
            GiftAlertRules.render(
                LiveEvent(LiveEventType.GIFT, "Luis", "x2", giftName = "Galaxy"),
                ReaderSettings(readGifts = true)
            )
        )
    }

    @Test fun giftTemplateCanUseGiftNamePlaceholder() {
        assertEquals(
            "Ana envió 4 Rositas",
            GiftAlertRules.render(
                LiveEvent(LiveEventType.GIFT, "Ana", "x4", giftName = "Rosa"),
                ReaderSettings(
                    readGifts = true,
                    giftAlertTemplate = "{user} envió {count} {gift}"
                )
            )
        )
    }

    @Test fun usernamesWithSymbolsUseGenericSpokenName() {
        assertEquals("Ana Pérez", ChatCommandParser.spokenUsername("Ana Pérez"))
        assertEquals("Ana_99", ChatCommandParser.spokenUsername("🔥Ana_99✨"))
        assertEquals("usuario", ChatCommandParser.spokenUsername("♡🔥✨"))
        assertEquals(
            "Ana_99 dice: hola",
            CommentFilter().toSpeech(
                LiveComment("id-1", "🔥Ana_99✨", "hola"),
                ReaderSettings(readUsername = true)
            )
        )
    }

    @Test fun followAndGiftAlertsAreDebouncedAndUseSafeNames() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val spokenLatch = CountDownLatch(2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                spokenLatch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(),
            followBatchWindowMs = 150L,
            giftBatchWindowMs = 150L
        )

        try {
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "🔥Ana_99✨", userId = "follow-1")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.GIFT, "♡", userId = "gift-1")))
            // Standalone gifts are announced immediately; follow alerts keep their quiet window.
            assertTrue(spoken.contains("usuario te ha enviado un regalo."))
            assertFalse(spoken.contains("Gracias por seguirme, Ana_99"))
            assertTrue(spokenLatch.await(2, TimeUnit.SECONDS))
            assertTrue(spoken.contains("Gracias por seguirme, Ana_99"))
            assertTrue(spoken.contains("usuario te ha enviado un regalo."))
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun followEventsAreGroupedDeduplicatedAndLimitedToThreeNames() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readFollows = true),
            // Leave enough time for all events to arrive even on a busy CI runner.
            followBatchWindowMs = 1_000L
        )
        try {
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Ana", userId = "f1")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Luis", userId = "f2")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Mia", userId = "f3")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Noah", userId = "f4")))
            assertFalse(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Ana repetida", userId = "f1")))
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            assertEquals(
                "Gracias por seguirme, Ana, Luis, Mia, y otra persona",
                spoken.single()
            )
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun giftEventsFromSeveralUsersAreGroupedWithAggregatedRepeatCounts() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readGifts = true),
            giftBatchWindowMs = 150L
        )
        try {
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.GIFT, "Ana", "x2", userId = "g1", giftGroupId = "combo-rosa", giftName = "Rosa")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.GIFT, "Ana", "x3", userId = "g1", giftGroupId = "combo-rosa", giftName = "Rosa")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.GIFT, "Ana", "x1", userId = "g1", giftGroupId = "combo-galaxia-ana", giftName = "Galaxia")))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.GIFT, "Luis", "x1", userId = "g2", giftGroupId = "combo-galaxia-luis", giftName = "Galaxia")))
            assertTrue(spoken.isEmpty())
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    "Ana te ha enviado 3 Rositas.",
                    "Ana te ha enviado una Galaxia.",
                    "Luis te ha enviado una Galaxia."
                ),
                spoken.toList()
            )
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun standaloneSingleGiftIsAnnouncedImmediatelyWithoutWaitingForComboWindow() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readGifts = true),
            giftBatchWindowMs = 60_000L
        )
        try {
            // An active combo stays pending while a separate one-off gift is announced.
            assertTrue(pipeline.onEvent(
                LiveEvent(LiveEventType.GIFT, "Ana", "x2", userId = "combo-user", giftGroupId = "combo-pending", giftName = "Rose")
            ))
            assertTrue(pipeline.onEvent(
                LiveEvent(LiveEventType.GIFT, "Erika", "x1", userId = "single-gift", giftName = "Rose")
            ))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("Erika te ha enviado una Rosita."), spoken.toList())
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun cumulativeGiftComboUpdatesAreNotDoubleCounted() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readGifts = true),
            giftBatchWindowMs = 40L
        )
        try {
            assertTrue(pipeline.onEvent(
                LiveEvent(LiveEventType.GIFT, "Ana", "x1", userId = "g1", giftGroupId = "combo-1")
            ))
            assertTrue(pipeline.onEvent(
                LiveEvent(LiveEventType.GIFT, "Ana", "x2", userId = "g1", giftGroupId = "combo-1")
            ))
            assertTrue(pipeline.onEvent(
                LiveEvent(LiveEventType.GIFT, "Ana", "x3", userId = "g1", giftGroupId = "combo-1")
            ))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals("Ana te ha enviado 3 regalos.", spoken.single())
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun completedGiftComboUpdatesAreDeduplicatedAndOnlyAnnounceNewIncrement() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readGifts = true),
            giftBatchWindowMs = 40L
        )
        val fiveRoses = LiveEvent(
            LiveEventType.GIFT, "Ana", "x5", userId = "gift-ana",
            giftGroupId = "combo-five-roses", giftName = "Rosa"
        )
        try {
            assertTrue(pipeline.onEvent(fiveRoses))
            val firstDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (spoken.isEmpty() && System.nanoTime() < firstDeadline) Thread.sleep(5)
            assertEquals(listOf("Ana te ha enviado 5 Rositas."), spoken.toList())

            // A late repeat of the completed combo must not announce the same five again.
            assertFalse(pipeline.onEvent(fiveRoses.copy(receivedAt = fiveRoses.receivedAt + 1)))
            // A later cumulative combo update announces the new total, not just the difference.
            assertTrue(pipeline.onEvent(fiveRoses.copy(detail = "x6", receivedAt = fiveRoses.receivedAt + 2)))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(
                listOf("Ana te ha enviado 5 Rositas.", "Ana te ha enviado 6 Rositas."),
                spoken.toList()
            )
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun groupedGiftTemplateRetainsUserAndCountPlaceholders() {
        assertEquals(
            "Gracias Ana (x2), Luis por los 3 regalos",
            GiftAlertRules.renderBatch(
                listOf("Ana" to 2L, "Luis" to 1L),
                totalCount = 3L,
                additionalUsers = 0,
                settings = ReaderSettings(giftAlertTemplate = "Gracias {user} por los {count} regalos")
            )
        )
    }


    @Test fun giftAlertsRespectExistingMasterSwitchAndIgnoreNonGiftEvents() {
        val gift = LiveEvent(LiveEventType.GIFT, "Mia", "x10")
        val follow = LiveEvent(LiveEventType.FOLLOW, "Mia")

        assertFalse(GiftAlertRules.shouldAnnounce(gift, ReaderSettings(readGifts = false)))
        assertFalse(GiftAlertRules.shouldAnnounce(follow, ReaderSettings()))
        assertNull(GiftAlertRules.render(follow, ReaderSettings()))
    }
    @Test fun shareAlertsStopAfterTwoPerUserAndRespectFollowerFilter() {
        val tracker = ShareAlertTracker()
        val followerOnly = ReaderSettings(readShares = true, shareFollowerOnly = true)
        val share = LiveEvent(LiveEventType.SHARE, "Ana", userId = "user-1", isFollower = false)
        assertNull(tracker.render(share, followerOnly))

        val followerShare = share.copy(isFollower = true)
        val firstAnnouncement = tracker.render(followerShare, followerOnly)
        assertEquals("@Ana ha compartido el live", firstAnnouncement)
        tracker.confirmQueued(followerShare)
        val secondAnnouncement = followerShare.copy(receivedAt = followerShare.receivedAt + 1)
        assertEquals("@Ana ha compartido el live", tracker.render(secondAnnouncement, followerOnly))
        tracker.confirmQueued(secondAnnouncement)
        assertNull(tracker.render(secondAnnouncement.copy(receivedAt = secondAnnouncement.receivedAt + 1), followerOnly))
        assertNull(tracker.render(followerShare, ReaderSettings(readShares = false)))
    }

    @Test fun shareAlertRetriesWhenPrioritySpeechQueueWasFull() {
        val spoken = mutableListOf<String>()
        val releaseFirstSpeech = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                if (text == "bloqueo") releaseFirstSpeech.await()
                spoken += text
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4, priorityCapacity = 1)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings(readShares = true))
        val share = LiveEvent(
            LiveEventType.SHARE, "Ana", receivedAt = 30_000L, userId = "user-1"
        )

        try {
            assertTrue(queue.enqueue("bloqueo", priority = true))
            assertTrue(queue.enqueue("ocupado", priority = true))
            assertFalse(pipeline.onEvent(share))

            releaseFirstSpeech.complete(Unit)
            assertTrue(pipeline.onEvent(share.copy(receivedAt = 30_001L)))
            assertTrue(spoken.contains("@Ana ha compartido el live"))
        } finally {
            releaseFirstSpeech.complete(Unit)
            queue.close()
            scope.cancel()
        }
    }

    @Test fun rejectedShareAlertDoesNotConsumePerUserAnnouncementLimit() {
        val tracker = ShareAlertTracker()
        val settings = ReaderSettings(readShares = true)
        val first = LiveEvent(
            LiveEventType.SHARE, "Ana", receivedAt = 20_000L, userId = "user-1"
        )

        assertEquals("@Ana ha compartido el live", tracker.render(first, settings))
        tracker.rollbackIfNotQueued(first)

        val retry = first.copy(receivedAt = 20_001L)
        assertEquals("@Ana ha compartido el live", tracker.render(retry, settings))
        tracker.confirmQueued(retry)

        val second = retry.copy(receivedAt = 20_002L)
        assertEquals("@Ana ha compartido el live", tracker.render(second, settings))
        tracker.confirmQueued(second)
        assertNull(tracker.render(second.copy(receivedAt = 20_003L), settings))
    }

    @Test fun likeAlertsAccumulatePerUserAndRepeatOnlyAfterTenMinutes() {
        val tracker = LikeAlertTracker()
        val settings = ReaderSettings(readLikes = true)
        val start = 1_000_000L
        fun likes(count: Long, at: Long) = LiveEvent(
            LiveEventType.LIKE, "Astrid", count.toString(),
            receivedAt = at, userId = "user-1"
        )

        assertNull(tracker.render(likes(999, start), settings))
        val firstMilestone = likes(1, start + 1)
        assertEquals(
            "Gracias por dar me gusta @Astrid, tu apoyo es importante",
            tracker.render(firstMilestone, settings)
        )
        tracker.confirmQueued(firstMilestone)
        // The cooldown starts only after the queue accepts the first thank-you.
        assertNull(tracker.render(likes(50, start + 1 + LikeAlertTracker.COOLDOWN_MS - 1), settings))
        val nextMilestone = likes(1, start + 1 + LikeAlertTracker.COOLDOWN_MS)
        assertEquals(
            "Gracias por dar me gusta @Astrid, tu apoyo es importante",
            tracker.render(nextMilestone, settings)
        )
        tracker.confirmQueued(nextMilestone)
    }

    @Test fun joinAlertsRespectFollowerOnlySettingAndUseSharedQueue() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue,
            ReaderSettings(readJoins = true, joinFollowerOnly = true)
        )
        try {
            assertFalse(pipeline.onEvent(LiveEvent(LiveEventType.JOIN, "Luis", userId = "2", isFollower = false)))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.JOIN, "Ana", userId = "1", isFollower = true)))
            assertEquals(listOf("@Ana se ha unido al live"), spoken)
        } finally {
            queue.close()
            scope.cancel()
        }
    }


    @Test fun rejectedLikeAlertDoesNotConsumeTheTenMinuteCooldown() {
        val tracker = LikeAlertTracker()
        val settings = ReaderSettings(readLikes = true)
        val event = LiveEvent(LiveEventType.LIKE, "Astrid", "1000", receivedAt = 10_000L, userId = "user-1")

        assertEquals(
            "Gracias por dar me gusta @Astrid, tu apoyo es importante",
            tracker.render(event, settings)
        )
        tracker.rollbackIfNotQueued(event)
        val retry = event.copy(receivedAt = 10_001L)
        assertEquals(
            "Gracias por dar me gusta @Astrid, tu apoyo es importante",
            tracker.render(retry, settings)
        )
        tracker.confirmQueued(retry)
    }

    @Test fun likeThanksWorkInFollowerOnlyAndEveryoneChatModes() {
        listOf(false, true).forEach { followerOnly ->
            val spoken = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val engine = object : SpeechEngine {
                override suspend fun initialize() = Unit
                override suspend fun speak(text: String) { spoken += text }
                override suspend fun stop() = Unit
            }
            val queue = SpeechQueueWorker(engine, scope, capacity = 4)
            val pipeline = CommentPipeline(
                CommentFilter(), queue,
                ReaderSettings(readLikes = true, followerOnlyChat = followerOnly)
            )
            try {
                assertTrue(pipeline.onEvent(
                    LiveEvent(LiveEventType.LIKE, "🔥Ana_99✨", "1000", userId = "user-1", isFollower = null)
                ))
                assertEquals(
                    listOf("Gracias por dar me gusta @Ana_99, tu apoyo es importante"),
                    spoken
                )
            } finally {
                queue.close()
                scope.cancel()
            }
        }
    }
    @Test fun welcomeUsesProfileUsernameWhenTheSettingIsEnabled() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val settings = ReaderSettings(
            readUsername = false,
            welcomeEnabled = true,
            welcomeTemplate = "¡Bienvenido {user}!",
            useProfileUsername = true
        )
        val pipeline = CommentPipeline(CommentFilter(), queue, settings)
        try {
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("welcome-1", "Karina", "hola", profileUsername = "karina_fu82"))
            )
            assertEquals(listOf("¡Bienvenido karina_fu82!", "hola"), spoken)
        } finally {
            queue.close()
            scope.cancel()
        }
    }

    @Test fun customCommandUserPlaceholderUsesSelectedProfileUsername() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue,
            ReaderSettings(
                readUsername = false,
                customCommandsEnabled = true,
                customCommands = mapOf("!hola" to "Hola {user}"),
                useProfileUsername = true
            )
        )
        try {
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("command-1", "Karina", "!hola", isModerator = true, profileUsername = "karina_fu82"))
            )
            assertEquals(listOf("Hola karina_fu82"), spoken)
        } finally {
            queue.close()
            scope.cancel()
        }
    }

    @Test fun replyUsesSelectedProfileUsernamesForBothParticipants() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue,
            ReaderSettings(readUsername = true, useProfileUsername = true)
        )
        try {
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(
                    LiveComment(
                        userId = "reply-author",
                        displayName = "Karina",
                        text = "@luis_01 gracias por el dato",
                        profileUsername = "karina_fu82",
                        replyToDisplayName = "Luis",
                        replyToProfileUsername = "luis_01"
                    )
                )
            )
            assertEquals(
                listOf("karina_fu82 le respondió a luis_01: gracias por el dato"),
                spoken
            )
        } finally {
            queue.close()
            scope.cancel()
        }
    }

    @Test fun profileUsernameSelectionAndDisplayNameFallbackAreConsistent() {
        val filter = CommentFilter()
        val withHandle = LiveComment("fallback-1", "Karina", "hola", profileUsername = "karina_fu82")
        assertEquals("karina_fu82", filter.usernameForSpeech(withHandle, ReaderSettings(useProfileUsername = true)))
        assertEquals("Karina", filter.usernameForSpeech(withHandle, ReaderSettings(useProfileUsername = false)))

        val withoutHandle = withHandle.copy(profileUsername = "")
        assertEquals("Karina", filter.usernameForSpeech(withoutHandle, ReaderSettings(useProfileUsername = true)))
    }

    @Test fun speakerTurnIsCommittedOnlyAfterQueueAcceptance() {
        val tracker = CommentSpeakerTracker()
        val ana = LiveComment("user-1", "Ana", "hola")

        assertTrue(tracker.shouldAnnounce(ana))
        // A rejected comment must not consume the speaker turn.
        assertTrue(tracker.shouldAnnounce(ana.copy(text = "segundo mensaje")))
        tracker.markQueued(ana.copy(text = "segundo mensaje"))
        assertFalse(tracker.shouldAnnounce(ana.copy(text = "tercer mensaje")))
    }

    @Test fun followerIsDeduplicatedAcrossSeparateAnnouncementBatches() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                latch.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readFollows = true),
            followBatchWindowMs = 40L
        )
        try {
            val ana = LiveEvent(LiveEventType.FOLLOW, "Ana", userId = "follow-ana")
            assertTrue(pipeline.onEvent(ana))
            // Wait for the first batch to be accepted and spoken.
            val firstDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (spoken.isEmpty() && System.nanoTime() < firstDeadline) Thread.sleep(5)
            assertEquals(listOf("Gracias por seguirme, Ana"), spoken.toList())

            assertFalse(pipeline.onEvent(ana.copy(receivedAt = ana.receivedAt + 1)))
            assertTrue(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Luis", userId = "follow-luis")))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(
                listOf("Gracias por seguirme, Ana", "Gracias por seguirme, Luis"),
                spoken.toList()
            )
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun giftComboOverflowDoesNotCountUntrackedCumulativeUpdatesTwice() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) = Unit
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4)
        val pipeline = CommentPipeline(
            CommentFilter(), queue, ReaderSettings(readGifts = true),
            giftBatchWindowMs = 60_000L
        )
        try {
            repeat(512) { index ->
                assertTrue(
                    pipeline.onEvent(
                        LiveEvent(
                            LiveEventType.GIFT,
                            "Ana",
                            detail = "x2",
                            userId = "gift-user",
                            giftGroupId = "combo-$index"
                        )
                    )
                )
            }
            val overflow = LiveEvent(
                LiveEventType.GIFT,
                "Ana",
                detail = "x2",
                userId = "gift-user",
                giftGroupId = "combo-overflow"
            )
            assertFalse(pipeline.onEvent(overflow))
            // A later cumulative update for an untracked combo must not be added either.
            assertFalse(pipeline.onEvent(overflow.copy(detail = "x5")))
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun welcomeCannotTakeTheOnlyRemainingSlotAndDropItsComment() {
        val gate = CompletableDeferred<Unit>()
        val started = CountDownLatch(1)
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                if (text == "hold") {
                    started.countDown()
                    gate.await()
                }
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 20)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(
                readUsername = true,
                welcomeEnabled = true,
                welcomeTemplate = "¡Bienvenido {user}!"
            )
        )
        try {
            assertTrue(queue.enqueue("hold"))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            repeat(19) { index ->
                assertTrue(queue.enqueue("pending-$index", comment = true, itemId = "pending-$index"))
            }

            assertEquals(
                CommentHandlingResult.RETRY,
                pipeline.onComment(LiveComment("ana", "Ana", "primer mensaje", id = "first"))
            )
            assertTrue(queue.skipComment("pending-0"))
            assertTrue(queue.skipComment("pending-1"))
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("ana", "Ana", "segundo mensaje", id = "second"))
            )
            assertEquals(19, queue.queuedCount())
            assertEquals(19, queue.clearPendingComments())
        } finally {
            pipeline.close()
            gate.complete(Unit)
            queue.close()
            scope.cancel()
        }
    }

}
