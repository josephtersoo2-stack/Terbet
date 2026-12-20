package com.terbet.core.model.browser

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal

@Serializable
sealed class GameEvent {
    abstract val tabId: String

    @Serializable
    @SerialName("IFRAME_DETECTED")
    data class IframeDetected(
        override val tabId: String = "session",
        val iframeUrl: String,
        val isIframe: Boolean = true,
        val detectedGameTitle: String? = null,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("TELEMETRY_UPDATE")
    data class TelemetryUpdate(
        override val tabId: String = "session",
        val phase: String, // "WAITING", "RUNNING", "CRASHED"
        val multiplier: Double = 1.0,
        val balance: Double? = null,
        val history: List<Double> = emptyList(),
        val frameUrl: String? = null,
        val isIframe: Boolean = false,
        val detectedGame: Boolean = false,
        val betPanelReady: Boolean = false,
        val detectedGameTitle: String? = null,
        val isReconnecting: Boolean = false,
        val isAbnormalGame: Boolean = false,
        val gameAlertMessage: String? = null,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("BET_SUBMITTED")
    data class BetSubmitted(
        override val tabId: String = "session",
        val panel: Int = 1,
        val stake: Double = 0.0,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("CASHOUT_SUBMITTED")
    data class CashoutSubmitted(
        override val tabId: String = "session",
        val panel: Int = 1,
        val multiplier: Double? = null,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("AUTO_BET_TOGGLED")
    data class AutoBetToggled(
        override val tabId: String = "session",
        val panel: Int = 1,
        val enabled: Boolean = false
    ) : GameEvent()

    @Serializable
    @SerialName("ONE_TAP_MODAL_CONFIRMED")
    data class OneTapModalConfirmed(
        override val tabId: String = "session",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("AUTOMATION_ERROR")
    data class AutomationError(
        override val tabId: String = "session",
        val code: String,
        val message: String
    ) : GameEvent()

    @Serializable
    @SerialName("DOM_SELF_TEST_RESULT")
    data class DomSelfTestResult(
        override val tabId: String = "session",
        val passed: Boolean = false,
        val missingKeys: List<String> = emptyList(),
        val frameUrl: String? = null,
        val isIframe: Boolean = false,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("HEARTBEAT")
    data class Heartbeat(
        override val tabId: String = "session",
        val isIframe: Boolean = false,
        val detectedGame: Boolean = false,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("FINGERPRINT_TAP_RESULT")
    data class FingerprintTapResult(
        override val tabId: String = "session",
        val found: Boolean = false,
        val selector: String? = null,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("VISION_FINGERPRINT_CAPTURED")
    data class VisionFingerprintCaptured(
        override val tabId: String = "session",
        val cssSelector: String = "",
        val textMatch: String = "",
        val xNorm: Int = 0,
        val yNorm: Int = 0,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("DOM_LOBBY_NAV_RESULT")
    data class DomLobbyNavResult(
        override val tabId: String = "session",
        val found: Boolean = false,
        val matchedGame: String = "",
        val cssSelector: String = "",
        val textMatch: String = "",
        val xNorm: Int = 0,
        val yNorm: Int = 0,
        val message: String = "",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("CALIBRATION_CAPTURED")
    data class CalibrationCaptured(
        override val tabId: String = "session",
        val targetKey: String = "",
        val cssSelector: String = "",
        val textMatch: String = "",
        val xNorm: Int = 0,
        val yNorm: Int = 0,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("PAGE_READY_STATUS")
    data class PageReadyStatus(
        override val tabId: String = "session",
        val ready: Boolean = false,
        val readyState: String = "loading",
        val hasBlockingSpinner: Boolean = false,
        val domSettled: Boolean = false,
        val url: String = "",
        val searchInputFocused: Boolean = false,
        val searchResultsCount: Int = 0,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("GAME_UI_CONFIGURED")
    data class GameUiConfigured(
        override val tabId: String = "session",
        val panel: Int = 1,
        val profileId: String = "universal_heuristic",
        val profileLabel: String = "Universal Auto",
        val autoTabActive: Boolean = false,
        val autoBetDisabled: Boolean = true,
        val autoCashoutEnabled: Boolean = false,
        val configuredOdds: Double? = null,
        val configuredStake: Double? = null,
        val ready: Boolean = false,
        val message: String = "",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("BET_ABORTED_LATE")
    data class BetAbortedLate(
        override val tabId: String = "session",
        val panel: Int = 1,
        val stake: Double = 0.0,
        val reason: String = "Round started before entry completed",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("STALE_CONNECTION_DETECTED")
    data class StaleConnectionDetected(
        override val tabId: String = "session",
        val reason: String = "CONNECTION_OVERLAY", // "CONNECTION_OVERLAY" | "MULTIPLIER_FROZEN"
        val durationMs: Long = 0L,
        val frameUrl: String? = null,
        val isIframe: Boolean = false,
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("LOGIN_FORM_FOCUSED")
    data class LoginFormFocused(
        override val tabId: String = "session",
        val domain: String = "",
        val pageUrl: String = "",
        val fieldKind: String = "username",
        val currentUsername: String = "",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()

    @Serializable
    @SerialName("LOGIN_FORM_SUBMITTED")
    data class LoginFormSubmitted(
        override val tabId: String = "session",
        val domain: String = "",
        val pageUrl: String = "",
        val username: String = "",
        val password: String = "",
        val timestamp: Long = System.currentTimeMillis()
    ) : GameEvent()
}

@Serializable
data class GameCommand(
    val tabId: String,
    val command: String, // "CONFIGURE_GAME_UI", "PLACE_BET", "CASH_OUT", "SET_AUTO_BET", "APPLY_OTA_SELECTORS", "RUN_DOM_SELF_TEST", "TAP_LEARNED_FINGERPRINT", "VISION_POINT_ACTION", "DOM_NAVIGATE_LOBBY", "INSPECT_POINT", "TYPE_SEARCH_QUERY", "CHECK_PAGE_READY"
    val panel: Int = 1,
    val stake: Double? = null,
    val autoCashout: Double? = null,
    val enableAutoBet: Boolean? = null,
    val selectorsJson: String? = null,
    val cssSelector: String? = null,
    val textMatch: String? = null,
    val visionAction: String? = null, // "TAP", "SCROLL", "TYPE"
    val xNorm: Int? = null,
    val yNorm: Int? = null,
    val scrollDirection: String? = null, // "UP", "DOWN"
    val textToType: String? = null,
    val targetGame: String? = null,
    val priorityGames: List<String>? = null,
    val calibrationTarget: String? = null,
    val humanPace: Boolean? = null,
    val charDelayMs: Int? = null,
    val profileHint: String? = null,
    val entryDelayMs: Int? = null,
    val preClickPauseMs: Int? = null,
    val verifyAutoCashout: Boolean? = null,
    val ensureAutoBetOff: Boolean? = null,
    val username: String? = null,
    val password: String? = null
)

object BrowserBridgeCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        classDiscriminator = "type"
    }

    fun decodeEvent(rawJson: String, overrideTabId: String? = null): GameEvent? {
        val decoded = runCatching { json.decodeFromString<GameEvent>(rawJson) }.getOrNull() ?: return null
        if (overrideTabId.isNullOrBlank()) return decoded
        return when (decoded) {
            is GameEvent.IframeDetected -> decoded.copy(tabId = overrideTabId)
            is GameEvent.TelemetryUpdate -> decoded.copy(tabId = overrideTabId)
            is GameEvent.BetSubmitted -> decoded.copy(tabId = overrideTabId)
            is GameEvent.CashoutSubmitted -> decoded.copy(tabId = overrideTabId)
            is GameEvent.AutoBetToggled -> decoded.copy(tabId = overrideTabId)
            is GameEvent.OneTapModalConfirmed -> decoded.copy(tabId = overrideTabId)
            is GameEvent.AutomationError -> decoded.copy(tabId = overrideTabId)
            is GameEvent.DomSelfTestResult -> decoded.copy(tabId = overrideTabId)
            is GameEvent.Heartbeat -> decoded.copy(tabId = overrideTabId)
            is GameEvent.FingerprintTapResult -> decoded.copy(tabId = overrideTabId)
            is GameEvent.VisionFingerprintCaptured -> decoded.copy(tabId = overrideTabId)
            is GameEvent.DomLobbyNavResult -> decoded.copy(tabId = overrideTabId)
            is GameEvent.CalibrationCaptured -> decoded.copy(tabId = overrideTabId)
            is GameEvent.PageReadyStatus -> decoded.copy(tabId = overrideTabId)
            is GameEvent.GameUiConfigured -> decoded.copy(tabId = overrideTabId)
            is GameEvent.BetAbortedLate -> decoded.copy(tabId = overrideTabId)
            is GameEvent.StaleConnectionDetected -> decoded.copy(tabId = overrideTabId)
            is GameEvent.LoginFormFocused -> decoded.copy(tabId = overrideTabId)
            is GameEvent.LoginFormSubmitted -> decoded.copy(tabId = overrideTabId)
        }
    }

    fun encodeCommand(command: GameCommand): String = json.encodeToString(command)
}

data class TabNavigationSnapshot(
    val tabId: String,
    val currentUrl: String = "",
    val pageTitle: String = "",
    val loadingProgress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false
)

data class HudLogEntry(
    val timestampMs: Long,
    val message: String,
    val isError: Boolean = false
)

data class LiveTabTelemetry(
    val tabId: String,
    val iframeConnected: Boolean = false,
    val iframeUrl: String? = null,
    val phase: String = "IDLE", // IDLE, WAITING, RUNNING, CRASHED
    val liveMultiplier: BigDecimal? = null,
    val liveBalance: BigDecimal? = null,
    val realWalletBalance: BigDecimal? = null,
    val recentMultipliers: List<BigDecimal> = emptyList(),
    val lastTelemetryAtMs: Long = 0L,
    val lastEventMessage: String = "Ready — navigate to a crash game to attach live telemetry",
    val logs: List<HudLogEntry> = emptyList(),
    val gameUiProfileLabel: String? = null,
    val autoCashoutVerified: Boolean = false,
    val configuredAutoCashoutOdds: BigDecimal? = null,
    val configuredStake: BigDecimal? = null,
    val betPanelReady: Boolean = false,
    val isReconnecting: Boolean = false,
    val isAbnormalGame: Boolean = false,
    val gameAlertMessage: String? = null
)
