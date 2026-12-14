package com.terbet.strategy.model

import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import kotlinx.serialization.Serializable
import java.math.BigDecimal

/**
 * A single user-editable row in a Recovery Ladder progression table.
 * Stored as JSON inside StrategyEntity.customLadderJson.
 */
@Serializable
data class CustomLadderStep(
    val step: Int,
    val stake: Double,
    val targetOdds: Double
)

/**
 * Strategy-specific parameters serialized as JSON inside StrategyEntity.extraConfigJson.
 * Supports Dual-Panel Hedge, Paroli, D'Alembert, Volatility Meta-Filter, and Trigger Direction.
 */
@Serializable
data class ExtraStrategyConfig(
    // Dual-Panel Hedge (Panel 2)
    val panel2Stake: Double = 100.0,
    val panel2TargetOdds: Double = 3.00,
    // Paroli (Reverse Martingale)
    val paroliWinMultiplier: Double = 2.0,
    val paroliTargetStreak: Int = 3,
    // D'Alembert
    val dAlembertLossUnit: Double = 50.0,
    val dAlembertWinUnit: Double = 50.0,
    val dAlembertMaxCeiling: Double = 2000.0,
    // Volatility Pause Meta-Filter
    val volatilityLookbackRounds: Int = 20,
    val volatilityMinHitRatePercent: Int = 45,
    val enableVolatilityFilter: Boolean = false,
    // Trigger Direction: "BELOW" (default) or "ABOVE" (momentum)
    val triggerDirection: String = "BELOW"
)

/**
 * A single concrete wager produced by ProgressionCalculator for one betting panel.
 */
data class PlannedBet(
    val panel: Int, // 1 or 2
    val stake: BigDecimal,
    val targetOdds: BigDecimal
)

/**
 * Deterministic decision evaluated before a round enters RUNNING.
 */
sealed class StrategyDecision {
    data class PlaceBets(
        val bets: List<PlannedBet>,
        val step: Int,
        val reason: String
    ) : StrategyDecision()

    data class SkipRound(val reason: String) : StrategyDecision()
    data class PauseForSafety(val reason: String, val requiresUserResume: Boolean = true) : StrategyDecision()
    data class TargetReached(val reason: String) : StrategyDecision()
}

/**
 * Real-time per-tab runtime snapshot published by StrategyEngineManager for the Browser HUD
 * and Home Dashboard without blocking UI recomposition on DB reads.
 */
data class TabRuntimeSnapshot(
    val tabId: String,
    val strategyName: String = "Strategy",
    val strategyType: String = "MARTINGALE",
    val executionMode: ExecutionMode = ExecutionMode.PAPER,
    val phase: String = "IDLE",
    val currentMultiplier: BigDecimal = MoneyMath.ONE,
    val currentStep: Int = 1,
    val maxSteps: Int = 6,
    val nextStake: BigDecimal = MoneyMath.ngn(100),
    val triggerStreak: Int = 0,
    val triggerRequired: Int = 3,
    val waitBelowOdds: BigDecimal = MoneyMath.ngn("1.50"),
    val triggerDirection: String = "BELOW",
    val cooldownRemaining: Int = 0,
    val sessionProfit: BigDecimal = MoneyMath.ZERO,
    val activeBalance: BigDecimal = MoneyMath.ZERO,
    val isRunning: Boolean = false,
    val isPausedForDesync: Boolean = false,
    val statusLog: String = "Standby",
    val updatedAtMs: Long = 0L,
    val gameUiProfileLabel: String? = null,
    val autoCashoutVerified: Boolean = false,
    val configuredAutoCashoutOdds: BigDecimal? = null,
    val isInRecovery: Boolean = false
)
