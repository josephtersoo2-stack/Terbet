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
 * Storage contract for learned DOM lobby fingerprints, enabling zero-token replay and easy testing.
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
 * Hybrid Vision + DOM Fingerprint Lobby Navigator (Task 6D.5).
 *
 * Execution Flow:
 * 1. **$0 Local Cache Check:** Look up `(providerId, gameId)` in Room `dom_lobby_fingerprints`
 *    (skipped when `gameId` is `AUTO_CRASH`/`LOBBY` so Vision inspects live crash games first).
 *    If present, send `TAP_LEARNED_FINGERPRINT` and wait up to [localCacheWaitMs] (6s) for
 *    [GameEvent.IframeDetected]. On success, increment `successCount` and return with zero LLM tokens!
 * 2. **Vision Escalation (First-Time / Auto-Crash / Self-Heal):** Capture compressed JPEG (`<= 400KB`),
 *    call `POST /terbet-api/v1/agent/vision/` up to [maxVisionSteps] (6) steps, dispatch
 *    `VISION_POINT_ACTION`, and cache the DOM fingerprint returned by `VISION_FINGERPRINT_CAPTURED`
 *    once the crash game iframe attaches.
 * 3. **Blocker Detection:** If the Vision model reports `ABORT_NEEDS_USER` (`LOGIN_REQUIRED` / `CAPTCHA`),
 *    immediately pause and emit a user-intervention banner + notification callback.
 */
class HybridLobbyNavigator(
    private val fingerprintStore: FingerprintStore,
    private val bridgeClient: LobbyBridgeClient,
    private val visionApiClient: VisionApiClient,
    private val frameCapturer: FrameCaptureProvider,
    private val onUserInterventionRequired: (tabId: String, blocker: String, reason: String) -> Unit = { _, _, _ -> },
    private val localCacheWaitMs: Long = 6_000L,
    private val stepSettleDelayMs: Long = 1_800L,
    private val maxVisionSteps: Int = 6,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {

    private val _bannerState = MutableStateFlow<VisionNavBannerState?>(null)
    val bannerState: StateFlow<VisionNavBannerState?> = _bannerState.asStateFlow()

    fun dismissBanner() {
        _bannerState.value = null
    }

    suspend fun navigateToGame(
        tabId: String,
        providerId: String,
        gameId: String,
        lobbyUrl: String
    ): VisionNavResult {
        val isAutoDiscovery = gameId.uppercase() in AUTO_DISCOVERY_TARGETS
        val displayTarget = if (isAutoDiscovery) "best crash game" else gameId

        // Step 1: $0 Local Cache Check (for specific named games)
        if (!isAutoDiscovery) {
            _bannerState.value = VisionNavBannerState(
                tabId = tabId,
                isRunning = true,
                message = "Checking learned DOM shortcut for $displayTarget..."
            )
            val cached = fingerprintStore.getFingerprint(providerId, gameId)
            if (cached != null) {
                val sent = bridgeClient.sendCommand(
                    GameCommand(
                        tabId = tabId,
                        command = "TAP_LEARNED_FINGERPRINT",
                        cssSelector = cached.cssSelector,
                        textMatch = cached.textMatch
                    )
                )
                if (sent) {
                    val iframeEvent = awaitIframeDetected(tabId, localCacheWaitMs)
                    if (iframeEvent != null) {
                        fingerprintStore.incrementSuccess(providerId, gameId, nowProvider())
                        _bannerState.value = null
                        runCatching { Log.i(TAG, "Zero-token cached fingerprint attached $gameId on $providerId") }
                        return VisionNavResult.Success(
                            usedVision = false,
                            iframeUrl = iframeEvent.iframeUrl,
                            selectedGameName = cached.textMatch.ifBlank { gameId }
                        )
                    }
                }
                runCatching { Log.w(TAG, "Cached fingerprint stale for $providerId/$gameId — escalating to Vision") }
            }
        }

        // Step 2: Vision Escalation (up to 6 steps)
        var lastCapturedFingerprint: GameEvent.VisionFingerprintCaptured? = null
        var discoveredGameName: String? = null

        for (stepIndex in 0 until maxVisionSteps) {
            _bannerState.value = VisionNavBannerState(
                tabId = tabId,
                isRunning = true,
                message = if (isAutoDiscovery) {
                    "AI Vision scanning crash games lobby (step ${stepIndex + 1}/$maxVisionSteps)..."
                } else {
                    "AI Vision locating $displayTarget (step ${stepIndex + 1}/$maxVisionSteps)..."
                }
            )

            val jpeg = frameCapturer.captureCompressedJpeg()
                ?: return fail(tabId, "Could not capture browser screenshot for Vision navigation")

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
                ?.uppercase()
                ?.replace(Regex("[^A-Z0-9]+"), "_")
                ?.trim('_')
                ?.takeIf { it.isNotBlank() }
                ?: gameId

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
                            ?.uppercase()
                            ?.replace(Regex("[^A-Z0-9]+"), "_")
                            ?.trim('_')
                            ?.takeIf { it.isNotBlank() }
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

        return fail(tabId, "Could not locate $displayTarget within $maxVisionSteps vision steps")
    }

    private suspend fun saveFingerprintIfCaptured(
        providerId: String,
        gameId: String,
        lobbyUrl: String,
        captured: GameEvent.VisionFingerprintCaptured?
    ) {
        if (captured == null) return
        if (captured.cssSelector.isBlank() && captured.textMatch.isBlank()) return
        fingerprintStore.upsert(
            DomLobbyFingerprintEntity(
                providerId = providerId,
                gameId = gameId,
                lobbyUrlPattern = lobbyUrl,
                cssSelector = captured.cssSelector,
                textMatch = captured.textMatch,
                successCount = 1,
                lastVerifiedAt = nowProvider()
            )
        )
    }

    private suspend fun awaitIframeDetected(tabId: String, timeoutMs: Long): GameEvent.IframeDetected? {
        return withTimeoutOrNull(timeoutMs) {
            bridgeClient.incomingEvents
                .filter { it is GameEvent.IframeDetected && it.tabId == tabId }
                .firstOrNull() as? GameEvent.IframeDetected
        }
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
        val AUTO_DISCOVERY_TARGETS = setOf(
            "AUTO_CRASH",
            "AUTO",
            "CRASH",
            "BEST_CRASH_GAME",
            "LOBBY"
        )
    }
}
