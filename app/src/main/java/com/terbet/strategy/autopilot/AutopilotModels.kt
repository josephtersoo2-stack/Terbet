package com.terbet.strategy.autopilot

import kotlinx.serialization.Serializable

@Serializable
data class GameMarketSummary(
    val tabId: String,
    val providerId: String,
    val gameId: String,
    val splitStatus: String = "ACTIVE", // ACTIVE, WAITING, COMPLETED, LOCKED
    val isRunning: Boolean = false,
    val currentStep: Int = 1,
    val hasPendingBet: Boolean = false,
    val recentHitRatePercent: Int = 50,
    val recentSampleCount: Int = 0,
    val sessionProfitNgn: String = "0.00"
)

@Serializable
data class AutopilotSnapshot(
    val activeTabId: String,
    val activeCurrentStep: Int,
    val activeHasPendingBet: Boolean,
    val dailyTargetAmountNgn: String,
    val dailyCurrentProfitNgn: String,
    val globalDailyStopLossNgn: String,
    val openGames: List<GameMarketSummary> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class AutopilotAction(
    val command: String, // ONLY: "KEEP_CURRENT", "SWITCH_TAB", "PAUSE_GAME", "RESUME_GAME"
    val targetTabId: String? = null,
    val reason: String = ""
)

data class ValidatedAutopilotDecision(
    val action: AutopilotAction,
    val wasModifiedBySandbox: Boolean,
    val sandboxNote: String? = null
)

interface DecisionProvider {
    suspend fun evaluate(snapshot: AutopilotSnapshot): ValidatedAutopilotDecision
}
