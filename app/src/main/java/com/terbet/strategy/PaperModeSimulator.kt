package com.terbet.strategy

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.StrategyConfig
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.engine.TriggerEvaluator
import java.math.BigDecimal

data class PaperRoundOutcome(
    val roundNumber: Int,
    val crashMultiplier: BigDecimal,
    val didBet: Boolean,
    val stake: BigDecimal,
    val step: Int,
    val won: Boolean?,
    val pnl: BigDecimal,
    val cumulativePnl: BigDecimal,
    val note: String
)

data class PaperSimulationSummary(
    val roundsObserved: Int,
    val betsPlaced: Int,
    val wins: Int,
    val losses: Int,
    val deepestStep: Int,
    val maxDrawdown: BigDecimal,
    val finalNetPnl: BigDecimal,
    val hitTakeProfit: Boolean,
    val hitStopLoss: Boolean,
    val log: List<PaperRoundOutcome>
)

/**
 * Deterministic BigDecimal Paper-Mode Backtest Engine powered by Phase 3's
 * 8-strategy ProgressionCalculator and TriggerEvaluator.
 */
object PaperModeSimulator {

    private val calculator = ProgressionCalculator()
    private val triggerEvaluator = TriggerEvaluator()

    private val defaultCrashSequence = listOf(
        "1.12", "1.34", "1.41", "2.47", "1.18", "1.22", "1.00", "1.45",
        "3.10", "1.29", "1.38", "1.49", "1.15", "2.65", "4.20", "1.11",
        "1.32", "1.40", "1.95", "1.27", "1.44", "1.05", "5.11", "1.62",
        "1.19", "1.37", "1.48", "2.24", "1.08", "1.89", "3.45", "1.21",
        "1.33", "1.42", "2.80", "1.00", "1.67", "2.15", "1.14", "1.36",
        "1.43", "1.92", "1.26", "2.55", "1.31", "1.39", "1.47", "3.75",
        "1.28", "2.05"
    ).map { MoneyMath.ngn(it) }

