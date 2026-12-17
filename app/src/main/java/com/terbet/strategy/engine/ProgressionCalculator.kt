package com.terbet.strategy.engine

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.LiveLadderRow
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.PlannedBet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Deterministic 8-Strategy & 4-Progression-Mode Engine.
 * All currency and multiplier math uses java.math.BigDecimal (scale 2, HALF_UP)
 * with sportsbook table-limit & rounding increment clamping (zero Float/Double drift).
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

    fun resolveProgressionMode(strategy: StrategyEntity): ProgressionMode {
        if (strategy.type.equals("RECOVERY_LADDER", ignoreCase = true) &&
            strategy.progressionMode.equals("UNIFORM_MULTIPLIER", ignoreCase = true)
        ) {
            return ProgressionMode.CUSTOM_STEP_TABLE
        }
        return runCatching { ProgressionMode.valueOf(strategy.progressionMode.uppercase()) }
            .getOrDefault(ProgressionMode.UNIFORM_MULTIPLIER)
    }

    /**
     * Rounds a stake to the configured increment (e.g. ₦10.00) and enforces table + strategy caps.
     */
    fun roundAndCapStake(
        rawStake: BigDecimal,
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        roundUp: Boolean = false
    ): BigDecimal {
        val cap = strategy.maxSingleBetCap.takeIf { it > MoneyMath.ZERO } ?: MoneyMath.DEFAULT_MAX_TABLE_STAKE
        val effectiveMax = cap.min(MoneyMath.DEFAULT_MAX_TABLE_STAKE).max(MoneyMath.DEFAULT_MIN_TABLE_STAKE)
        val increment = MoneyMath.safeParseNgn(extra.stakeRoundingIncrement, MoneyMath.ZERO)
        val rounded = if (increment > MoneyMath.ZERO) {
            val units = rawStake.divide(increment, 0, if (roundUp) RoundingMode.CEILING else MoneyMath.ROUNDING)
            units.multiply(increment).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        } else {
            rawStake.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        }
        return MoneyMath.clampStake(rounded, MoneyMath.DEFAULT_MIN_TABLE_STAKE, effectiveMax)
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
        val safeStake = roundAndCapStake(
            if (currentStake > MoneyMath.ZERO) currentStake else strategy.baseStake,
            strategy = strategy,
            extra = extra
        )
        val baseOdds = strategy.targetOdds.max(MoneyMath.MIN_ODDS)
        val mode = resolveProgressionMode(strategy)
        val primaryPanel = strategy.betPanelIndex.coerceIn(1, 3).let { idx ->
            if (idx == 1 && strategy.panelAssignment.equals("PANEL_2", ignoreCase = true)) 2 else idx
        }

        if (mode == ProgressionMode.CUSTOM_STEP_TABLE || strategy.type.equals("RECOVERY_LADDER", ignoreCase = true)) {
            val ladder = parseLadder(strategy.customLadderJson)
            val matched = ladder.firstOrNull { it.step == currentStep } ?: ladder.lastOrNull()
            val stake = if (matched != null) {
                roundAndCapStake(MoneyMath.ngn(matched.stake.toString()), strategy, extra)
            } else {
                safeStake
            }
            val odds = if (matched != null) {
                MoneyMath.ngn(matched.targetOdds.toString()).max(MoneyMath.MIN_ODDS)
            } else {
                baseOdds
            }
            return listOf(PlannedBet(panel = primaryPanel, stake = stake, targetOdds = odds))
        }

        return when (strategy.type.uppercase()) {
            "DUAL_HEDGE" -> {
                val panel1Bet = PlannedBet(panel = primaryPanel, stake = safeStake, targetOdds = baseOdds)
                val panel2Stake = roundAndCapStake(MoneyMath.ngn(extra.panel2Stake.toString()), strategy, extra)
                val panel2Odds = MoneyMath.ngn(extra.panel2TargetOdds.toString()).max(MoneyMath.MIN_ODDS)
                val secondaryPanel = if (primaryPanel == 2) 1 else 2
                listOf(panel1Bet, PlannedBet(panel = secondaryPanel, stake = panel2Stake, targetOdds = panel2Odds))
            }

            else -> {
                when (strategy.panelAssignment.uppercase()) {
                    "PANEL_2" -> listOf(PlannedBet(panel = if (strategy.betPanelIndex in 2..3) strategy.betPanelIndex else 2, stake = safeStake, targetOdds = baseOdds))
                    "DUAL" -> listOf(
                        PlannedBet(panel = primaryPanel, stake = safeStake, targetOdds = baseOdds),
                        PlannedBet(
                            panel = if (primaryPanel == 2) 1 else 2,
                            stake = roundAndCapStake(MoneyMath.ngn(extra.panel2Stake.toString()), strategy, extra),
                            targetOdds = MoneyMath.ngn(extra.panel2TargetOdds.toString()).max(MoneyMath.MIN_ODDS)
                        )
                    )
                    else -> listOf(PlannedBet(panel = primaryPanel, stake = safeStake, targetOdds = baseOdds))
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
     * Computes exact Break-Even or Asymmetric or Uniform step stakes for step [step] given prior cumulative spend.
     */
    fun computeStakeForStep(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        step: Int,
        previousStake: BigDecimal,
        cumulativeSpentBeforeStep: BigDecimal
    ): BigDecimal {
        val baseStake = roundAndCapStake(strategy.baseStake, strategy, extra)
        if (step <= 1) return baseStake

        val mode = resolveProgressionMode(strategy)
        return when (mode) {
            ProgressionMode.CUSTOM_STEP_TABLE -> {
                val ladder = parseLadder(strategy.customLadderJson)
                val matched = ladder.firstOrNull { it.step == step }
                if (matched != null) {
                    roundAndCapStake(MoneyMath.ngn(matched.stake.toString()), strategy, extra)
                } else {
                    val mult = strategy.lossMultiplier.max(MoneyMath.ONE)
                    roundAndCapStake(previousStake.multiply(mult), strategy, extra)
                }
            }

            ProgressionMode.BREAK_EVEN_EXACT -> {
                val odds = strategy.targetOdds.max(MoneyMath.MIN_ODDS)
                val profitFactor = odds.subtract(MoneyMath.ONE).max(BigDecimal("0.01"))
                val targetMargin = MoneyMath.safeParseNgn(extra.targetNetMarginPerWin, MoneyMath.ZERO).max(MoneyMath.ZERO)
                val neededRecovery = cumulativeSpentBeforeStep.add(targetMargin)
                val raw = neededRecovery.divide(profitFactor, 4, MoneyMath.ROUNDING)
                roundAndCapStake(raw, strategy, extra, roundUp = true)
            }

            ProgressionMode.ASYMMETRIC_SPLIT -> {
                val pivot = extra.progressionPivotStep.coerceAtLeast(1)
                val tier1 = MoneyMath.safeParseNgn(extra.progressionTier1Multiplier, strategy.lossMultiplier).max(MoneyMath.ONE)
                val tier2 = MoneyMath.safeParseNgn(extra.progressionTier2Multiplier, strategy.lossMultiplier).max(MoneyMath.ONE)
                val chosenMult = if (step <= pivot) tier1 else tier2
                roundAndCapStake(previousStake.multiply(chosenMult), strategy, extra)
            }

            ProgressionMode.UNIFORM_MULTIPLIER -> {
                val lossMult = strategy.lossMultiplier.max(MoneyMath.ONE)
                roundAndCapStake(previousStake.multiply(lossMult), strategy, extra)
            }
        }
    }

    /**
     * Generates a pure-BigDecimal live risk ladder preview for Strategy Studio & Co-Pilot risk checks.
     */
    fun generateLadderPreview(
        strategy: StrategyConfig,
        referenceWalletBalance: BigDecimal = MoneyMath.ngn(50000)
    ): List<LiveLadderRow> {
        val entity = strategy.toEngineEntity()
        val extra = parseExtra(strategy.extraConfigJson)
        val mode = resolveProgressionMode(entity)
        val ladder = if (mode == ProgressionMode.CUSTOM_STEP_TABLE || strategy.type == StrategyType.RECOVERY_LADDER) {
            parseLadder(strategy.customLadderJson)
        } else {
            emptyList()
        }
        val totalSteps = when {
            strategy.type == StrategyType.FLAT -> 1
            ladder.isNotEmpty() -> ladder.size.coerceIn(1, 20)
            else -> strategy.maxSteps.coerceIn(1, 20)
        }
        val safeWallet = referenceWalletBalance.max(MoneyMath.ZERO)
        val riskLimitPct = strategy.maxSequenceRiskPctWallet.max(MoneyMath.ZERO)

        val rows = mutableListOf<LiveLadderRow>()
        var cumulativeSpent = MoneyMath.ZERO
        var prevPrimaryStake = roundAndCapStake(strategy.baseStake, entity, extra)

        for (stepIdx in 1..totalSteps) {
            val stepOdds = if (ladder.isNotEmpty()) {
                val item = ladder.firstOrNull { it.step == stepIdx }
                item?.let { MoneyMath.ngn(it.targetOdds.toString()).max(MoneyMath.MIN_ODDS) } ?: strategy.targetOdds.max(MoneyMath.MIN_ODDS)
            } else {
                strategy.targetOdds.max(MoneyMath.MIN_ODDS)
            }

            val stepPrimaryStake = when {
                strategy.type == StrategyType.FIBONACCI -> {
                    roundAndCapStake(strategy.baseStake.multiply(BigDecimal.valueOf(fibonacci(stepIdx))), entity, extra)
                }
                strategy.type == StrategyType.D_ALEMBERT -> {
                    val unit = MoneyMath.ngn(extra.dAlembertLossUnit.toString()).max(MoneyMath.ZERO)
                    val ceiling = MoneyMath.ngn(extra.dAlembertMaxCeiling.toString()).max(strategy.baseStake)
                    val raw = strategy.baseStake.add(unit.multiply(BigDecimal.valueOf((stepIdx - 1).toLong()))).min(ceiling)
                    roundAndCapStake(raw, entity, extra)
                }
                strategy.type == StrategyType.PAROLI -> {
                    if (stepIdx == 1) roundAndCapStake(strategy.baseStake, entity, extra)
                    else {
                        val winMult = MoneyMath.ngn(extra.paroliWinMultiplier.toString()).max(MoneyMath.ONE)
                        roundAndCapStake(prevPrimaryStake.multiply(winMult), entity, extra)
                    }
                }
                else -> computeStakeForStep(
                    strategy = entity,
                    extra = extra,
                    step = stepIdx,
                    previousStake = prevPrimaryStake,
                    cumulativeSpentBeforeStep = cumulativeSpent
                )
            }

            val secondaryStake = if (strategy.type == StrategyType.DUAL_HEDGE || strategy.panelAssignment.name == "DUAL") {
                roundAndCapStake(MoneyMath.ngn(extra.panel2Stake.toString()), entity, extra)
            } else {
                MoneyMath.ZERO
            }
            val totalStepStake = stepPrimaryStake.add(secondaryStake).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            cumulativeSpent = cumulativeSpent.add(totalStepStake).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)

            val payoutOnWin = stepPrimaryStake.multiply(stepOdds).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val netProfitOnWin = payoutOnWin.subtract(cumulativeSpent).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val pctRisked = if (safeWallet > MoneyMath.ZERO) {
                cumulativeSpent.multiply(BigDecimal("100"))
                    .divide(safeWallet, MoneyMath.SCALE, MoneyMath.ROUNDING)
            } else {
                MoneyMath.ZERO
            }

            rows.add(
                LiveLadderRow(
                    step = stepIdx,
                    betStake = totalStepStake,
                    targetOdds = stepOdds,
                    cumulativeSpent = cumulativeSpent,
                    payoutOnWin = payoutOnWin,
                    netProfitOnWin = netProfitOnWin,
                    percentOfWalletRisked = pctRisked,
                    exceedsRiskThreshold = safeWallet > MoneyMath.ZERO && riskLimitPct > MoneyMath.ZERO && pctRisked > riskLimitPct,
                    exceedsWalletBalance = safeWallet > MoneyMath.ZERO && cumulativeSpent > safeWallet
                )
            )
            prevPrimaryStake = stepPrimaryStake
        }

        return rows
    }

    /**
     * Advances progression state after a round settles as WIN or LOSS.
     */
    fun advanceAfterOutcome(
        strategy: StrategyEntity,
        currentStep: Int,
        currentStake: BigDecimal,
        currentWinStreak: Int,
        roundWon: Boolean,
        cumulativeSpentSoFar: BigDecimal? = null
    ): ProgressionStepResult {
        val extra = parseExtra(strategy.extraConfigJson)
        val baseStake = roundAndCapStake(strategy.baseStake, strategy, extra)
        val lossMult = strategy.lossMultiplier.max(MoneyMath.ONE)
        val maxSteps = strategy.maxSteps.coerceAtLeast(1)
        val mode = resolveProgressionMode(strategy)

        // Explicit 4-mode override when strategy is Martingale / Volatility Pause / Dual Hedge / Recovery Ladder
        val usesCore4Mode = strategy.type.uppercase() in setOf(
            "MARTINGALE",
            "VOLATILITY_PAUSE",
            "DUAL_HEDGE",
            "RECOVERY_LADDER"
        )

        if (usesCore4Mode) {
            val ladder = if (mode == ProgressionMode.CUSTOM_STEP_TABLE || strategy.type.equals("RECOVERY_LADDER", true)) {
                parseLadder(strategy.customLadderJson)
            } else {
                emptyList()
            }
            val step1Stake = ladder.firstOrNull()?.let {
                roundAndCapStake(MoneyMath.ngn(it.stake.toString()), strategy, extra)
            } ?: baseStake
            val effectiveMax = if (ladder.isNotEmpty()) ladder.size else maxSteps

            return if (roundWon) {
                ProgressionStepResult(
                    nextStep = 1,
                    nextStake = step1Stake,
                    nextWinStreak = currentWinStreak + 1,
                    resetTriggerStreak = true,
                    applyCooldown = false,
                    maxStepsExceeded = false
                )
            } else {
                val exceeded = currentStep >= effectiveMax
                val nextStep = if (exceeded) 1 else currentStep + 1
                val priorCum = cumulativeSpentSoFar ?: run {
                    var sum = MoneyMath.ZERO
                    var s = baseStake
                    for (idx in 1..currentStep) {
                        val iterStake = computeStakeForStep(strategy, extra, idx, s, sum)
                        sum = sum.add(iterStake)
                        s = iterStake
                    }
                    sum
                }
                val nextStake = if (exceeded) {
                    step1Stake
                } else {
                    computeStakeForStep(
                        strategy = strategy,
                        extra = extra,
                        step = nextStep,
                        previousStake = currentStake,
                        cumulativeSpentBeforeStep = priorCum
                    )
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

        return when (strategy.type.uppercase()) {
            "PAROLI" -> {
                val targetStreak = extra.paroliTargetStreak.coerceAtLeast(1)
                val winMult = MoneyMath.ngn(extra.paroliWinMultiplier.toString()).max(MoneyMath.ONE)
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
                            nextStake = roundAndCapStake(currentStake.multiply(winMult), strategy, extra),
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
                val lossUnit = MoneyMath.ngn(extra.dAlembertLossUnit.toString()).max(MoneyMath.ZERO)
                val winUnit = MoneyMath.ngn(extra.dAlembertWinUnit.toString()).max(MoneyMath.ZERO)
                val ceiling = MoneyMath.ngn(extra.dAlembertMaxCeiling.toString()).max(baseStake)
                if (roundWon) {
                    val reduced = currentStake.subtract(winUnit).max(baseStake)
                    val nextStep = (currentStep - 1).coerceAtLeast(1)
                    ProgressionStepResult(
                        nextStep = nextStep,
                        nextStake = roundAndCapStake(reduced, strategy, extra),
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
                        nextStake = if (exceeded) baseStake else roundAndCapStake(increased, strategy, extra),
                        nextWinStreak = 0,
                        resetTriggerStreak = exceeded,
                        applyCooldown = exceeded,
                        maxStepsExceeded = exceeded
                    )
                }
            }

            "FIBONACCI" -> {
                if (roundWon) {
                    val nextStep = (currentStep - 2).coerceAtLeast(1)
                    val nextStake = roundAndCapStake(baseStake.multiply(BigDecimal.valueOf(fibonacci(nextStep))), strategy, extra)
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
                    val nextStake = roundAndCapStake(baseStake.multiply(BigDecimal.valueOf(fibonacci(nextStep))), strategy, extra)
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
                val exceeded = !roundWon && currentStep >= maxSteps
                val nextStep = if (roundWon || exceeded) 1 else currentStep + 1
                val nextStake = if (roundWon || exceeded) baseStake else roundAndCapStake(currentStake.multiply(lossMult), strategy, extra)
                ProgressionStepResult(
                    nextStep = nextStep,
                    nextStake = nextStake,
                    nextWinStreak = if (roundWon) currentWinStreak + 1 else 0,
                    resetTriggerStreak = roundWon || exceeded,
                    applyCooldown = !roundWon && exceeded,
                    maxStepsExceeded = exceeded
                )
            }
        }
    }

    fun advanceAfterOutcome(
        strategy: StrategyConfig,
        currentStep: Int,
        currentStake: BigDecimal,
        currentWinStreak: Int,
        roundWon: Boolean,
        cumulativeSpentSoFar: BigDecimal? = null
    ): ProgressionStepResult = advanceAfterOutcome(
        strategy = strategy.toEngineEntity(),
        currentStep = currentStep,
        currentStake = currentStake,
        currentWinStreak = currentWinStreak,
        roundWon = roundWon,
        cumulativeSpentSoFar = cumulativeSpentSoFar
    )

    /**
     * Computes the worst-case cumulative capital exposed across maxSteps consecutive losses
     * (used in Strategy Studio's live risk preview strip).
     */
    fun computeMaxExposure(strategy: StrategyConfig): BigDecimal {
        val rows = generateLadderPreview(strategy)
        return rows.lastOrNull()?.cumulativeSpent ?: MoneyMath.ZERO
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
        progressionMode = progressionMode.name,
        betPanelIndex = betPanelIndex,
        coldPauseEnabled = if (coldPauseEnabled) 1 else 0,
        coldPauseAfterStep = coldPauseAfterStep,
        maxSingleBetCap = maxSingleBetCap,
        maxSequenceRiskPctWallet = maxSequenceRiskPctWallet,
        onMaxStepLossAction = onMaxStepLossAction.name,
        isTemplate = if (isTemplate) 1 else 0,
        syncedToCloud = if (syncedToCloud) 1 else 0,
        updatedAt = updatedAt
    )
}
