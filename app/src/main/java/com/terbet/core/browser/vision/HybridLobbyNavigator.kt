package com.terbet.core.browser.vision

import android.util.Log
import com.terbet.core.database.DomLobbyFingerprintDao
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.network.CloudRepository
import com.terbet.core.network.VisionActionDto
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Storage contract for learned/calibrated DOM lobby fingerprints, enabling zero-token replay and easy testing.
 */
interface FingerprintStore {
    suspend fun getFingerprint(providerId: String, gameId: String): DomLobbyFingerprintEntity?
    suspend fun upsert(entry: DomLobbyFingerprintEntity)
    suspend fun incrementSuccess(providerId: String, gameId: String, nowMs: Long)
    suspend fun delete(providerId: String, gameId: String)
    suspend fun deleteAllForProvider(providerId: String) {}
}

class RoomFingerprintStore(
    private val dao: DomLobbyFingerprintDao
) : FingerprintStore {
    override suspend fun getFingerprint(providerId: String, gameId: String): DomLobbyFingerprintEntity? =
        dao.getFingerprint(providerId, gameId)

    override suspend fun upsert(entry: DomLobbyFingerprintEntity) = dao.upsert(entry)

    override suspend fun incrementSuccess(providerId: String, gameId: String, nowMs: Long) =
        dao.incrementSuccess(providerId, gameId, nowMs)

    override suspend fun delete(providerId: String, gameId: String) =
        dao.delete(providerId, gameId)

    override suspend fun deleteAllForProvider(providerId: String) =
        dao.deleteAllForProvider(providerId)
}

/**
 * Bridge interface between [HybridLobbyNavigator] and the live GeckoView WebExtension session.
 */
interface LobbyBridgeClient {
    val incomingEvents: Flow<GameEvent>
    fun sendCommand(command: GameCommand): Boolean
}

/**
 * Optional browser-tab controller allowing [HybridLobbyNavigator] to verify the active URL,
 * navigate to a provider's Games lobby URL (e.g. `football.com/ng/games`), and wait until
 * GeckoView reports a completed page load before tapping or typing.
 */
interface TabPageController {
    fun getCurrentUrl(tabId: String): String?
    fun isTabLoading(tabId: String): Boolean
    fun getLoadingProgress(tabId: String): Int
    suspend fun loadUrl(tabId: String, url: String)
}

/**
 * Pacing configuration for natural human browsing vs fast deterministic unit tests.
 */
data class HumanPaceConfig(
    val humanTypingEnabled: Boolean = true,
    val charDelayMs: Int = 125,
    val pageLoadTimeoutMs: Long = 14_000L,
    val pageReadyProbeWindowMs: Long = 1_200L,
    val pageReadyMaxWaitMs: Long = 8_000L,
    val pageSettlePauseMs: Long = 1_250L,
    val afterTapSearchPauseMs: Long = 900L,
    val typingWaitBaseMs: Long = 2_200L,
    val typingPerCharBudgetMs: Long = 260L,
    val resultsMinPauseMs: Long = 1_850L,
    val resultsReadyMaxWaitMs: Long = 5_500L,
    val afterGameEnteredSettleMs: Long = 1_500L
) {
    companion object {
        val NATURAL_HUMAN = HumanPaceConfig()
        val FAST_TEST = HumanPaceConfig(
            humanTypingEnabled = false,
            charDelayMs = 10,
            pageLoadTimeoutMs = 150L,
            pageReadyProbeWindowMs = 60L,
            pageReadyMaxWaitMs = 120L,
            pageSettlePauseMs = 10L,
            afterTapSearchPauseMs = 15L,
            typingWaitBaseMs = 120L,
            typingPerCharBudgetMs = 15L,
            resultsMinPauseMs = 20L,
            resultsReadyMaxWaitMs = 80L,
            afterGameEnteredSettleMs = 10L
        )
    }
}

/**
 * Network interface for backend Vision escalation (`POST /terbet-api/v1/agent/vision/`).
 */
interface VisionApiClient {
    suspend fun requestVisionStep(
        screenshotJpeg: ByteArray,
        targetGame: String,
        providerId: String,
        stepIndex: Int
    ): Result<VisionActionDto>
}

class CloudVisionApiClient(
    private val cloudRepository: CloudRepository
) : VisionApiClient {
    override suspend fun requestVisionStep(
        screenshotJpeg: ByteArray,
        targetGame: String,
        providerId: String,
        stepIndex: Int
    ): Result<VisionActionDto> {
        return cloudRepository.requestAgentVision(
            jpegBytes = screenshotJpeg,
            targetGame = targetGame,
            providerId = providerId,
            stepIndex = stepIndex
        ).map { it.visionAction }
    }
}

sealed interface VisionNavResult {
    data class Success(
        val usedVision: Boolean,
        val iframeUrl: String?,
        val selectedGameName: String? = null
    ) : VisionNavResult
    data class NeedsUserIntervention(val blocker: String, val reason: String) : VisionNavResult
    data class Failed(val reason: String) : VisionNavResult
}

data class VisionNavBannerState(
    val tabId: String,
    val isRunning: Boolean = false,
    val needsUserIntervention: Boolean = false,
    val blocker: String? = null,
    val message: String = ""
)

