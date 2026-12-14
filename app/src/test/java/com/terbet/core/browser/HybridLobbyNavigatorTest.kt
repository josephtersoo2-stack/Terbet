package com.terbet.core.browser

import com.terbet.core.browser.vision.FingerprintStore
import com.terbet.core.browser.vision.FrameCaptureProvider
import com.terbet.core.browser.vision.HumanPaceConfig
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyBridgeClient
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.browser.vision.TabPageController
import com.terbet.core.browser.vision.VisionApiClient
import com.terbet.core.browser.vision.VisionNavResult
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.network.VisionActionDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridLobbyNavigatorTest {

    private class FakeFingerprintStore : FingerprintStore {
        val entries = mutableMapOf<Pair<String, String>, DomLobbyFingerprintEntity>()

        override suspend fun getFingerprint(providerId: String, gameId: String): DomLobbyFingerprintEntity? =
            entries[providerId to gameId]

        override suspend fun upsert(entry: DomLobbyFingerprintEntity) {
            entries[entry.providerId to entry.gameId] = entry
        }

        override suspend fun incrementSuccess(providerId: String, gameId: String, nowMs: Long) {
            val key = providerId to gameId
            entries[key]?.let { existing ->
                entries[key] = existing.copy(
                    successCount = existing.successCount + 1,
                    lastVerifiedAt = nowMs
                )
            }
        }

        override suspend fun delete(providerId: String, gameId: String) {
            entries.remove(providerId to gameId)
        }
    }

    private class FakeBridgeClient(
        private val onCommandSent: (GameCommand, MutableSharedFlow<GameEvent>) -> Unit
    ) : LobbyBridgeClient {
        private val _events = MutableSharedFlow<GameEvent>(extraBufferCapacity = 16)
        override val incomingEvents: Flow<GameEvent> = _events
        val sentCommands = mutableListOf<GameCommand>()

        override fun sendCommand(command: GameCommand): Boolean {
            sentCommands.add(command)
            onCommandSent(command, _events)
            return true
        }
    }

    private fun fakeFrameCapturer(bytes: ByteArray): FrameCaptureProvider =
        object : FrameCaptureProvider {
            override suspend fun captureCompressedJpeg(maxWidthPx: Int, maxBytes: Int): ByteArray = bytes
        }

    @Test
    fun cachedFingerprint_replaysWithZeroVisionCallsAndIncrementsSuccessCount() = runTest {
        val store = FakeFingerprintStore()
        store.upsert(
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = "AVIATOR",
                lobbyUrlPattern = "https://www.football.com/ng/games",
                cssSelector = "div.game-card[data-game='aviator']",
                textMatch = "Aviator",
                successCount = 2,
                lastVerifiedAt = 1000L
            )
        )

        var visionCalls = 0
        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "TAP_LEARNED_FINGERPRINT") {
                launch {
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://launch.spribegaming.com/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }
        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(1, 2, 3)),
            localCacheWaitMs = 500L,
            stepSettleDelayMs = 200L,
            nowProvider = { 9_000L }
        )

        val result = navigator.navigateToGame(
            tabId = "tab-1",
            providerId = "FOOTBALL_COM",
            gameId = "AVIATOR",
            lobbyUrl = "https://www.football.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertFalse(success.usedVision)
        assertEquals("https://launch.spribegaming.com/aviator", success.iframeUrl)
        assertEquals(0, visionCalls)
        assertEquals(3, store.getFingerprint("FOOTBALL_COM", "AVIATOR")?.successCount)
        assertEquals(9_000L, store.getFingerprint("FOOTBALL_COM", "AVIATOR")?.lastVerifiedAt)
    }

    @Test
    fun missingCache_escalatesToVisionAndPersistsLearnedDomFingerprint() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0

        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "VISION_POINT_ACTION" && cmd.visionAction == "TAP") {
                launch {
                    events.emit(
                        GameEvent.VisionFingerprintCaptured(
                            tabId = cmd.tabId,
                            cssSelector = "a.crash-tile[href*='aviator']",
                            textMatch = "Aviator",
                            xNorm = 512,
                            yNorm = 420
                        )
                    )
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://launch.spribegaming.com/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(
                    VisionActionDto(
                        action = "TAP",
                        xNorm = 512,
                        yNorm = 420,
                        reason = "Tap Aviator card"
                    )
                )
            }
        }
        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(10, 20, 30)),
            localCacheWaitMs = 200L,
            stepSettleDelayMs = 400L,
            nowProvider = { 55_000L }
        )

        val result = navigator.navigateToGame(
            tabId = "tab-2",
            providerId = "SPORTYBET",
            gameId = "AVIATOR",
            lobbyUrl = "https://www.sportybet.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Success)
        assertTrue((result as VisionNavResult.Success).usedVision)
        assertEquals(1, visionCalls)

        val saved = store.getFingerprint("SPORTYBET", "AVIATOR")
        assertNotNull(saved)
        assertEquals("a.crash-tile[href*='aviator']", saved?.cssSelector)
        assertEquals("Aviator", saved?.textMatch)
        assertEquals(1, saved?.successCount)
    }

    @Test
    fun abortNeedsUser_pausesImmediatelySetsBannerAndTriggersCallback() = runTest {
        val store = FakeFingerprintStore()
        var callbackBlocker: String? = null
        var callbackTabId: String? = null

        val bridge = FakeBridgeClient { _, _ -> }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                return Result.success(
                    VisionActionDto(
                        action = "ABORT_NEEDS_USER",
                        detectedBlocker = "CAPTCHA",
                        reason = "Cloudflare challenge detected on sportsbook login"
                    )
                )
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(9, 8, 7)),
            onUserInterventionRequired = { tabId, blocker, _ ->
                callbackTabId = tabId
                callbackBlocker = blocker
            },
            localCacheWaitMs = 200L,
            stepSettleDelayMs = 200L
        )

        val result = navigator.navigateToGame(
            tabId = "tab-3",
            providerId = "BET9JA",
            gameId = "AVIATOR",
            lobbyUrl = "https://casino.bet9ja.com"
        )

        assertTrue(result is VisionNavResult.NeedsUserIntervention)
        val intervention = result as VisionNavResult.NeedsUserIntervention
        assertEquals("CAPTCHA", intervention.blocker)
        assertEquals("tab-3", callbackTabId)
        assertEquals("CAPTCHA", callbackBlocker)
        assertTrue(navigator.bannerState.value?.needsUserIntervention == true)
        assertEquals("CAPTCHA", navigator.bannerState.value?.blocker)
    }

    @Test
    fun autoCrashDiscovery_bypassesCacheSelectsGameViaVisionAndCachesUnderDiscoveredGameId() = runTest {
        val store = FakeFingerprintStore()
        // Pre-populate a bogus cache under AUTO_CRASH to verify auto-discovery bypasses it
        store.upsert(
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = "AUTO_CRASH",
                lobbyUrlPattern = "https://www.football.com/ng/games",
                cssSelector = "div.stale-card",
                textMatch = "Stale",
                successCount = 5,
                lastVerifiedAt = 1000L
            )
        )

        var visionCalls = 0
        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "VISION_POINT_ACTION" && cmd.visionAction == "TAP") {
                launch {
                    events.emit(
                        GameEvent.VisionFingerprintCaptured(
                            tabId = cmd.tabId,
                            cssSelector = "a.game-tile[data-game='aviator']",
                            textMatch = "Aviator",
                            xNorm = 420,
                            yNorm = 390
                        )
                    )
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://launch.spribegaming.com/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(
                    VisionActionDto(
                        action = "TAP",
                        xNorm = 420,
                        yNorm = 390,
                        selectedGameName = "Aviator",
                        reason = "Picked Aviator from Football.com crash lobby"
                    )
                )
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(7, 8, 9)),
            localCacheWaitMs = 200L,
            stepSettleDelayMs = 300L,
            nowProvider = { 88_000L }
        )

        val result = navigator.navigateToGame(
            tabId = "tab-auto-1",
            providerId = "FOOTBALL_COM",
            gameId = "AUTO_CRASH",
            lobbyUrl = "https://www.football.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertTrue(success.usedVision)
        assertEquals(1, visionCalls)
        assertEquals("Aviator", success.selectedGameName)
        assertEquals("https://launch.spribegaming.com/aviator", success.iframeUrl)

        val savedUnderDiscovered = store.getFingerprint("FOOTBALL_COM", "AVIATOR")
        assertNotNull(savedUnderDiscovered)
        assertEquals("a.game-tile[data-game='aviator']", savedUnderDiscovered?.cssSelector)
        assertEquals(1, savedUnderDiscovered?.successCount)
    }

    @Test
    fun tier2ZeroLlmDomNavigator_entersAviatorAndCachesFingerprintWithZeroVisionCalls() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0

        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "DOM_NAVIGATE_LOBBY") {
                launch {
                    events.emit(
                        GameEvent.DomLobbyNavResult(
                            tabId = cmd.tabId,
                            found = true,
                            matchedGame = "Aviator",
                            cssSelector = "div.game-card[data-name='Aviator']",
                            textMatch = "Aviator",
                            xNorm = 240,
                            yNorm = 380,
                            message = "CATEGORY_CRASH"
                        )
                    )
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://launch.spribegaming.com/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(1, 2, 3)),
            localCacheWaitMs = 400L,
            domNavWaitMs = 400L,
            stepSettleDelayMs = 200L,
            nowProvider = { 120_000L }
        )

        val result = navigator.navigateToGame(
            tabId = "tab-dom-1",
            providerId = "FOOTBALL_COM",
            gameId = "AUTO_CRASH",
            lobbyUrl = "https://www.football.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertFalse(success.usedVision)
        assertEquals(0, visionCalls)
        assertEquals("Aviator", success.selectedGameName)
        assertEquals("https://launch.spribegaming.com/aviator", success.iframeUrl)

        val cached = store.getFingerprint("FOOTBALL_COM", "AVIATOR")
        assertNotNull(cached)
        assertEquals("div.game-card[data-name='Aviator']", cached?.cssSelector)
        assertEquals(240 to 380, HybridLobbyNavigator.parseEncodedCoords(cached!!.lobbyUrlPattern))
    }

    @Test
    fun saveCalibratedTarget_encodesCoordsAndReplaysViaTier1WithZeroVisionCalls() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        var capturedCommand: GameCommand? = null

        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "TAP_LEARNED_FINGERPRINT") {
                capturedCommand = cmd
                launch {
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://launch.spribegaming.com/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(4, 5, 6)),
            localCacheWaitMs = 400L,
            domNavWaitMs = 200L,
            stepSettleDelayMs = 200L,
            nowProvider = { 250_000L }
        )

        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = "AVIATOR",
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "img[alt='Aviator']",
            textMatch = "Aviator",
            xNorm = 195,
            yNorm = 410
        )

        val result = navigator.navigateToGame(
            tabId = "tab-cal-1",
            providerId = "FOOTBALL_COM",
            gameId = "AUTO_CRASH",
            lobbyUrl = "https://www.football.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertFalse(success.usedVision)
        assertEquals(0, visionCalls)
        assertEquals(195, capturedCommand?.xNorm)
        assertEquals(410, capturedCommand?.yNorm)
        assertEquals("img[alt='Aviator']", capturedCommand?.cssSelector)
    }

    @Test
    fun footballComSearchFirstPlaybook_tapsSearchTypesExactNameTapsFirstResultWithZeroVisionCalls() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        var nativeTypedText: String? = null
        val nativeTaps = mutableListOf<Pair<Int, Int>>()
        var bridgeEventsRef: MutableSharedFlow<GameEvent>? = null

        val bridge = FakeBridgeClient { cmd, events ->
            bridgeEventsRef = events
            if (cmd.command == "TYPE_SEARCH_QUERY") {
                launch {
                    events.emit(
                        GameEvent.FingerprintTapResult(
                            tabId = cmd.tabId,
                            found = true,
                            selector = "input[placeholder*='Search']"
                        )
                    )
                }
            }
        }
        val frameCapturer = object : FrameCaptureProvider {
            override suspend fun captureCompressedJpeg(maxWidthPx: Int, maxBytes: Int): ByteArray = byteArrayOf(1, 2, 3)
            override suspend fun dispatchNativeTap(xNorm: Int, yNorm: Int): Boolean {
                nativeTaps.add(xNorm to yNorm)
                if (xNorm == 220 && yNorm == 340) {
                    launch {
                        bridgeEventsRef?.emit(
                            GameEvent.IframeDetected(
                                tabId = "tab-search-1",
                                iframeUrl = "https://games.football.com/crash/danfo-crash"
                            )
                        )
                    }
                }
                return true
            }
            override suspend fun dispatchNativeText(text: String, submitEnter: Boolean): Boolean {
                nativeTypedText = text
                return true
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = frameCapturer,
            localCacheWaitMs = 400L,
            domNavWaitMs = 200L,
            stepSettleDelayMs = 200L,
            searchSettleOverrideMs = 25L,
            pace = HumanPaceConfig.FAST_TEST,
            nowProvider = { 300_000L }
        )

        // Calibrate v2 Search Box and First Result on Football.com
        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "input[placeholder*='Search']",
            textMatch = "Search games",
            xNorm = 300,
            yNorm = 150
        )
        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "div.search-results a:first-child",
            textMatch = "First Result",
            xNorm = 220,
            yNorm = 340
        )

        val result = navigator.navigateToGame(
            tabId = "tab-search-1",
            providerId = "FOOTBALL_COM",
            gameId = "AUTO_CRASH",
            lobbyUrl = "https://www.football.com/ng/games",
            preferredCrashGames = listOf("DANFO_CRASH", "CRASH_X_FOOTBALL_EDITION")
        )

        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertFalse(success.usedVision)
        assertEquals(0, visionCalls)
        assertEquals("Danfo Crash", success.selectedGameName)
        assertEquals("https://games.football.com/crash/danfo-crash", success.iframeUrl)
        assertEquals(listOf(300 to 150, 220 to 340), nativeTaps)

        val typeCmd = bridge.sentCommands.firstOrNull { it.command == "TYPE_SEARCH_QUERY" }
        assertNotNull(typeCmd)
        assertEquals("Danfo Crash", typeCmd?.textToType)
        // DOM typing succeeded, so native fallback wasn't needed
        assertEquals(null, nativeTypedText)
    }

    @Test
    fun bet9jaSearchlessPlaybook_skipsSearchStrategyAndUsesDirectCalibratedSpot() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        val bridge = FakeBridgeClient { cmd, events ->
            if (cmd.command == "TAP_LEARNED_FINGERPRINT") {
                launch {
                    events.emit(
                        GameEvent.IframeDetected(
                            tabId = cmd.tabId,
                            iframeUrl = "https://casino.bet9ja.com/launch/aviator"
                        )
                    )
                }
            }
        }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(1, 2, 3)),
            localCacheWaitMs = 400L,
            domNavWaitMs = 200L,
            stepSettleDelayMs = 200L,
            searchSettleOverrideMs = 25L
        )

        // Even if search anchors somehow exist for Bet9ja, Bet9ja's playbook does NOT include Search
        navigator.saveCalibratedTarget(
            providerId = "BET9JA",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX,
            lobbyUrl = "https://casino.bet9ja.com",
            cssSelector = "input.search",
            textMatch = "Search",
            xNorm = 200,
            yNorm = 100
        )
        navigator.saveCalibratedTarget(
            providerId = "BET9JA",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT,
            lobbyUrl = "https://casino.bet9ja.com",
            cssSelector = "a.first",
            textMatch = "First",
            xNorm = 200,
            yNorm = 300
        )
        navigator.saveCalibratedTarget(
            providerId = "BET9JA",
            targetKey = "AVIATOR",
            lobbyUrl = "https://casino.bet9ja.com",
            cssSelector = "div.aviator-card",
            textMatch = "Aviator",
            xNorm = 500,
            yNorm = 420
        )

        val result = navigator.navigateToGame(
            tabId = "tab-bet9ja-1",
            providerId = "BET9JA",
            gameId = "AVIATOR",
            lobbyUrl = "https://casino.bet9ja.com"
        )

        assertTrue(result is VisionNavResult.Success)
        assertEquals(0, visionCalls)
        assertTrue(bridge.sentCommands.none { it.command == "TYPE_SEARCH_QUERY" })
        val directTap = bridge.sentCommands.firstOrNull { it.command == "TAP_LEARNED_FINGERPRINT" }
        assertEquals(500, directTap?.xNorm)
        assertEquals(420, directTap?.yNorm)
    }

    @Test
    fun footballComCrashCatalog_hasAll66UniqueGamesAndPlaybookStrategies() {
        val catalog = ProviderPlaybookRegistry.FOOTBALL_COM_CRASH_GAMES
        assertEquals(66, catalog.size)
        assertEquals(66, catalog.map { it.gameId }.toSet().size)
        assertEquals("Aviator", ProviderPlaybookRegistry.resolveExactSearchQuery("AVIATOR"))
        assertEquals("Super Hero", ProviderPlaybookRegistry.resolveExactSearchQuery("SUPER_HERO"))
        assertEquals("Danfo Crash", ProviderPlaybookRegistry.resolveExactSearchQuery("DANFO_CRASH"))
        assertEquals("Crash X Football Edition", ProviderPlaybookRegistry.resolveExactSearchQuery("CRASH_X_FOOTBALL_EDITION"))
        assertEquals("Aviatrix", ProviderPlaybookRegistry.resolveExactSearchQuery("AVIATRIX"))
        assertEquals("Balloon", ProviderPlaybookRegistry.resolveExactSearchQuery("BALLOON"))
        assertEquals("Chicky Choice", ProviderPlaybookRegistry.resolveExactSearchQuery("CHICKY_CHOICE"))

        val footballPlaybook = ProviderPlaybookRegistry.resolvePlaybook("FOOTBALL_COM", "https://www.football.com/ng/games")
        assertTrue(footballPlaybook.supportsSearchFlow)
        assertEquals(LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT, footballPlaybook.orderedStrategies.first())

        val bet9jaPlaybook = ProviderPlaybookRegistry.resolvePlaybook("BET9JA", "https://casino.bet9ja.com")
        assertFalse(bet9jaPlaybook.supportsSearchFlow)
        assertFalse(bet9jaPlaybook.orderedStrategies.contains(LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT))
    }

    @Test
    fun customProviderOrder_visionFirstFailureFallsBackToCalibratedSearchAndSucceeds() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        var bridgeEventsRef: MutableSharedFlow<GameEvent>? = null

        val bridge = FakeBridgeClient { cmd, events ->
            bridgeEventsRef = events
            if (cmd.command == "TYPE_SEARCH_QUERY") {
                launch {
                    events.emit(
                        GameEvent.FingerprintTapResult(
                            tabId = cmd.tabId,
                            found = true,
                            selector = "SEARCH_TYPED"
                        )
                    )
                }
            }
        }
        val frameCapturer = object : FrameCaptureProvider {
            override suspend fun captureCompressedJpeg(maxWidthPx: Int, maxBytes: Int): ByteArray = byteArrayOf(1, 2, 3)
            override suspend fun dispatchNativeTap(xNorm: Int, yNorm: Int): Boolean {
                if (xNorm == 210 && yNorm == 330) {
                    launch {
                        bridgeEventsRef?.emit(
                            GameEvent.TelemetryUpdate(
                                tabId = "tab-fallback-1",
                                phase = "WAITING",
                                detectedGame = true,
                                frameUrl = "https://games.football.com/aviator"
                            )
                        )
                    }
                }
                return true
            }
        }
        val failingVisionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.failure(RuntimeException("AI provider request failed or timed out."))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = failingVisionClient,
            frameCapturer = frameCapturer,
            localCacheWaitMs = 400L,
            domNavWaitMs = 200L,
            stepSettleDelayMs = 200L,
            searchSettleOverrideMs = 25L
        )

        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "input[placeholder*='Search']",
            textMatch = "Search games",
            xNorm = 290,
            yNorm = 140
        )
        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "a.first-hit",
            textMatch = "First Result",
            xNorm = 210,
            yNorm = 330
        )

        val customOverrides = mapOf(
            "FOOTBALL_COM" to listOf(
                LobbyNavStrategy.GEMINI_VISION,
                LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT
            )
        )

        val result = navigator.navigateToGame(
            tabId = "tab-fallback-1",
            providerId = "FOOTBALL_COM",
            gameId = "AVIATOR",
            lobbyUrl = "https://www.football.com/ng/games",
            customNavOrderOverrides = customOverrides
        )

        assertEquals(1, visionCalls)
        assertTrue(result is VisionNavResult.Success)
        val success = result as VisionNavResult.Success
        assertFalse(success.usedVision)
        assertEquals("Aviator", success.selectedGameName)
        assertEquals("https://games.football.com/aviator", success.iframeUrl)
    }

    @Test
    fun customProviderOrder_visionDisabledNeverCallsVisionAndRoundTripsCodec() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        val bridge = FakeBridgeClient { _, _ -> }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }
        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(1, 2, 3)),
            localCacheWaitMs = 100L,
            domNavWaitMs = 100L,
            stepSettleDelayMs = 100L,
            searchSettleOverrideMs = 20L
        )

        val overrides = mapOf(
            "FOOTBALL_COM" to listOf(
                LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT,
                LobbyNavStrategy.DOM_NAVIGATOR
            ),
            "BET9JA" to listOf(
                LobbyNavStrategy.DOM_NAVIGATOR,
                LobbyNavStrategy.CALIBRATED_DIRECT_SPOT
            )
        )
        val encoded = ProviderPlaybookRegistry.encodeNavOrderOverrides(overrides)
        val decoded = ProviderPlaybookRegistry.decodeNavOrderOverrides(encoded)
        assertEquals(overrides, decoded)

        val result = navigator.navigateToGame(
            tabId = "tab-novision-1",
            providerId = "FOOTBALL_COM",
            gameId = "AVIATOR",
            lobbyUrl = "https://www.football.com/ng/games",
            customNavOrderOverrides = decoded
        )

        assertTrue(result is VisionNavResult.Failed)
        assertEquals(0, visionCalls)
    }

    @Test
    fun footballComFromHomeUrl_opensGamesUrlWaitsForPageReadyAndTypesWithHumanPace() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        val loadedUrls = mutableListOf<String>()
        var currentUrl = "https://www.football.com/ng"
        var bridgeEventsRef: MutableSharedFlow<GameEvent>? = null

        val tabController = object : TabPageController {
            override fun getCurrentUrl(tabId: String): String = currentUrl
            override fun isTabLoading(tabId: String): Boolean = false
            override fun getLoadingProgress(tabId: String): Int = 100
            override suspend fun loadUrl(tabId: String, url: String) {
                loadedUrls.add(url)
                currentUrl = url
            }
        }

        val bridge = FakeBridgeClient { cmd, events ->
            bridgeEventsRef = events
            when (cmd.command) {
                "CHECK_PAGE_READY" -> launch {
                    events.emit(
                        GameEvent.PageReadyStatus(
                            tabId = cmd.tabId,
                            ready = true,
                            readyState = "complete",
                            hasBlockingSpinner = false,
                            domSettled = true,
                            url = currentUrl
                        )
                    )
                }
                "TYPE_SEARCH_QUERY" -> launch {
                    events.emit(
                        GameEvent.FingerprintTapResult(
                            tabId = cmd.tabId,
                            found = true,
                            selector = "SEARCH_TYPED: ${cmd.textToType}"
                        )
                    )
                }
            }
        }

        val frameCapturer = object : FrameCaptureProvider {
            override suspend fun captureCompressedJpeg(maxWidthPx: Int, maxBytes: Int): ByteArray = byteArrayOf(1, 2, 3)
            override suspend fun dispatchNativeTap(xNorm: Int, yNorm: Int): Boolean {
                if (xNorm == 260 && yNorm == 360) {
                    launch {
                        bridgeEventsRef?.emit(
                            GameEvent.IframeDetected(
                                tabId = "tab-home-1",
                                iframeUrl = "https://games.football.com/super-hero"
                            )
                        )
                    }
                }
                return true
            }
        }

        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = frameCapturer,
            localCacheWaitMs = 400L,
            domNavWaitMs = 200L,
            stepSettleDelayMs = 100L,
            searchSettleOverrideMs = 20L,
            navOrderOverridesProvider = {
                mapOf("FOOTBALL_COM" to listOf(LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT))
            },
            tabPageController = tabController,
            pace = HumanPaceConfig.FAST_TEST.copy(humanTypingEnabled = true)
        )

        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "input[placeholder*='Search']",
            textMatch = "Search games",
            xNorm = 320,
            yNorm = 155
        )
        navigator.saveCalibratedTarget(
            providerId = "FOOTBALL_COM",
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT,
            lobbyUrl = "https://www.football.com/ng/games",
            cssSelector = "a.game-tile:first-child",
            textMatch = "First Result",
            xNorm = 260,
            yNorm = 360
        )

        val result = navigator.navigateToGame(
            tabId = "tab-home-1",
            providerId = "FOOTBALL_COM",
            gameId = "SUPER_HERO",
            lobbyUrl = "https://www.football.com/ng"
        )

        assertTrue(result is VisionNavResult.Success)
        assertEquals(listOf("https://www.football.com/ng/games"), loadedUrls)
        assertTrue(bridge.sentCommands.any { it.command == "CHECK_PAGE_READY" })
        val typeCmd = bridge.sentCommands.firstOrNull { it.command == "TYPE_SEARCH_QUERY" }
        assertNotNull(typeCmd)
        assertEquals("Super Hero", typeCmd?.textToType)
        assertEquals(true, typeCmd?.humanPace)
        assertEquals(0, visionCalls)
    }

    @Test
    fun searchOnlyMode_ignoresLegacySearchGamesRowAndMakesZeroVisionCalls() = runTest {
        val store = FakeFingerprintStore()
        var visionCalls = 0
        val bridge = FakeBridgeClient { _, _ -> }
        val visionClient = object : VisionApiClient {
            override suspend fun requestVisionStep(
                screenshotJpeg: ByteArray,
                targetGame: String,
                providerId: String,
                stepIndex: Int
            ): Result<VisionActionDto> {
                visionCalls++
                return Result.success(VisionActionDto(action = "GAME_READY"))
            }
        }

        // Insert a stale v1 SEARCH_GAMES row (must NOT be picked up by v2 navigator)
        store.upsert(
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = "SEARCH_GAMES",
                lobbyUrlPattern = "https://www.football.com/ng/games#xy=100,100",
                cssSelector = "input.old",
                textMatch = "Old Search",
                successCount = 1,
                lastVerifiedAt = 1000L
            )
        )

        val navigator = HybridLobbyNavigator(
            fingerprintStore = store,
            bridgeClient = bridge,
            visionApiClient = visionClient,
            frameCapturer = fakeFrameCapturer(byteArrayOf(1, 2, 3)),
            localCacheWaitMs = 150L,
            domNavWaitMs = 100L,
            stepSettleDelayMs = 100L,
            navOrderOverridesProvider = {
                mapOf("FOOTBALL_COM" to listOf(LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT))
            },
            pace = HumanPaceConfig.FAST_TEST
        )

        val result = navigator.navigateToGame(
            tabId = "tab-search-only-1",
            providerId = "FOOTBALL_COM",
            gameId = "AVIATOR",
            lobbyUrl = "https://www.football.com/ng/games"
        )

        assertTrue(result is VisionNavResult.Failed)
        assertEquals(0, visionCalls)
        assertTrue(bridge.sentCommands.none { it.command == "TYPE_SEARCH_QUERY" })
    }
}



