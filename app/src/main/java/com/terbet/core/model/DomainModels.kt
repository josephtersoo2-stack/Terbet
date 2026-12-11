package com.terbet.core.model

import java.math.BigDecimal

data class StrategyConfig(
    val id: String,
    val name: String,
    val type: StrategyType,
    val targetOdds: BigDecimal,
    val waitBelowOdds: BigDecimal,
    val consecutiveRounds: Int,
    val lossCooldownRounds: Int,
    val skipInstantCrash: Boolean,
    val baseStake: BigDecimal,
    val lossMultiplier: BigDecimal,
    val maxSteps: Int,
    val panelAssignment: PanelAssignment,
    val takeProfit: BigDecimal,
    val stopLoss: BigDecimal,
    val customLadderJson: String? = null,
    val extraConfigJson: String? = null,
    val isTemplate: Boolean = false,
    val syncedToCloud: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

data class TargetSplit(
    val id: String,
    val targetId: String,
    val providerId: String,
    val gameId: String,
    val allocatedAmount: BigDecimal,
    val currentAmount: BigDecimal,
    val strategyId: String,
    val status: SplitStatus,
    val autoLockOnHit: Boolean,
    val updatedAt: Long
) {
    val progressFraction: Float
        get() = MoneyMath.computeProgressPercent(currentAmount, allocatedAmount) / 100f
}

data class TargetGoal(
    val id: String,
    val title: String = "",
    val timeframe: TargetTimeframe,
    val strategyId: String? = null,
    val targetAmount: BigDecimal,
    val currentAmount: BigDecimal,
    val globalStopLoss: BigDecimal,
    val startTime: Long,
    val endTime: Long,
    val status: TargetStatus,
    val syncedToCloud: Boolean,
    val updatedAt: Long,
    val splits: List<TargetSplit> = emptyList()
) {
    val progressPercent: Float
        get() = MoneyMath.computeProgressPercent(currentAmount, targetAmount)

    val remainingAmount: BigDecimal
        get() = targetAmount.subtract(currentAmount).max(MoneyMath.ZERO)
}

data class BrowserTabInfo(
    val tabId: String,
    val providerId: String,
    val gameId: String,
    val title: String,
    val currentUrl: String,
    val iframeUrl: String?,
    val sortOrder: Int,
    val isActiveTab: Boolean,
    val executionMode: ExecutionMode,
    val updatedAt: Long
)

data class BotRuntimeSnapshot(
    val tabId: String,
    val providerId: String,
    val gameId: String,
    val strategyId: String,
    val targetSplitId: String?,
    val currentStep: Int,
    val currentStake: BigDecimal,
    val triggerStreakCount: Int,
    val cooldownRemaining: Int,
    val recentMultipliers: List<BigDecimal>,
    val sessionProfit: BigDecimal,
    val sessionMaxDrawdown: BigDecimal,
    val deepestStepReached: Int,
    val isRunning: Boolean,
    val needsResumeConfirmation: Boolean,
    val lastKnownBalance: BigDecimal,
    val updatedAt: Long
)

data class SportsbookSite(
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val logoKey: String,
    val isCustom: Boolean,
    val sortOrder: Int,
    val isEnabled: Boolean
)

data class PortfolioMetrics(
    val totalBets: Int,
    val wins: Int,
    val winRatePercent: Int,
    val maxDrawdown: BigDecimal,
    val avgCashout: BigDecimal,
    val turnover: BigDecimal,
    val netPnl: BigDecimal,
    val netRoiPercent: BigDecimal,
    val deepestStep: Int
)

enum class HeatmapOutcome { HIT, MISS, NO_DATA, UPCOMING }

data class HeatmapDay(
    val dayOfMonth: Int,
    val outcome: HeatmapOutcome
)

data class SystemHealthSnapshot(
    val isIgnoringBatteryOptimizations: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val isForegroundServiceRunning: Boolean = false,
    val isNetworkConnected: Boolean = true,
    val deviceManufacturer: String = "",
    val oemGuidanceTitle: String = "",
    val oemGuidanceSteps: List<String> = emptyList()
) {
    val isAntiKillHealthy: Boolean
        get() = isIgnoringBatteryOptimizations && hasNotificationPermission
}

data class ServiceRuntimeSnapshot(
    val isRunning: Boolean = false,
    val activeBotCount: Int = 0,
    val activeSummaryLabel: String = "Standby",
    val todayProfitNgn: BigDecimal = MoneyMath.ZERO,
    val todayTargetNgn: BigDecimal = MoneyMath.ngn(10000),
    val emergencyStopped: Boolean = false,
    val lastHeartbeatMs: Long = 0L
)
