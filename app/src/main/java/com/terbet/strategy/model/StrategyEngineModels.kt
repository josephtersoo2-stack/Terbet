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
 * Supports Dual-Panel Hedge, Paroli, D'Alembert, Asymmetric Split, Break-Even Exact,
 * Cold-Wave Meta-Filter, Trigger Direction, and Per-Provider Stake Rounding Overrides.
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
    // Volatility Pause Meta-Filter (legacy + rolling)
    val volatilityLookbackRounds: Int = 20,
    val volatilityMinHitRatePercent: Int = 45,
    val enableVolatilityFilter: Boolean = false,
    // Trigger Direction: "BELOW" (default) or "ABOVE" (momentum)
    val triggerDirection: String = "BELOW",
    // Pass 2 Progression Controls (BigDecimal serialized as decimal strings for exactness)
    val progressionTier1Multiplier: String = "2.20",
    val progressionTier2Multiplier: String = "2.50",
    val progressionPivotStep: Int = 3,
    val targetNetMarginPerWin: String = "0.00",
    val stakeRoundingIncrement: String = "10.00",
    // Cold-Wave Pause & Resume Engine
    val coldClusterWindowRounds: Int = 6,
    val coldClusterMinLowHits: Int = 5,
    val coldResumeMode: String = "CONSECUTIVE_CLEARS",
    val coldConsecutiveClearsRequired: Int = 2,
    val coldCooldownRounds: Int = 4,
    val coldCooldownMinutes: Int = 5,
    val coldResumeStepPolicy: String = "RESUME_NEXT_STEP",
    // Per-provider overrides JSON map (providerId -> rounding/panel tweaks)
    val providerOverridesJson: String = "{}"
)

@Serializable
data class ProviderStrategyOverride(
    val betPanelIndex: Int = 1,
    val stakeRoundingIncrement: String = "10.00",
    val minTableStake: String = "10.00",
    val maxTableStake: String = "150000.00"
)

@Serializable
data class PendingStrategyEditPayload(
    val baseStake: String? = null,
    val progressionMode: String? = null,
    val targetOdds: String? = null,
    val requestedAtMs: Long = 0L
)

/**
 * A single concrete wager produced by ProgressionCalculator for one betting panel.
 */
data class PlannedBet(
    val panel: Int, // 1, 2, or 3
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
 * Real-time per-tab runtime snapshot published by StrategyEngineManager for the Browser HUD,
 * Fleet Status Strip, and Home Dashboard without blocking UI recomposition on DB reads.
 */
data class TabRuntimeSnapshot(
    val tabId: String,
    val providerId: String = "",
    val gameId: String = "",
    val strategyId: String = "",
    val strategyName: String = "Strategy",
    val strategyType: String = "MARTINGALE",
    val progressionMode: String = "UNIFORM_MULTIPLIER",
    val betPanelIndex: Int = 1,
    val executionMode: ExecutionMode = ExecutionMode.PAPER,
    val phase: String = "IDLE",
    val tabState: String = "IDLE",
    val currentMultiplier: BigDecimal = MoneyMath.ONE,
    val currentStep: Int = 1,
    val maxSteps: Int = 6,
    val nextStake: BigDecimal = MoneyMath.ngn(100),
    val triggerStreak: Int = 0,
    val triggerRequired: Int = 3,
    val waitBelowOdds: BigDecimal = MoneyMath.ngn("1.50"),
    val triggerDirection: String = "BELOW",
    val cooldownRemaining: Int = 0,
    val cooloffRoundsRemaining: Int = 0,
    val cooloffUntilMs: Long = 0L,
    val consecutiveClears: Int = 0,
    val coldClearsRequired: Int = 2,
    val sessionProfit: BigDecimal = MoneyMath.ZERO,
    val sliceTarget: BigDecimal = MoneyMath.ngn(1700),
    val sliceLocked: Boolean = false,
    val activeBalance: BigDecimal = MoneyMath.ZERO,
    val isRunning: Boolean = false,
    val isPausedForDesync: Boolean = false,
    val hasQueuedEdits: Boolean = false,
    val statusLog: String = "Standby",
    val updatedAtMs: Long = 0L,
    val gameUiProfileLabel: String? = null,
    val autoCashoutVerified: Boolean = false,
    val configuredAutoCashoutOdds: BigDecimal? = null,
    val isInRecovery: Boolean = false
)

