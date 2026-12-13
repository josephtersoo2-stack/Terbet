package com.terbet.core.browser

import com.terbet.core.browser.vision.FingerprintStore
import com.terbet.core.browser.vision.FrameCaptureProvider
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyBridgeClient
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
}


