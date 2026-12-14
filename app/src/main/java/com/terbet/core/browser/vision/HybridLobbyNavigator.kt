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
}

/**
 * Bridge interface between [HybridLobbyNavigator] and the live GeckoView WebExtension session.
 */
interface LobbyBridgeClient {
    val incomingEvents: Flow<GameEvent>
    fun sendCommand(command: GameCommand): Boolean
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
 * 3-Tier Hybrid Lobby Navigator:
 *
 * 1. **Tier 1 — $0 Calibrated / Learned DOM Tap (<300ms):**
 *    Replays saved CSS selector, text match, and calibrated coordinates from Room `dom_lobby_fingerprints`.
 * 2. **Tier 2 — $0 Deterministic DOM Category & Search Navigator (~1.5s):**
 *    Navigates Football.com's Category dropdown -> `Crash` -> closes menu -> taps priority crash game
 *    (`Aviator` -> `Super Hero` -> `Super Jet`), with automatic `Search games` fallback — zero LLM tokens!
 * 3. **Tier 3 — Gemini 3.8 Flash Vision Escalation (Automatic Self-Healing Fallback):**
 *    Captures hardware-verified non-blank screenshots via `PixelCopy`/`capturePixels()`, calls
 *    direct Gemini 3.8 Flash Vision, and auto-caches the discovered DOM fingerprint for future Tier 1 hits.
 */
class HybridLobbyNavigator(
    private val fingerprintStore: FingerprintStore,
    private val bridgeClient: LobbyBridgeClient,
    private val visionApiClient: VisionApiClient,
    private val frameCapturer: FrameCaptureProvider,
    private val onUserInterventionRequired: (tabId: String, blocker: String, reason: String) -> Unit = { _, _, _ -> },
    private val localCacheWaitMs: Long = 6_000L,
    private val domNavWaitMs: Long = 5_000L,
    private val stepSettleDelayMs: Long = 1_800L,
    private val maxVisionSteps: Int = 6,
    private val searchSettleOverrideMs: Long? = null,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {

    private val _bannerState = MutableStateFlow<VisionNavBannerState?>(null)
    val bannerState: StateFlow<VisionNavBannerState?> = _bannerState.asStateFlow()

    fun dismissBanner() {
        _bannerState.value = null
    }

    /**
     * Saves a user-calibrated element directly into the Room fingerprint store so future launches
     * tap it instantaneously with zero LLM calls.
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
        val cleanBase = lobbyUrl.substringBefore("#xy=")
        val encodedPattern = "$cleanBase#xy=${xNorm.coerceIn(0, 1000)},${yNorm.coerceIn(0, 1000)}"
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
     * Live-tests the calibrated Search Box -> Type Exact Game Name -> Tap First Result workflow
     * directly from the Spatial Calibrator without blocking on an iframe timeout.
     */
    suspend fun testCalibratedSearchFlow(
        tabId: String,
        providerId: String,
        targetGameId: String,
        lobbyUrl: String
    ): SearchTestOutcome {
        val playbook = ProviderPlaybookRegistry.resolvePlaybook(providerId, lobbyUrl)
        val searchAnchor = findSearchBoxAnchor(providerId)
            ?: return SearchTestOutcome(false, "Calibrate SEARCH_BOX first before testing search")
        val firstResultAnchor = fingerprintStore.getFingerprint(providerId, ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT)
            ?: return SearchTestOutcome(false, "Calibrate SEARCH_FIRST_RESULT first before testing search")
        val searchCoords = parseEncodedCoords(searchAnchor.lobbyUrlPattern)
            ?: return SearchTestOutcome(false, "SEARCH_BOX is missing spatial coordinates — re-tap and Save Spot")
        val firstResultCoords = parseEncodedCoords(firstResultAnchor.lobbyUrlPattern)
            ?: return SearchTestOutcome(false, "SEARCH_FIRST_RESULT is missing spatial coordinates — re-tap and Save Spot")

        val exactQuery = ProviderPlaybookRegistry.resolveExactSearchQuery(targetGameId)
        val ok = executeSearchTapAndType(
            tabId = tabId,
            exactQuery = exactQuery,
            searchAnchor = searchAnchor,
            searchCoords = searchCoords,
            firstResultCoords = firstResultCoords,
            settleMs = searchSettleOverrideMs ?: playbook.searchSettleMs
        )
        return if (ok) {
            SearchTestOutcome(true, "Searched \"$exactQuery\" and tapped First Result on ${playbook.displayName}")
        } else {
            SearchTestOutcome(false, "Could not dispatch search taps — keep webpage visible and retry")
        }
    }

    suspend fun navigateToGame(
        tabId: String,
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        preferredCrashGames: List<String> = DEFAULT_PRIORITY_GAME_IDS
    ): VisionNavResult {
        val playbook = ProviderPlaybookRegistry.resolvePlaybook(providerId, lobbyUrl)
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

        // Execute the active environment's ordered playbook (e.g. Football.com Search-First vs Bet9ja Direct/Menu)
        for (strategy in playbook.orderedStrategies) {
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
                        val searchCandidates = if (isAutoDiscovery) priorityGameIds.take(3) else listOf(priorityGameIds.first())
                        for (candidateId in searchCandidates) {
                            val exactQuery = ProviderPlaybookRegistry.resolveExactSearchQuery(candidateId)
                            _bannerState.value = VisionNavBannerState(
                                tabId = tabId,
                                isRunning = true,
                                message = "Searching \"$exactQuery\" (${playbook.displayName})..."
                            )
                            val executed = executeSearchTapAndType(
                                tabId = tabId,
                                exactQuery = exactQuery,
                                searchAnchor = searchAnchor,
                                searchCoords = searchCoords,
                                firstResultCoords = firstResultCoords,
                                settleMs = searchSettleOverrideMs ?: playbook.searchSettleMs
                            )
                            if (executed) {
                                val attached = awaitIframeDetected(tabId, localCacheWaitMs)
                                if (attached != null) {
                                    fingerprintStore.incrementSuccess(providerId, searchAnchor.gameId, nowProvider())
                                    fingerprintStore.incrementSuccess(providerId, firstResultAnchor.gameId, nowProvider())
                                    _bannerState.value = null
                                    runCatching { Log.i(TAG, "Calibrated Search-First entered $exactQuery on $providerId") }
                                    return VisionNavResult.Success(
                                        usedVision = false,
                                        iframeUrl = attached.iframeUrl,
                                        selectedGameName = exactQuery
                                    )
                                }
                            }
                            runCatching { Log.w(TAG, "Calibrated Search-First did not attach iframe for $exactQuery on $providerId") }
                        }
                    }
                }

                LobbyNavStrategy.CALIBRATED_DIRECT_SPOT -> {
                    val cacheCandidates = if (isAutoDiscovery) priorityGameIds else listOf(priorityGameIds.first())
                    for (candidateId in cacheCandidates) {
                        val cached = fingerprintStore.getFingerprint(providerId, candidateId) ?: continue
                        val candidateTitle = cached.textMatch.ifBlank { ProviderPlaybookRegistry.resolveDisplayName(candidateId) }
                        _bannerState.value = VisionNavBannerState(
                            tabId = tabId,
                            isRunning = true,
                            message = "Opening $candidateTitle via saved spot..."
                        )
                        val coords = parseEncodedCoords(cached.lobbyUrlPattern)
                        var attachedEvent: GameEvent.IframeDetected? = null
                        if (cached.cssSelector.isNotBlank() || cached.textMatch.isNotBlank()) {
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
                                attachedEvent = awaitIframeDetected(
                                    tabId,
                                    if (coords != null) minOf(localCacheWaitMs, 2_500L) else localCacheWaitMs
                                )
                            }
                        }
                        if (attachedEvent == null && coords != null) {
                            val tappedNative = frameCapturer.dispatchNativeTap(coords.first, coords.second)
                            if (tappedNative) {
                                attachedEvent = awaitIframeDetected(tabId, localCacheWaitMs)
                            }
                        }
                        if (attachedEvent != null) {
                            fingerprintStore.incrementSuccess(providerId, candidateId, nowProvider())
                            _bannerState.value = null
                            runCatching { Log.i(TAG, "Direct calibrated shortcut attached $candidateId on $providerId") }
                            return VisionNavResult.Success(
                                usedVision = false,
                                iframeUrl = attachedEvent.iframeUrl,
                                selectedGameName = candidateTitle
                            )
                        }
                        runCatching { Log.w(TAG, "Direct calibrated spot stale for $providerId/$candidateId") }
                    }
                }

                LobbyNavStrategy.DOM_NAVIGATOR -> {
                    _bannerState.value = VisionNavBannerState(
                        tabId = tabId,
                        isRunning = true,
                        message = "DOM Navigator finding $displayTarget (${playbook.displayName})..."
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
                        val domOutcome = awaitDomLobbyNavOrIframe(tabId, domNavWaitMs + localCacheWaitMs)
                        val matchedLabel = domOutcome.domResult?.matchedGame?.takeIf { it.isNotBlank() }
                            ?: domOutcome.domResult?.textMatch?.takeIf { it.isNotBlank() }

                        if (domOutcome.iframeDetected != null) {
                            val finalGameName = matchedLabel ?: priorityGameLabels.first()
                            val finalGameId = normalizeGameId(finalGameName)
                            domOutcome.domResult?.takeIf { it.found }?.let { res ->
                                saveFingerprintDirect(
                                    providerId = providerId,
                                    gameId = finalGameId,
                                    lobbyUrl = lobbyUrl,
                                    cssSelector = res.cssSelector,
                                    textMatch = res.textMatch.ifBlank { finalGameName },
                                    xNorm = res.xNorm,
                                    yNorm = res.yNorm
                                )
                            }
                            _bannerState.value = null
                            return VisionNavResult.Success(
                                usedVision = false,
                                iframeUrl = domOutcome.iframeDetected.iframeUrl,
                                selectedGameName = finalGameName
                            )
                        }
                    }
                }

                LobbyNavStrategy.GEMINI_VISION -> {
                    return runVisionEscalation(
                        tabId = tabId,
                        providerId = providerId,
                        gameId = gameId,
                        lobbyUrl = lobbyUrl,
                        isAutoDiscovery = isAutoDiscovery,
                        displayTarget = displayTarget
                    )
                }
            }
        }

        return fail(tabId, "Could not enter $displayTarget on ${playbook.displayName}. Tap Calibrator to verify spots.")
    }

    private suspend fun findSearchBoxAnchor(providerId: String): DomLobbyFingerprintEntity? {
        return fingerprintStore.getFingerprint(providerId, ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX)
            ?: fingerprintStore.getFingerprint(providerId, ProviderPlaybookRegistry.ANCHOR_LEGACY_SEARCH_GAMES)
    }

    private suspend fun executeSearchTapAndType(
        tabId: String,
        exactQuery: String,
        searchAnchor: DomLobbyFingerprintEntity,
        searchCoords: Pair<Int, Int>,
        firstResultCoords: Pair<Int, Int>,
        settleMs: Long
    ): Boolean {
        val tappedSearch = frameCapturer.dispatchNativeTap(searchCoords.first, searchCoords.second)
        if (!tappedSearch) return false
        delay(minOf(350L, settleMs.coerceAtLeast(50L)))

        // Channel 1: SPA-safe DOM search input setter + Enter
        val domTypeSent = bridgeClient.sendCommand(
            GameCommand(
                tabId = tabId,
                command = "TYPE_SEARCH_QUERY",
                cssSelector = searchAnchor.cssSelector,
                xNorm = searchCoords.first,
                yNorm = searchCoords.second,
                textToType = exactQuery
            )
        )
        var typedViaDom = false
        if (domTypeSent) {
            val confirm = withTimeoutOrNull(minOf(750L, settleMs.coerceAtLeast(100L))) {
                bridgeClient.incomingEvents
                    .filter { it.tabId == tabId && it is GameEvent.FingerprintTapResult }
                    .firstOrNull() as? GameEvent.FingerprintTapResult
            }
            typedViaDom = confirm?.found == true
        }
        // Channel 2: Automatic Android native KeyEvent typing fallback if DOM input wasn't reachable
        if (!typedViaDom) {
            frameCapturer.dispatchNativeText(exactQuery, submitEnter = true)
        }

        delay(settleMs)
        _bannerState.value = VisionNavBannerState(
            tabId = tabId,
            isRunning = true,
            message = "Opening \"$exactQuery\" (first search result)..."
        )
        return frameCapturer.dispatchNativeTap(firstResultCoords.first, firstResultCoords.second)
    }

    private suspend fun runVisionEscalation(
        tabId: String,
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        isAutoDiscovery: Boolean,
        displayTarget: String
    ): VisionNavResult {
        // -------------------------------------------------------------------------
        // TIER 3: Direct Gemini 3.8 Flash Vision Escalation (up to 6 steps)
        // -------------------------------------------------------------------------
        var lastCapturedFingerprint: GameEvent.VisionFingerprintCaptured? = null
        var discoveredGameName: String? = null

        for (stepIndex in 0 until maxVisionSteps) {
            _bannerState.value = VisionNavBannerState(
                tabId = tabId,
                isRunning = true,
                message = if (isAutoDiscovery) {
                    "Gemini Vision scanning lobby (step ${stepIndex + 1}/$maxVisionSteps)..."
                } else {
                    "Gemini Vision locating $displayTarget (step ${stepIndex + 1}/$maxVisionSteps)..."
                }
            )

            val jpeg = frameCapturer.captureCompressedJpeg()
                ?: return fail(tabId, "Browser screen is still rendering. Wait a moment or tap Calibrate.")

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
                    // WAIT or transient loading frame
                    delay(stepSettleDelayMs)
                }
            }
        }

        return fail(tabId, "Could not locate $displayTarget within $maxVisionSteps steps. Try tapping Calibrate once.")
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
        val cleanBase = lobbyUrl.substringBefore("#xy=")
        val encodedPattern = if (xNorm > 0 || yNorm > 0) "$cleanBase#xy=$xNorm,$yNorm" else cleanBase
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

    private suspend fun awaitIframeDetected(tabId: String, timeoutMs: Long): GameEvent.IframeDetected? {
        return withTimeoutOrNull(timeoutMs) {
            bridgeClient.incomingEvents
                .filter { it is GameEvent.IframeDetected && it.tabId == tabId }
                .firstOrNull() as? GameEvent.IframeDetected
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
                ProviderPlaybookRegistry.ANCHOR_LEGACY_SEARCH_GAMES,
                "SEARCH_INPUT" -> "Search Box"
                ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT -> "First Search Result"
                ProviderPlaybookRegistry.ANCHOR_CRASH_MENU -> "Crash Category Menu"
                else -> ProviderPlaybookRegistry.resolveDisplayName(gameId)
            }
        }

        fun parseEncodedCoords(pattern: String): Pair<Int, Int>? {
            val idx = pattern.indexOf("#xy=")
            if (idx < 0) return null
            val parts = pattern.substring(idx + 4).split(",")
            if (parts.size != 2) return null
            val x = parts[0].trim().toIntOrNull() ?: return null
            val y = parts[1].trim().toIntOrNull() ?: return null
            return x.coerceIn(0, 1000) to y.coerceIn(0, 1000)
        }
    }
}