    fun runSimulation(
        strategy: StrategyConfig,
        crashes: List<BigDecimal> = defaultCrashSequence
    ): PaperSimulationSummary {
        val entity = StrategyEntity(
            id = strategy.id,
            name = strategy.name,
            type = strategy.type.name,
            targetOdds = strategy.targetOdds,
            waitBelowOdds = strategy.waitBelowOdds,
            consecutiveRounds = strategy.consecutiveRounds,
            lossCooldownRounds = strategy.lossCooldownRounds,
            skipInstantCrash = if (strategy.skipInstantCrash) 1 else 0,
            baseStake = strategy.baseStake,
            lossMultiplier = strategy.lossMultiplier,
            maxSteps = strategy.maxSteps,
            panelAssignment = strategy.panelAssignment.name,
            takeProfit = strategy.takeProfit,
            stopLoss = strategy.stopLoss,
            customLadderJson = strategy.customLadderJson,
            extraConfigJson = strategy.extraConfigJson,
            isTemplate = if (strategy.isTemplate) 1 else 0,
            syncedToCloud = if (strategy.syncedToCloud) 1 else 0,
            updatedAt = strategy.updatedAt
        )
        val extra = calculator.parseExtra(strategy.extraConfigJson)

        var streak = 0
        var cooldown = 0
        var currentStep = 1
        var winStreak = 0
        var currentStake = MoneyMath.clampStake(strategy.baseStake)
        var cumulativePnl = MoneyMath.ZERO
        var maxDrawdown = MoneyMath.ZERO
        var deepestStep = 1
        var betsPlaced = 0
        var wins = 0
        var losses = 0
        var hitTakeProfit = false
        var hitStopLoss = false
        val observedHistory = mutableListOf<BigDecimal>()
        var lastCrash: BigDecimal? = null
        val logs = mutableListOf<PaperRoundOutcome>()

        for ((index, crash) in crashes.withIndex()) {
            val roundNum = index + 1
            if (hitTakeProfit || hitStopLoss) break

            // 1. Evaluate pre-round filters before knowing current round crash
            if (triggerEvaluator.shouldSkipInstantCrash(entity, lastCrash)) {
                streak = triggerEvaluator.updateStreak(streak, crash, strategy.waitBelowOdds, extra.triggerDirection)
                observedHistory.add(crash)
                lastCrash = crash
                logs.add(
                    PaperRoundOutcome(
                        roundNumber = roundNum,
                        crashMultiplier = crash,
                        didBet = false,
                        stake = MoneyMath.ZERO,
                        step = currentStep,
                        won = null,
                        pnl = MoneyMath.ZERO,
                        cumulativePnl = cumulativePnl,
                        note = "Skipped round after 1.00x instant crash"
                    )
                )
                continue
            }

            if (cooldown > 0) {
                cooldown -= 1
                streak = triggerEvaluator.updateStreak(streak, crash, strategy.waitBelowOdds, extra.triggerDirection)
                observedHistory.add(crash)
                lastCrash = crash
                logs.add(
                    PaperRoundOutcome(
                        roundNumber = roundNum,
                        crashMultiplier = crash,
                        didBet = false,
                        stake = MoneyMath.ZERO,
                        step = currentStep,
                        won = null,
                        pnl = MoneyMath.ZERO,
                        cumulativePnl = cumulativePnl,
                        note = "Loss cooldown ($cooldown left)"
                    )
                )
                continue
            }

            if (!triggerEvaluator.passesVolatilityFilter(observedHistory, entity, extra)) {
                streak = triggerEvaluator.updateStreak(streak, crash, strategy.waitBelowOdds, extra.triggerDirection)
                observedHistory.add(crash)
                lastCrash = crash
                logs.add(
                    PaperRoundOutcome(
                        roundNumber = roundNum,
                        crashMultiplier = crash,
                        didBet = false,
                        stake = MoneyMath.ZERO,
                        step = currentStep,
                        won = null,
                        pnl = MoneyMath.ZERO,
                        cumulativePnl = cumulativePnl,
                        note = "Volatility pause (hit rate < ${extra.volatilityMinHitRatePercent}%)"
                    )
                )
                continue
            }

            val entryArmed = currentStep > 1 || strategy.consecutiveRounds == 0 || streak >= strategy.consecutiveRounds
            if (!entryArmed) {
                streak = triggerEvaluator.updateStreak(streak, crash, strategy.waitBelowOdds, extra.triggerDirection)
                observedHistory.add(crash)
                lastCrash = crash
                val dirSymbol = if (extra.triggerDirection.equals("ABOVE", true)) "≥" else "<"
                logs.add(
                    PaperRoundOutcome(
                        roundNumber = roundNum,
                        crashMultiplier = crash,
                        didBet = false,
                        stake = MoneyMath.ZERO,
                        step = currentStep,
                        won = null,
                        pnl = MoneyMath.ZERO,
                        cumulativePnl = cumulativePnl,
                        note = "Observing ($streak/${strategy.consecutiveRounds} $dirSymbol ${MoneyMath.formatMultiplier(strategy.waitBelowOdds)})"
                    )
                )
                continue
            }

            // 2. Execute all planned panel bets (handles single-panel and Dual-Panel Hedge)
            val plannedBets = calculator.buildPlannedBets(entity, currentStep, currentStake)
            val totalStake = plannedBets.fold(MoneyMath.ZERO) { acc, b -> acc.add(b.stake) }
            var roundPnl = MoneyMath.ZERO
            var anyPanelWon = false

            for (bet in plannedBets) {
                val panelWon = crash >= bet.targetOdds
                if (panelWon) anyPanelWon = true
                val pnl = if (panelWon) {
                    MoneyMath.computeWinPnl(bet.stake, bet.targetOdds)
                } else {
                    MoneyMath.computeLossPnl(bet.stake)
                }
                roundPnl = roundPnl.add(pnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            }

            val roundNetWon = roundPnl >= MoneyMath.ZERO && anyPanelWon
            betsPlaced += plannedBets.size
            if (roundNetWon) wins += 1 else losses += 1
            deepestStep = maxOf(deepestStep, currentStep)

            cumulativePnl = cumulativePnl.add(roundPnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            if (cumulativePnl < maxDrawdown) {
                maxDrawdown = cumulativePnl
            }

            val panelSummary = plannedBets.joinToString(" + ") {
                "P${it.panel} ${MoneyMath.formatNaira(it.stake)}@${MoneyMath.formatMultiplier(it.targetOdds)}"
            }
            val note = if (roundNetWon) {
                "WIN ($panelSummary) ${MoneyMath.formatNaira(roundPnl, includePlusSign = true)}"
            } else {
                "LOSS @ ${MoneyMath.formatMultiplier(crash)} ($panelSummary) ${MoneyMath.formatNaira(roundPnl)}"
            }

            logs.add(
                PaperRoundOutcome(
                    roundNumber = roundNum,
                    crashMultiplier = crash,
                    didBet = true,
                    stake = totalStake,
                    step = currentStep,
                    won = roundNetWon,
                    pnl = roundPnl,
                    cumulativePnl = cumulativePnl,
                    note = note
                )
            )

            // 3. Advance progression
            val stepResult = calculator.advanceAfterOutcome(
                strategy = entity,
                currentStep = currentStep,
                currentStake = currentStake,
                currentWinStreak = winStreak,
                roundWon = roundNetWon
            )
            currentStep = stepResult.nextStep
            currentStake = stepResult.nextStake
            winStreak = stepResult.nextWinStreak
            streak = if (stepResult.resetTriggerStreak) {
                0
            } else {
                triggerEvaluator.updateStreak(streak, crash, strategy.waitBelowOdds, extra.triggerDirection)
            }
            cooldown = if (stepResult.applyCooldown) strategy.lossCooldownRounds else 0

            observedHistory.add(crash)
            lastCrash = crash

            if (cumulativePnl >= strategy.takeProfit) hitTakeProfit = true
            if (cumulativePnl <= strategy.stopLoss.negate()) hitStopLoss = true
        }

        return PaperSimulationSummary(
            roundsObserved = logs.size,
            betsPlaced = betsPlaced,
            wins = wins,
            losses = losses,
            deepestStep = deepestStep,
            maxDrawdown = maxDrawdown,
            finalNetPnl = cumulativePnl,
            hitTakeProfit = hitTakeProfit,
            hitStopLoss = hitStopLoss,
            log = logs
        )
    }
}
