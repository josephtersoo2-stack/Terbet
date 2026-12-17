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
    val progressionMode: ProgressionMode = ProgressionMode.UNIFORM_MULTIPLIER,
    val betPanelIndex: Int = 1,
    val coldPauseEnabled: Boolean = true,
    val coldPauseAfterStep: Int = 3,
    val maxSingleBetCap: BigDecimal = MoneyMath.ngn(15000),
    val maxSequenceRiskPctWallet: BigDecimal = MoneyMath.ngn(40),
    val onMaxStepLossAction: MaxStepLossAction = MaxStepLossAction.STOP_AND_ALERT,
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
    val referenceWallet: BigDecimal = MoneyMath.ngn(50000),
    val accountDailyStopLoss: BigDecimal = MoneyMath.ngn(18500),
    val strategyId: String,
    val status: SplitStatus,
    val autoLockOnHit: Boolean,
    val isSliceLocked: Boolean = false,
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
    val sliceLockEnabled: Boolean = true,
    val rebalanceOnAccountStop: Boolean = false,
    val sessionPacingEnabled: Boolean = false,
    val interSessionCooldownMinutes: Int = 45,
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
    val todayTargetNgn: BigDecimal = MoneyMath.ngn(5000),
    val emergencyStopped: Boolean = false,
    val lastHeartbeatMs: Long = 0L
)

data class SessionPacingSplit(
    val sessionIndex: Int,
    val targetProfitNgn: BigDecimal
)

data class OrchestratorConfig(
    val id: String = "default",
    val arbitrationMode: ArbitrationMode = ArbitrationMode.PARALLEL_PER_WALLET,
    val maxConcurrentActiveTabs: Int = 3,
    val deepLadderSafetyEnabled: Boolean = true,
    val maxConcurrentDeepLadders: Int = 2,
    val deepLadderStepThreshold: Int = 4,
    val dispatchJitterMinMs: Int = 50,
    val dispatchJitterMaxMs: Int = 150,
    val signalExpiryRounds: Int = 1,
    val fleetDailyProfitTarget: BigDecimal = MoneyMath.ngn(5000),
    val fleetDailyStopLoss: BigDecimal = MoneyMath.ngn(37000),
    val sliceLockEnabled: Boolean = true,
    val rebalanceOnAccountStop: Boolean = false,
    val sessionPacingEnabled: Boolean = false,
    val sessionPacingSplitsJson: String = """[{"sessionIndex":1,"targetProfitNgn":1500},{"sessionIndex":2,"targetProfitNgn":1500},{"sessionIndex":3,"targetProfitNgn":2000}]""",
    val interSessionCooldownMinutes: Int = 45,
    val maxStepsCeiling: Int = 6,
    val maxBaseStake: BigDecimal = MoneyMath.ngn(200),
    val maxAccountDailyStopLoss: BigDecimal = MoneyMath.ngn(18500),
    val maxFleetDailyStopLoss: BigDecimal = MoneyMath.ngn(37000),
    val maxSingleBetCap: BigDecimal? = MoneyMath.ngn(15000),
    val syncedToCloud: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class LiveLadderRow(
    val step: Int,
    val betStake: BigDecimal,
    val targetOdds: BigDecimal,
    val cumulativeSpent: BigDecimal,
    val payoutOnWin: BigDecimal,
    val netProfitOnWin: BigDecimal,
    val percentOfWalletRisked: BigDecimal,
    val exceedsRiskThreshold: Boolean = false,
    val exceedsWalletBalance: Boolean = false
)

data class PendingMidCycleStrategyEdits(
    val baseStake: BigDecimal? = null,
    val progressionMode: ProgressionMode? = null,
    val targetOdds: BigDecimal? = null,
    val requestedAtMs: Long = System.currentTimeMillis()
)

data class TabFleetSummary(
    val tabId: String,
    val providerId: String,
    val gameId: String,
    val tabState: TabExecutionState,
    val martingaleStep: Int,
    val maxSteps: Int,
    val currentStake: BigDecimal,
    val slicePnl: BigDecimal,
    val sliceTarget: BigDecimal,
    val cooloffProgress: String,
    val liveBalance: BigDecimal
)

data class CeilingViolationItem(
    val field: String,
    val label: String,
    val currentCeiling: BigDecimal,
    val proposedValue: BigDecimal
)

data class CeilingOverrideProposal(
    val proposalId: String,
    val title: String,
    val summary: String,
    val violations: List<CeilingViolationItem>,
    val proposedMaxSteps: Int? = null,
    val proposedMaxBaseStake: BigDecimal? = null,
    val proposedAccountStopLoss: BigDecimal? = null,
    val proposedFleetStopLoss: BigDecimal? = null,
    val proposedSingleBetCap: BigDecimal? = null
)

