package com.terbet.strategy.engine

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.PlannedBet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal

/**
 * Deterministic 8-Strategy Progression Engine.
 * All currency and multiplier math uses java.math.BigDecimal (scale 2, HALF_UP)
 * with sportsbook table-limit clamping (₦20 – ₦150,000 by default).
 */
class ProgressionCalculator {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    data class ProgressionStepResult(
        val nextStep: Int,
        val nextStake: BigDecimal,
        val nextWinStreak: Int,
        val resetTriggerStreak: Boolean,
        val applyCooldown: Boolean,
        val maxStepsExceeded: Boolean = false
    )

    fun parseExtra(raw: String?): ExtraStrategyConfig {
        if (raw.isNullOrBlank()) return ExtraStrategyConfig()
        return runCatching { json.decodeFromString<ExtraStrategyConfig>(raw) }
            .getOrElse { ExtraStrategyConfig() }
    }

    fun encodeExtra(extra: ExtraStrategyConfig): String = json.encodeToString(extra)

    fun parseLadder(raw: String?): List<CustomLadderStep> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<CustomLadderStep>>(raw) }
            .getOrElse { emptyList() }
            .sortedBy { it.step }
    }

    fun encodeLadder(steps: List<CustomLadderStep>): String = json.encodeToString(steps)

    fun defaultRecoveryLadder(baseStake: BigDecimal, targetOdds: BigDecimal): List<CustomLadderStep> {
        val base = baseStake.max(MoneyMath.DEFAULT_MIN_TABLE_STAKE)
        val odds = targetOdds.max(MoneyMath.MIN_ODDS)
        val multipliers = listOf("1.00", "2.00", "4.00", "8.00", "16.00")
        return multipliers.mapIndexed { idx, mult ->
            val stake = MoneyMath.clampStake(base.multiply(MoneyMath.ngn(mult)))
            CustomLadderStep(
                step = idx + 1,
                stake = stake.toDouble(),
                targetOdds = odds.toDouble()
            )
        }
    }

    /**
     * Builds the concrete panel wager(s) for the current progression step.
     */
    fun buildPlannedBets(
        strategy: StrategyEntity,
        currentStep: Int,
        currentStake: BigDecimal
    ): List<PlannedBet> {
        val extra = parseExtra(strategy.extraConfigJson)
        val safeStake = MoneyMath.clampStake(
            if (currentStake > MoneyMath.ZERO) currentStake else strategy.baseStake
        )
        val baseOdds = strategy.targetOdds.max(MoneyMath.MIN_ODDS)

        return when (strategy.type.uppercase()) {
            "RECOVERY_LADDER" -> {
                val ladder = parseLadder(strategy.customLadderJson)
                val matched = ladder.firstOrNull { it.step == currentStep } ?: ladder.lastOrNull()
                val stake = if (matched != null) MoneyMath.clampStake(MoneyMath.ngn(matched.stake)) else safeStake
                val odds = if (matched != null) MoneyMath.ngn(matched.targetOdds).max(MoneyMath.MIN_ODDS) else baseOdds
                val panel = if (strategy.panelAssignment.equals("PANEL_2", ignoreCase = true)) 2 else 1
                listOf(PlannedBet(panel = panel, stake = stake, targetOdds = odds))
            }

            "DUAL_HEDGE" -> {
                val panel1Bet = PlannedBet(panel = 1, stake = safeStake, targetOdds = baseOdds)
                val panel2Stake = MoneyMath.clampStake(MoneyMath.ngn(extra.panel2Stake))
                val panel2Odds = MoneyMath.ngn(extra.panel2TargetOdds).max(MoneyMath.MIN_ODDS)
                listOf(panel1Bet, PlannedBet(panel = 2, stake = panel2Stake, targetOdds = panel2Odds))
            }

            else -> {
                when (strategy.panelAssignment.uppercase()) {
                    "PANEL_2" -> listOf(PlannedBet(panel = 2, stake = safeStake, targetOdds = baseOdds))
                    "DUAL" -> listOf(
                        PlannedBet(panel = 1, stake = safeStake, targetOdds = baseOdds),
                        PlannedBet(
                            panel = 2,
                            stake = MoneyMath.clampStake(MoneyMath.ngn(extra.panel2Stake)),
                            targetOdds = MoneyMath.ngn(extra.panel2TargetOdds).max(MoneyMath.MIN_ODDS)
                        )
                    )
                    else -> listOf(PlannedBet(panel = 1, stake = safeStake, targetOdds = baseOdds))
                }
            }
        }
    }

    fun buildPlannedBets(
        strategy: StrategyConfig,
        currentStep: Int,
        currentStake: BigDecimal
    ): List<PlannedBet> = buildPlannedBets(strategy.toEngineEntity(), currentStep, currentStake)

    /**
     * Advances progression state after a round settles as WIN or LOSS.
     *
     * Recovery semantics:
     * - Active recovery steps (`nextStep > 1`) proceed on the immediate next round (`applyCooldown = false`)
     *   so the bot recovers right away (e.g. 3x stake after a loss).
     * - If a loss occurs at `currentStep >= maxSteps` on a recovery strategy, `maxStepsExceeded = true`
     *   so the engine executes a hard abort instead of silently looping back to Step 1.
     */
    fun advanceAfterOutcome(
        strategy: StrategyEntity,
        currentStep: Int,
        currentStake: BigDecimal,
        currentWinStreak: Int,
        roundWon: Boolean
    ): ProgressionStepResult {
        val baseStake = MoneyMath.clampStake(strategy.baseStake)
        val lossMult = strategy.lossMultiplier.max(MoneyMath.ONE)
        val maxSteps = strategy.maxSteps.coerceAtLeast(1)
        val extra = parseExtra(strategy.extraConfigJson)

        return when (strategy.type.uppercase()) {
            "MARTINGALE", "VOLATILITY_PAUSE", "DUAL_HEDGE" -> {
                if (roundWon) {
                    ProgressionStepResult(
                        nextStep = 1,
                        nextStake = baseStake,
                        nextWinStreak = currentWinStreak + 1,
                        resetTriggerStreak = true,
                        applyCooldown = false,
                        maxStepsExceeded = false
                    )
                } else {
                    val exceeded = currentStep >= maxSteps
                    val nextStep = if (exceeded) 1 else currentStep + 1
                    val nextStake = if (exceeded) {
                        baseStake
                    } else {
                        MoneyMath.clampStake(currentStake.multiply(lossMult))
                    }
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = nextStake,
                        nextWinStreak = 0,
                        resetTriggerStreak = exceeded,
                        applyCooldown = exceeded,
                        maxStepsExceeded = exceeded
                    )
                }
            }

            "RECOVERY_LADDER" -> {
                val ladder = parseLadder(strategy.customLadderJson)
                val firstStepStake = ladder.firstOrNull()?.let { MoneyMath.clampStake(MoneyMath.ngn(it.stake)) } ?: baseStake
                if (roundWon) {
                    ProgressionStepResult(
                        nextStep = 1,
                        nextStake = firstStepStake,
                        nextWinStreak = currentWinStreak + 1,
                        resetTriggerStreak = true,
                        applyCooldown = false,
                        maxStepsExceeded = false
                    )
                } else {
                    val effectiveMax = if (ladder.isNotEmpty()) ladder.size else maxSteps
                    val exceeded = currentStep >= effectiveMax
                    val nextStep = if (exceeded) 1 else currentStep + 1
                    val nextStake = ladder.firstOrNull { it.step == nextStep }
                        ?.let { MoneyMath.clampStake(MoneyMath.ngn(it.stake)) }
                        ?: if (exceeded) firstStepStake else MoneyMath.clampStake(currentStake.multiply(lossMult))
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = nextStake,
                        nextWinStreak = 0,
                        resetTriggerStreak = exceeded,
                        applyCooldown = exceeded,
                        maxStepsExceeded = exceeded
                    )
                }
            }

            "PAROLI" -> {
                // Reverse Martingale: ride winning streaks up to paroliTargetStreak, reset immediately on loss
                val targetStreak = extra.paroliTargetStreak.coerceAtLeast(1)
                val winMult = MoneyMath.ngn(extra.paroliWinMultiplier).max(MoneyMath.ONE)
                if (roundWon) {
                    val newStreak = currentWinStreak + 1
                    if (newStreak >= targetStreak) {
                        ProgressionStepResult(
                            nextStep = 1,
                            nextStake = baseStake,
                            nextWinStreak = 0,
                            resetTriggerStreak = true,
                            applyCooldown = false,
                            maxStepsExceeded = false
                        )
                    } else {
                        ProgressionStepResult(
                            nextStep = (currentStep + 1).coerceAtMost(targetStreak),
                            nextStake = MoneyMath.clampStake(currentStake.multiply(winMult)),
                            nextWinStreak = newStreak,
                            resetTriggerStreak = false,
                            applyCooldown = false,
                            maxStepsExceeded = false
                        )
                    }
                } else {
                    ProgressionStepResult(
                        nextStep = 1,
                        nextStake = baseStake,
                        nextWinStreak = 0,
                        resetTriggerStreak = true,
                        applyCooldown = true,
                        maxStepsExceeded = false
                    )
                }
            }

            "D_ALEMBERT" -> {
                val lossUnit = MoneyMath.ngn(extra.dAlembertLossUnit).max(MoneyMath.ZERO)
                val winUnit = MoneyMath.ngn(extra.dAlembertWinUnit).max(MoneyMath.ZERO)
                val ceiling = MoneyMath.ngn(extra.dAlembertMaxCeiling).max(baseStake)
                if (roundWon) {
                    val reduced = currentStake.subtract(winUnit).max(baseStake)
                    val nextStep = (currentStep - 1).coerceAtLeast(1)
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = MoneyMath.clampStake(reduced),
                        nextWinStreak = currentWinStreak + 1,
                        resetTriggerStreak = (nextStep == 1),
                        applyCooldown = false,
                        maxStepsExceeded = false
                    )
                } else {
                    val exceeded = currentStep >= maxSteps
                    val increased = currentStake.add(lossUnit).min(ceiling)
                    val nextStep = if (exceeded) 1 else (currentStep + 1).coerceAtMost(maxSteps)
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = if (exceeded) baseStake else MoneyMath.clampStake(increased),
                        nextWinStreak = 0,
                        resetTriggerStreak = exceeded,
                        applyCooldown = exceeded,
                        maxStepsExceeded = exceeded
                    )
                }
            }

            "FIBONACCI" -> {
                // Standard Fibonacci sequence: 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89...
                // On Loss: move +1 forward; abort when exceeding maxSteps
                // On Win: move -2 back (clamped to step 1)
                if (roundWon) {
                    val nextStep = (currentStep - 2).coerceAtLeast(1)
                    val nextStake = MoneyMath.clampStake(baseStake.multiply(BigDecimal.valueOf(fibonacci(nextStep))))
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = nextStake,
                        nextWinStreak = currentWinStreak + 1,
                        resetTriggerStreak = (nextStep == 1),
                        applyCooldown = false,
                        maxStepsExceeded = false
                    )
                } else {
                    val exceeded = currentStep >= maxSteps
                    val nextStep = if (exceeded) 1 else currentStep + 1
                    val nextStake = MoneyMath.clampStake(baseStake.multiply(BigDecimal.valueOf(fibonacci(nextStep))))
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = nextStake,
                        nextWinStreak = 0,
                        resetTriggerStreak = exceeded,
                        applyCooldown = exceeded,
                        maxStepsExceeded = exceeded
                    )
                }
            }

            "FLAT" -> {
                ProgressionStepResult(
                    nextStep = 1,
                    nextStake = baseStake,
                    nextWinStreak = if (roundWon) currentWinStreak + 1 else 0,
                    resetTriggerStreak = true,
                    applyCooldown = !roundWon,
                    maxStepsExceeded = false
                )
            }

            else -> {
                ProgressionStepResult(
                    nextStep = 1,
                    nextStake = baseStake,
                    nextWinStreak = if (roundWon) currentWinStreak + 1 else 0,
                    resetTriggerStreak = true,
                    applyCooldown = !roundWon,
                    maxStepsExceeded = false
                )
            }
        }
    }

    fun advanceAfterOutcome(
        strategy: StrategyConfig,
        currentStep: Int,
        currentStake: BigDecimal,
        currentWinStreak: Int,
        roundWon: Boolean
    ): ProgressionStepResult = advanceAfterOutcome(
        strategy = strategy.toEngineEntity(),
        currentStep = currentStep,
        currentStake = currentStake,
        currentWinStreak = currentWinStreak,
        roundWon = roundWon
    )

    /**
     * Computes the worst-case cumulative capital exposed across maxSteps consecutive losses
     * (used in Strategy Studio's live risk preview strip).
     */
    fun computeMaxExposure(strategy: StrategyConfig): BigDecimal {
        val entity = strategy.toEngineEntity()
        val extra = parseExtra(strategy.extraConfigJson)
        val steps = when (strategy.type) {
            StrategyType.FLAT -> 1
            StrategyType.PAROLI -> 1 // Paroli resets on loss; max downside per cycle is 1x baseStake
            StrategyType.RECOVERY_LADDER -> {
                val ladder = parseLadder(strategy.customLadderJson)
                if (ladder.isNotEmpty()) ladder.size else strategy.maxSteps.coerceIn(1, 20)
            }
            else -> strategy.maxSteps.coerceIn(1, 20)
        }

        var step = 1
        var stake = MoneyMath.clampStake(strategy.baseStake)
        var totalExposure = MoneyMath.ZERO

        repeat(steps) {
            val planned = buildPlannedBets(entity, step, stake)
            val roundRisk = planned.fold(MoneyMath.ZERO) { acc, bet -> acc.add(bet.stake) }
            totalExposure = totalExposure.add(roundRisk).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val next = advanceAfterOutcome(
                strategy = entity,
                currentStep = step,
                currentStake = stake,
                currentWinStreak = 0,
                roundWon = false
            )
            step = next.nextStep
            stake = next.nextStake
            // Guard against wrap-around double counting
            if (it < steps - 1 && step == 1 && strategy.type != StrategyType.FLAT && strategy.type != StrategyType.PAROLI) {
                return totalExposure
            }
        }
        // Keep extra referenced cleanly if needed for Paroli target streak exposure display
        @Suppress("UNUSED_VARIABLE")
        val unused = extra
        return totalExposure
    }

    fun fibonacci(step: Int): Long {
        if (step <= 2) return 1L
        var a = 1L
        var b = 1L
        for (i in 3..step) {
            val c = a + b
            a = b
            b = c
        }
        return b
    }

    private fun StrategyConfig.toEngineEntity(): StrategyEntity = StrategyEntity(
        id = id,
        name = name,
        type = type.name,
        targetOdds = targetOdds,
        waitBelowOdds = waitBelowOdds,
        consecutiveRounds = consecutiveRounds,
        lossCooldownRounds = lossCooldownRounds,
        skipInstantCrash = if (skipInstantCrash) 1 else 0,
        baseStake = baseStake,
        lossMultiplier = lossMultiplier,
        maxSteps = maxSteps,
        panelAssignment = panelAssignment.name,
        takeProfit = takeProfit,
        stopLoss = stopLoss,
        customLadderJson = customLadderJson,
        extraConfigJson = extraConfigJson,
        isTemplate = if (isTemplate) 1 else 0,
        syncedToCloud = if (syncedToCloud) 1 else 0,
        updatedAt = updatedAt
    )
}