/**
 * Environment-Aware, Human-Paced Hybrid Lobby Navigator.
 *
 * Strictly executes ONLY the strategies enabled by the user (or smart per-provider defaults)
 * in exact priority order:
 * - If [LobbyNavStrategy.GEMINI_VISION] is disabled for a provider, Vision is 100% blocked (0 API calls).
 * - Before searching on providers with a dedicated Games URL (e.g. Football.com `/ng/games`), ensures
 *   the tab navigates to the Games page and waits for complete load & DOM settle.
 * - Types exact game names character-by-character with realistic human cadence, waits for results to
 *   render and settle, clicks First Result, and waits for the crash game frame to fully load.
 */
class HybridLobbyNavigator(
    private val fingerprintStore: FingerprintStore,
    private val bridgeClient: LobbyBridgeClient,
    private val visionApiClient: VisionApiClient,
    private val frameCapturer: FrameCaptureProvider,
    private val onUserInterventionRequired: (tabId: String, blocker: String, reason: String) -> Unit = { _, _, _ -> },
    private val localCacheWaitMs: Long = 6_000L,
    private val domNavWaitMs: Long = 5_000L,
    private val stepSettleDelayMs: Long = 2_000L,
    private val maxVisionSteps: Int = 6,
    private val searchSettleOverrideMs: Long? = null,
    private val navOrderOverridesProvider: suspend () -> Map<String, List<LobbyNavStrategy>> = { emptyMap() },
    private val tabPageController: TabPageController? = null,
    private val pace: HumanPaceConfig = HumanPaceConfig.NATURAL_HUMAN,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val foregroundVisionLock: suspend (tabId: String, block: suspend () -> VisionNavResult) -> VisionNavResult = { _, block -> block() }
) {

    private val _bannerState = MutableStateFlow<VisionNavBannerState?>(null)
    val bannerState: StateFlow<VisionNavBannerState?> = _bannerState.asStateFlow()

    fun dismissBanner() {
        _bannerState.value = null
    }

    /**
     * Saves a user-calibrated v2 spatial anchor directly into the Room fingerprint store.
     */
    suspend fun saveCalibratedTarget(
        providerId: String,
        targetKey: String,
        lobbyUrl: String,
        cssSelector: String,
        textMatch: String,
        xNorm: Int,
        yNorm: Int
    ) {
        val normalizedKey = normalizeGameId(targetKey)
        val cleanBase = stripEncodedCoords(lobbyUrl)
        val encodedPattern = "$cleanBase#v2&xy=${xNorm.coerceIn(0, 1000)},${yNorm.coerceIn(0, 1000)}"
        fingerprintStore.upsert(
            DomLobbyFingerprintEntity(
                providerId = providerId,
                gameId = normalizedKey,
                lobbyUrlPattern = encodedPattern,
                cssSelector = cssSelector,
                textMatch = textMatch.ifBlank { prettyGameTitle(normalizedKey) },
                successCount = 2,
                lastVerifiedAt = nowProvider()
            )
        )
    }

    data class SearchTestOutcome(
        val succeeded: Boolean,
        val detail: String
    )

    /**
     * Live-tests the calibrated Search Box -> Human Character-by-Character Typing -> Wait for Results
     * -> Tap First Result workflow directly from the Spatial Calibrator.
     */
    suspend fun testCalibratedSearchFlow(
        tabId: String,
        providerId: String,
        targetGameId: String,
        lobbyUrl: String
    ): SearchTestOutcome {
        val effectiveOverrides = navOrderOverridesProvider()
        val liveUrl = tabPageController?.getCurrentUrl(tabId)?.takeIf { it.isNotBlank() } ?: lobbyUrl
        val playbook = ProviderPlaybookRegistry.resolvePlaybook(
            providerId = providerId,
            currentUrl = liveUrl,
            customOrderOverrides = effectiveOverrides
        )
        val searchAnchor = findSearchBoxAnchor(providerId)
            ?: return SearchTestOutcome(false, "Calibrate Search Box first before testing search")
        val firstResultAnchor = fingerprintStore.getFingerprint(providerId, ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT)
            ?: return SearchTestOutcome(false, "Calibrate First Result first before testing search")
        val searchCoords = parseEncodedCoords(searchAnchor.lobbyUrlPattern)
            ?: return SearchTestOutcome(false, "Search Box is missing spatial coordinates — tap and Save Spot")
        val firstResultCoords = parseEncodedCoords(firstResultAnchor.lobbyUrlPattern)
            ?: return SearchTestOutcome(false, "First Result is missing spatial coordinates — tap and Save Spot")

        ensureOnGamesLobbyAndReady(tabId, playbook, liveUrl)

        val exactQuery = ProviderPlaybookRegistry.resolveExactSearchQuery(targetGameId)
        val ok = executeSearchTapAndType(
            tabId = tabId,
            playbookDisplayName = playbook.displayName,
            stepPrefix = "[Test Search]",
            exactQuery = exactQuery,
            searchAnchor = searchAnchor,
            searchCoords = searchCoords,
            firstResultCoords = firstResultCoords,
            settleMs = searchSettleOverrideMs ?: maxOf(playbook.searchSettleMs, pace.resultsMinPauseMs)
        )
        _bannerState.value = null
        return if (ok) {
            SearchTestOutcome(true, "Typed \"$exactQuery\" naturally and tapped First Result on ${playbook.displayName}")
        } else {
            SearchTestOutcome(false, "Could not focus or type in Search Box — open Games page and retry")
        }
    }

    suspend fun navigateToGame(
        tabId: String,
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        preferredCrashGames: List<String> = DEFAULT_PRIORITY_GAME_IDS,
        customNavOrderOverrides: Map<String, List<LobbyNavStrategy>>? = null
    ): VisionNavResult = foregroundVisionLock(tabId) {
        val effectiveOverrides = customNavOrderOverrides ?: navOrderOverridesProvider()
        var liveUrl = tabPageController?.getCurrentUrl(tabId)?.takeIf { it.isNotBlank() } ?: lobbyUrl
        val playbook = ProviderPlaybookRegistry.resolvePlaybook(
            providerId = providerId,
            currentUrl = liveUrl,
            customOrderOverrides = effectiveOverrides
        )
        val normalizedInput = gameId.trim().uppercase()
        val isAutoDiscovery = normalizedInput in AUTO_DISCOVERY_TARGETS
        val activeRosterIds = preferredCrashGames
            .map { ProviderPlaybookRegistry.normalizeGameId(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { DEFAULT_PRIORITY_GAME_IDS }
        val priorityGameIds = if (isAutoDiscovery) {
            activeRosterIds
        } else {
            val exactId = ProviderPlaybookRegistry.normalizeGameId(normalizedInput)
            listOf(exactId) + activeRosterIds.filterNot { it == exactId }
        }
        val priorityGameLabels = priorityGameIds.map { ProviderPlaybookRegistry.resolveExactSearchQuery(it) }
        val displayTarget = if (isAutoDiscovery) {
            priorityGameLabels.firstOrNull() ?: "Aviator"
        } else {
            ProviderPlaybookRegistry.resolveExactSearchQuery(normalizedInput)
        }
        val gameLoadWaitMs = if (localCacheWaitMs >= 1_000L) maxOf(localCacheWaitMs, 15_000L) else localCacheWaitMs
        val totalModes = playbook.orderedStrategies.size.coerceAtLeast(1)
        val triedModes = mutableListOf<String>()
        var lastFailureReason: String? = null

        // Always wait for the Games lobby page to be loaded & calm before interacting
        liveUrl = ensureOnGamesLobbyAndReady(tabId, playbook, liveUrl)

        // Strictly execute ONLY the user-enabled strategies in their configured priority order
        for ((index, strategy) in playbook.orderedStrategies.withIndex()) {
            val stepPrefix = "[${index + 1}/$totalModes ${strategy.shortLabel}]"
            when (strategy) {
                LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT -> {
                    val searchAnchor = findSearchBoxAnchor(providerId)
                    val firstResultAnchor = fingerprintStore.getFingerprint(
                        providerId,
                        ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT
                    )
                    val searchCoords = searchAnchor?.let { parseEncodedCoords(it.lobbyUrlPattern) }
                    val firstResultCoords = firstResultAnchor?.let { parseEncodedCoords(it.lobbyUrlPattern) }

                    if (searchAnchor != null && firstResultAnchor != null && searchCoords != null && firstResultCoords != null) {
                        triedModes.add(strategy.shortLabel)
                        val searchCandidates = if (isAutoDiscovery) priorityGameIds.take(3) else listOf(priorityGameIds.first())
                        for (candidateId in searchCandidates) {
                            val exactQuery = ProviderPlaybookRegistry.resolveExactSearchQuery(candidateId)
                            val executed = executeSearchTapAndType(
                                tabId = tabId,
                                playbookDisplayName = playbook.displayName,
                                stepPrefix = stepPrefix,
                                exactQuery = exactQuery,
                                searchAnchor = searchAnchor,
                                searchCoords = searchCoords,
                                firstResultCoords = firstResultCoords,
                                settleMs = searchSettleOverrideMs ?: maxOf(playbook.searchSettleMs, pace.resultsMinPauseMs)
                            )
                            if (executed) {
                                _bannerState.value = VisionNavBannerState(
                                    tabId = tabId,
                                    isRunning = true,
                                    message = "$stepPrefix Waiting for \"$exactQuery\" to finish loading..."
                                )
                                val attachedUrl = awaitGameEnteredUrl(tabId, gameLoadWaitMs)
                                if (attachedUrl != null) {
                                    delay(pace.afterGameEnteredSettleMs)
                                    fingerprintStore.incrementSuccess(providerId, searchAnchor.gameId, nowProvider())
                                    fingerprintStore.incrementSuccess(providerId, firstResultAnchor.gameId, nowProvider())
                                    _bannerState.value = null
                                    runCatching { Log.i(TAG, "Calibrated Search-First entered $exactQuery on $providerId") }
                                    return@foregroundVisionLock VisionNavResult.Success(
                                        usedVision = false,
                                        iframeUrl = attachedUrl,
                                        selectedGameName = exactQuery
                                    )
                                }
                            }
                            lastFailureReason = "Search did not open $exactQuery — verify Search Box & First Result spots"
                            runCatching { Log.w(TAG, "Calibrated Search-First did not attach game for $exactQuery on $providerId") }
                        }
                    } else {
                        lastFailureReason = "Calibrate Search Box & First Result in Calibrator first"
                        runCatching { Log.d(TAG, "Skipping Search-First on $providerId (SEARCH_BOX or SEARCH_FIRST_RESULT not calibrated)") }
                    }
                }

                LobbyNavStrategy.CALIBRATED_DIRECT_SPOT -> {
                    val cacheCandidates = if (isAutoDiscovery) priorityGameIds else listOf(priorityGameIds.first())
                    var foundAnyDirectSpot = false
                    for (candidateId in cacheCandidates) {
                        val cached = fingerprintStore.getFingerprint(providerId, candidateId) ?: continue
                        foundAnyDirectSpot = true
                        triedModes.add(strategy.shortLabel)
                        val candidateTitle = cached.textMatch.ifBlank { ProviderPlaybookRegistry.resolveDisplayName(candidateId) }
                        _bannerState.value = VisionNavBannerState(
                            tabId = tabId,
                            isRunning = true,
                            message = "$stepPrefix Opening $candidateTitle via saved spot..."
                        )
                        val coords = parseEncodedCoords(cached.lobbyUrlPattern)
                        var attachedUrl: String? = null
                        if (coords != null) {
                            val tappedNative = frameCapturer.dispatchNativeTap(coords.first, coords.second)
                            if (tappedNative) {
                                attachedUrl = awaitGameEnteredUrl(
                                    tabId,
                                    if (cached.cssSelector.isNotBlank()) minOf(gameLoadWaitMs, 6_000L) else gameLoadWaitMs
                                )
                            }
                        }
                        if (attachedUrl == null && (cached.cssSelector.isNotBlank() || cached.textMatch.isNotBlank())) {
                            val sent = bridgeClient.sendCommand(
                                GameCommand(
                                    tabId = tabId,
                                    command = "TAP_LEARNED_FINGERPRINT",
                                    cssSelector = cached.cssSelector,
                                    textMatch = cached.textMatch,
                                    xNorm = coords?.first,
                                    yNorm = coords?.second
                                )
                            )
                            if (sent) {
                                attachedUrl = awaitGameEnteredUrl(tabId, gameLoadWaitMs)
                            }
                        }
                        if (attachedUrl != null) {
                            delay(pace.afterGameEnteredSettleMs)
                            fingerprintStore.incrementSuccess(providerId, candidateId, nowProvider())
                            _bannerState.value = null
                            runCatching { Log.i(TAG, "Direct calibrated shortcut attached $candidateId on $providerId") }
                            return@foregroundVisionLock VisionNavResult.Success(
                                usedVision = false,
                                iframeUrl = attachedUrl,
                                selectedGameName = candidateTitle
                            )
                        }
                        lastFailureReason = "Saved spot for $candidateTitle did not open game"
                        runCatching { Log.w(TAG, "Direct calibrated spot stale for $providerId/$candidateId") }
                    }
                    if (!foundAnyDirectSpot && lastFailureReason == null) {
                        lastFailureReason = "No saved direct spot for $displayTarget"
                    }
                }

                LobbyNavStrategy.DOM_NAVIGATOR -> {
                    triedModes.add(strategy.shortLabel)
                    _bannerState.value = VisionNavBannerState(
                        tabId = tabId,
                        isRunning = true,
                        message = "$stepPrefix Scanning ${playbook.displayName} lobby for $displayTarget..."
                    )
                    val domSent = bridgeClient.sendCommand(
                        GameCommand(
                            tabId = tabId,
                            command = "DOM_NAVIGATE_LOBBY",
                            targetGame = priorityGameLabels.first(),
                            priorityGames = priorityGameLabels
                        )
                    )
                    if (domSent) {
                        val domOutcome = awaitDomLobbyNavOrIframe(tabId, domNavWaitMs + gameLoadWaitMs)
                        val matchedLabel = domOutcome.domResult?.matchedGame?.takeIf { it.isNotBlank() }
                            ?: domOutcome.domResult?.textMatch?.takeIf { it.isNotBlank() }

                        if (domOutcome.iframeDetected != null) {
                            delay(pace.afterGameEnteredSettleMs)
                            val finalGameName = matchedLabel ?: priorityGameLabels.first()
                            val finalGameId = normalizeGameId(finalGameName)
                            domOutcome.domResult?.takeIf { it.found }?.let { res ->
                                saveFingerprintDirect(
                                    providerId = providerId,
                                    gameId = finalGameId,
                                    lobbyUrl = liveUrl,
                                    cssSelector = res.cssSelector,
                                    textMatch = res.textMatch.ifBlank { finalGameName },
                                    xNorm = res.xNorm,
                                    yNorm = res.yNorm
                                )
                            }
                            _bannerState.value = null
                            return@foregroundVisionLock VisionNavResult.Success(
                                usedVision = false,
                                iframeUrl = domOutcome.iframeDetected.iframeUrl,
                                selectedGameName = finalGameName
                            )
                        }
                    }
                    lastFailureReason = "DOM Auto-Navigator could not locate $displayTarget"
                }

                LobbyNavStrategy.GEMINI_VISION -> {
                    // Explicit fail-closed guard: Vision may ONLY run when enabled in the active playbook
                    if (LobbyNavStrategy.GEMINI_VISION !in playbook.orderedStrategies) {
                        continue
                    }
                    triedModes.add(strategy.shortLabel)
                    val visionOutcome = runVisionEscalation(
                        tabId = tabId,
                        providerId = providerId,
                        gameId = gameId,
                        lobbyUrl = liveUrl,
                        isAutoDiscovery = isAutoDiscovery,
                        displayTarget = displayTarget,
                        stepPrefix = stepPrefix
                    )
                    when (visionOutcome) {
                        is VisionNavResult.Success -> {
                            delay(pace.afterGameEnteredSettleMs)
                            return@foregroundVisionLock visionOutcome
                        }
                        is VisionNavResult.NeedsUserIntervention -> return@foregroundVisionLock visionOutcome
                        is VisionNavResult.Failed -> {
                            lastFailureReason = visionOutcome.reason
                            runCatching { Log.w(TAG, "Gemini Vision failed (${visionOutcome.reason}); continuing to next fallback") }
                        }
                    }
                }
            }
        }

        val modesSummary = triedModes.distinct().joinToString(" → ").ifBlank {
            playbook.orderedStrategies.joinToString(" → ") { it.shortLabel }
        }
        val detail = lastFailureReason?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        fail(tabId, "Could not enter $displayTarget on ${playbook.displayName} via $modesSummary$detail.")
    }

    /**
     * Ensures the active browser tab is on the provider's Games lobby URL (e.g., Football.com
     * `/ng/games`) whenever Search or lobby browsing requires it, then waits patiently for the
     * full browser load + DOM readiness + calm human settle pause.
     */
    private suspend fun ensureOnGamesLobbyAndReady(
        tabId: String,
        playbook: ProviderPlaybook,
        currentUrl: String
    ): String {
        var resolvedUrl = tabPageController?.getCurrentUrl(tabId)?.takeIf { it.isNotBlank() } ?: currentUrl
        val targetGamesUrl = playbook.gamesLobbyUrl
        if (tabPageController != null && !targetGamesUrl.isNullOrBlank() && !playbook.isOnGamesLobbyUrl(resolvedUrl)) {
            _bannerState.value = VisionNavBannerState(
                tabId = tabId,
                isRunning = true,
                message = "Opening ${playbook.displayName} Games tab..."
            )
            tabPageController.loadUrl(tabId, targetGamesUrl)
            awaitBrowserLoadComplete(tabId, pace.pageLoadTimeoutMs)
            resolvedUrl = tabPageController.getCurrentUrl(tabId)?.takeIf { it.isNotBlank() } ?: targetGamesUrl
        } else if (tabPageController != null) {
            awaitBrowserLoadComplete(tabId, pace.pageLoadTimeoutMs)
            resolvedUrl = tabPageController.getCurrentUrl(tabId)?.takeIf { it.isNotBlank() } ?: resolvedUrl
        }

        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "Waiting for ${playbook.displayName} page to finish loading..."
        )
        awaitDomPageReady(tabId, pace.pageReadyMaxWaitMs)
        delay(pace.pageSettlePauseMs)
        return resolvedUrl
    }

    private suspend fun awaitBrowserLoadComplete(tabId: String, timeoutMs: Long) {
        val controller = tabPageController ?: return
        val start = nowProvider()
        var sawLoading = false
        while (nowProvider() - start < timeoutMs) {
            val loading = controller.isTabLoading(tabId)
            val progress = controller.getLoadingProgress(tabId)
            if (loading) {
                sawLoading = true
            } else if (progress >= 100 || sawLoading || nowProvider() - start >= minOf(1_500L, timeoutMs)) {
                return
            }
            delay(minOf(220L, timeoutMs.coerceAtLeast(10L)))
        }
    }

    /**
     * Queries the WebExtension (`CHECK_PAGE_READY`) until `document.readyState === "complete"`,
     * no blocking spinners are visible, and DOM mutations have settled. Gracefully returns if the
     * bridge does not emit a response within [pace.pageReadyProbeWindowMs] (e.g. unit test fakes).
     */
    private suspend fun awaitDomPageReady(
        tabId: String,
        maxWaitMs: Long,
        requireNotLoading: Boolean = true
    ): GameEvent.PageReadyStatus? {
        val start = nowProvider()
        var lastStatus: GameEvent.PageReadyStatus? = null
        var receivedAnyReply = false
        while (nowProvider() - start < maxWaitMs) {
            val sent = bridgeClient.sendCommand(
                GameCommand(tabId = tabId, command = "CHECK_PAGE_READY")
            )
            if (!sent) return lastStatus

            val reply = withTimeoutOrNull(pace.pageReadyProbeWindowMs) {
                bridgeClient.incomingEvents
                    .filter { it.tabId == tabId && it is GameEvent.PageReadyStatus }
                    .firstOrNull() as? GameEvent.PageReadyStatus
            }
            if (reply != null) {
                receivedAnyReply = true
                lastStatus = reply
                val readyOk = if (requireNotLoading) {
                    reply.ready || (reply.readyState == "complete" && !reply.hasBlockingSpinner && reply.domSettled)
                } else {
                    !reply.hasBlockingSpinner && reply.domSettled
                }
                if (readyOk) return reply
            } else if (!receivedAnyReply) {
                // Bridge does not implement/reply to CHECK_PAGE_READY in this environment — don't stall
                return null
            }
            delay(minOf(380L, maxWaitMs.coerceAtLeast(10L)))
        }
        return lastStatus
    }

    private suspend fun findSearchBoxAnchor(providerId: String): DomLobbyFingerprintEntity? {
        return fingerprintStore.getFingerprint(providerId, ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX)
    }

    private suspend fun executeSearchTapAndType(
        tabId: String,
        playbookDisplayName: String,
        stepPrefix: String,
        exactQuery: String,
        searchAnchor: DomLobbyFingerprintEntity,
        searchCoords: Pair<Int, Int>,
        firstResultCoords: Pair<Int, Int>,
        settleMs: Long
    ): Boolean {
        // 1. Calmly click inside the calibrated Search Box
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "$stepPrefix Clicking Search Box on $playbookDisplayName..."
        )
        val tappedSearch = frameCapturer.dispatchNativeTap(searchCoords.first, searchCoords.second)
        if (!tappedSearch) {
            val domTapFallback = bridgeClient.sendCommand(
                GameCommand(
                    tabId = tabId,
                    command = "TAP_LEARNED_FINGERPRINT",
                    cssSelector = searchAnchor.cssSelector,
                    xNorm = searchCoords.first,
                    yNorm = searchCoords.second
                )
            )
            if (!domTapFallback) return false
        }

        // Wait naturally for search input / search drawer to open & focus
        delay(minOf(pace.afterTapSearchPauseMs, settleMs.coerceAtLeast(15L)))

        // 2. Type the exact game name character-by-character with human rhythm
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "$stepPrefix Typing \"$exactQuery\"..."
        )
        val domTypeSent = bridgeClient.sendCommand(
            GameCommand(
                tabId = tabId,
                command = "TYPE_SEARCH_QUERY",
                cssSelector = searchAnchor.cssSelector,
                xNorm = searchCoords.first,
                yNorm = searchCoords.second,
                textToType = exactQuery,
                humanPace = pace.humanTypingEnabled,
                charDelayMs = pace.charDelayMs
            )
        )
        var typedViaDom = false
        if (domTypeSent) {
            val typingBudgetMs = pace.typingWaitBaseMs + (exactQuery.length.toLong() * pace.typingPerCharBudgetMs)
            val confirm = withTimeoutOrNull(typingBudgetMs) {
                bridgeClient.incomingEvents
                    .filter { it.tabId == tabId && it is GameEvent.FingerprintTapResult }
                    .firstOrNull() as? GameEvent.FingerprintTapResult
            }
            typedViaDom = confirm?.found == true
        }
        // Channel 2: Human-paced Android native KeyEvent fallback if DOM input wasn't reachable
        if (!typedViaDom) {
            val nativeTyped = frameCapturer.dispatchNativeText(exactQuery, submitEnter = true)
            if (!nativeTyped && !domTypeSent) return false
        }

        // 3. Wait for live search results to finish loading and settle
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "$stepPrefix Waiting for \"$exactQuery\" results to load..."
        )
        delay(settleMs)
        awaitDomPageReady(tabId, pace.resultsReadyMaxWaitMs, requireNotLoading = false)

        // 4. Calmly click the calibrated First Result
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "$stepPrefix Opening \"$exactQuery\" (First Result)..."
        )
        val tappedFirstNative = frameCapturer.dispatchNativeTap(firstResultCoords.first, firstResultCoords.second)
        if (!tappedFirstNative) {
            bridgeClient.sendCommand(
                GameCommand(
                    tabId = tabId,
                    command = "TAP_LEARNED_FINGERPRINT",
                    xNorm = firstResultCoords.first,
                    yNorm = firstResultCoords.second
                )
            )
        }
        return true
    }

    private suspend fun runVisionEscalation(
        tabId: String,
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        isAutoDiscovery: Boolean,
        displayTarget: String,
        stepPrefix: String = "[AI Vision]"
    ): VisionNavResult {
        var lastCapturedFingerprint: GameEvent.VisionFingerprintCaptured? = null
        var discoveredGameName: String? = null

        for (stepIndex in 0 until maxVisionSteps) {
            _bannerState.value = VisionNavBannerState(
                tabId = tabId,
                isRunning = true,
                message = if (isAutoDiscovery) {
                    "$stepPrefix Scanning lobby (step ${stepIndex + 1}/$maxVisionSteps)..."
                } else {
                    "$stepPrefix Locating $displayTarget (step ${stepIndex + 1}/$maxVisionSteps)..."
                }
            )

            val jpeg = frameCapturer.captureCompressedJpeg()
                ?: return fail(tabId, "Browser screen is still rendering. Wait a moment or use Calibrator.")

            val actionResult = visionApiClient.requestVisionStep(
                screenshotJpeg = jpeg,
                targetGame = gameId,
                providerId = providerId,
                stepIndex = stepIndex
            )
            val visionAction = actionResult.getOrElse { err ->
                return fail(tabId, err.message ?: "Vision agent request failed")
            }

            if (!visionAction.selectedGameName.isNullOrBlank()) {
                discoveredGameName = visionAction.selectedGameName.trim()
            }
            val effectiveGameId = discoveredGameName
                ?.let { normalizeGameId(it) }
                ?: normalizeGameId(gameId)

            when (visionAction.action.uppercase()) {
                "GAME_READY" -> {
                    saveFingerprintIfCaptured(providerId, effectiveGameId, lobbyUrl, lastCapturedFingerprint)
                    _bannerState.value = null
                    return VisionNavResult.Success(
                        usedVision = true,
                        iframeUrl = null,
                        selectedGameName = discoveredGameName
                    )
                }

                "ABORT_NEEDS_USER" -> {
                    val blocker = visionAction.detectedBlocker?.uppercase() ?: "USER_ACTION_REQUIRED"
                    val reason = visionAction.reason.ifBlank { "Manual login or CAPTCHA verification required" }
                    _bannerState.value = VisionNavBannerState(
                        tabId = tabId,
                        isRunning = false,
                        needsUserIntervention = true,
                        blocker = blocker,
                        message = "Action Required: $reason"
                    )
                    onUserInterventionRequired(tabId, blocker, reason)
                    return VisionNavResult.NeedsUserIntervention(blocker = blocker, reason = reason)
                }

                "TAP" -> {
                    _bannerState.value = VisionNavBannerState(
                        tabId = tabId,
                        isRunning = true,
                        message = discoveredGameName?.let { "Entering $it..." }
                            ?: visionAction.reason.ifBlank { "Tapping lobby element..." }
                    )
                    bridgeClient.sendCommand(
                        GameCommand(
                            tabId = tabId,
                            command = "VISION_POINT_ACTION",
                            visionAction = "TAP",
                            xNorm = visionAction.xNorm,
                            yNorm = visionAction.yNorm
                        )
                    )
                    val captured = awaitVisionFingerprintOrIframe(tabId, stepSettleDelayMs)
                    if (captured.capturedFingerprint != null) {
                        lastCapturedFingerprint = captured.capturedFingerprint
                        if (discoveredGameName.isNullOrBlank() && captured.capturedFingerprint.textMatch.isNotBlank()) {
                            discoveredGameName = captured.capturedFingerprint.textMatch.trim()
                        }
                    }
                    if (captured.iframeDetected != null) {
                        val finalGameId = discoveredGameName
                            ?.let { normalizeGameId(it) }
                            ?: effectiveGameId
                        saveFingerprintIfCaptured(providerId, finalGameId, lobbyUrl, lastCapturedFingerprint)
                        _bannerState.value = null
                        return VisionNavResult.Success(
                            usedVision = true,
                            iframeUrl = captured.iframeDetected.iframeUrl,
                            selectedGameName = discoveredGameName
                        )
                    }
                }

                "SCROLL" -> {
                    bridgeClient.sendCommand(
                        GameCommand(
                            tabId = tabId,
                            command = "VISION_POINT_ACTION",
                            visionAction = "SCROLL",
                            scrollDirection = visionAction.scrollDirection ?: "DOWN"
                        )
                    )
                    delay(stepSettleDelayMs)
                }

                "TYPE" -> {
                    bridgeClient.sendCommand(
                        GameCommand(
                            tabId = tabId,
                            command = "VISION_POINT_ACTION",
                            visionAction = "TYPE",
                            xNorm = visionAction.xNorm,
                            yNorm = visionAction.yNorm,
                            textToType = visionAction.textToType.orEmpty()
                        )
                    )
                    delay(stepSettleDelayMs)
                }

                else -> {
                    delay(stepSettleDelayMs)
                }
            }
        }

        return fail(tabId, "Could not locate $displayTarget within $maxVisionSteps steps. Try calibrating Search Box & First Result.")
    }

    private suspend fun saveFingerprintDirect(
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        cssSelector: String,
        textMatch: String,
        xNorm: Int,
        yNorm: Int
    ) {
        if (cssSelector.isBlank() && textMatch.isBlank()) return
        val cleanBase = stripEncodedCoords(lobbyUrl)
        val encodedPattern = if (xNorm > 0 || yNorm > 0) "$cleanBase#v2&xy=$xNorm,$yNorm" else cleanBase
        fingerprintStore.upsert(
            DomLobbyFingerprintEntity(
                providerId = providerId,
                gameId = gameId,
                lobbyUrlPattern = encodedPattern,
                cssSelector = cssSelector,
                textMatch = textMatch,
                successCount = 1,
                lastVerifiedAt = nowProvider()
            )
        )
    }

    private suspend fun saveFingerprintIfCaptured(
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        captured: GameEvent.VisionFingerprintCaptured?
    ) {
        if (captured == null) return
        saveFingerprintDirect(
            providerId = providerId,
            gameId = gameId,
            lobbyUrl = lobbyUrl,
            cssSelector = captured.cssSelector,
            textMatch = captured.textMatch,
            xNorm = captured.xNorm,
            yNorm = captured.yNorm
        )
    }

    private suspend fun awaitGameEnteredUrl(tabId: String, timeoutMs: Long): String? {
        val event = withTimeoutOrNull(timeoutMs) {
            bridgeClient.incomingEvents
                .filter { ev ->
                    ev.tabId == tabId && (
                        ev is GameEvent.IframeDetected ||
                            (ev is GameEvent.TelemetryUpdate && ev.detectedGame)
                        )
                }
                .firstOrNull()
        }
        return when (event) {
            is GameEvent.IframeDetected -> event.iframeUrl
            is GameEvent.TelemetryUpdate -> event.frameUrl?.takeIf { it.isNotBlank() } ?: "game://active"
            else -> null
        }
    }

    private data class DomNavObservation(
        val domResult: GameEvent.DomLobbyNavResult? = null,
        val iframeDetected: GameEvent.IframeDetected? = null
    )

    private suspend fun awaitDomLobbyNavOrIframe(tabId: String, timeoutMs: Long): DomNavObservation {
        var domRes: GameEvent.DomLobbyNavResult? = null
        var iframe: GameEvent.IframeDetected? = null
        withTimeoutOrNull(timeoutMs) {
            try {
                bridgeClient.incomingEvents.collect { ev ->
                    if (ev.tabId != tabId) return@collect
                    when (ev) {
                        is GameEvent.DomLobbyNavResult -> {
                            domRes = ev
                            if (!ev.found) {
                                throw FoundDomNavDone()
                            } else {
                                val chosen = ev.matchedGame.ifBlank { ev.textMatch.ifBlank { "crash game" } }
                                _bannerState.value = VisionNavBannerState(
                                    tabId = tabId,
                                    isRunning = true,
                                    message = "Entering $chosen..."
                                )
                            }
                        }
                        is GameEvent.IframeDetected -> {
                            iframe = ev
                            throw FoundIframeAbort()
                        }
                        else -> Unit
                    }
                }
            } catch (_: FoundDomNavDone) {
                // DOM navigator completed
            } catch (_: FoundIframeAbort) {
                // Game iframe already attached
            }
        }
        return DomNavObservation(domResult = domRes, iframeDetected = iframe)
    }

    private data class StepObservation(
        val capturedFingerprint: GameEvent.VisionFingerprintCaptured? = null,
        val iframeDetected: GameEvent.IframeDetected? = null
    )

    private suspend fun awaitVisionFingerprintOrIframe(tabId: String, timeoutMs: Long): StepObservation {
        var fp: GameEvent.VisionFingerprintCaptured? = null
        var iframe: GameEvent.IframeDetected? = null
        withTimeoutOrNull(timeoutMs) {
            try {
                bridgeClient.incomingEvents.collect { ev ->
                    if (ev.tabId != tabId) return@collect
                    when (ev) {
                        is GameEvent.VisionFingerprintCaptured -> fp = ev
                        is GameEvent.IframeDetected -> {
                            iframe = ev
                            throw FoundIframeAbort()
                        }
                        else -> Unit
                    }
                }
            } catch (_: FoundIframeAbort) {
                // Iframe attached — exit collection cleanly
            }
        }
        return StepObservation(capturedFingerprint = fp, iframeDetected = iframe)
    }

    private class FoundIframeAbort : Exception()
    private class FoundDomNavDone : Exception()

    private fun fail(tabId: String, message: String): VisionNavResult.Failed {
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = false,
            needsUserIntervention = false,
            message = message
        )
        return VisionNavResult.Failed(message)
    }

    companion object {
        private const val TAG = "TerBetVisionNav"
        val DEFAULT_PRIORITY_GAME_IDS = listOf("AVIATOR", "SUPER_HERO", "SUPER_JET")
        val AUTO_DISCOVERY_TARGETS = setOf(
            "AUTO_CRASH",
            "AUTO",
            "CRASH",
            "BEST_CRASH_GAME",
            "LOBBY"
        )

        fun normalizeGameId(raw: String): String =
            ProviderPlaybookRegistry.normalizeGameId(raw)

        fun prettyGameTitle(gameId: String): String {
            return when (normalizeGameId(gameId)) {
                ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX,
                "SEARCH_INPUT" -> "Search Box"
                ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT -> "First Search Result"
                ProviderPlaybookRegistry.ANCHOR_CRASH_MENU -> "Crash Category Menu"
                else -> ProviderPlaybookRegistry.resolveDisplayName(gameId)
            }
        }

        fun stripEncodedCoords(pattern: String): String =
            pattern.substringBefore("#v2&xy=").substringBefore("#xy=")

        fun parseEncodedCoords(pattern: String): Pair<Int, Int>? {
            val v2Idx = pattern.indexOf("#v2&xy=")
            val rawCoords = when {
                v2Idx >= 0 -> pattern.substring(v2Idx + 7)
                pattern.indexOf("#xy=") >= 0 -> pattern.substring(pattern.indexOf("#xy=") + 4)
                else -> return null
            }
            val parts = rawCoords.split(",")
            if (parts.size != 2) return null
            val x = parts[0].trim().toIntOrNull() ?: return null
            val y = parts[1].trim().toIntOrNull() ?: return null
            return x.coerceIn(0, 1000) to y.coerceIn(0, 1000)
        }
    }
}
