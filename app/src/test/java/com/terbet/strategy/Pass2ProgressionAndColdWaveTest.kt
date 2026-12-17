package com.terbet.strategy

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pass2ProgressionAndColdWaveTest {

    private val calculator = ProgressionCalculator()

    private fun baseEntity(
        progressionMode: ProgressionMode = ProgressionMode.UNIFORM_MULTIPLIER,
        betPanelIndex: Int = 1,
        maxSingleBetCap: String = "15000",
        maxSeqRiskPct: String = "40",
        extra: ExtraStrategyConfig = ExtraStrategyConfig(),
        customLadderJson: String? = null
    ) = StrategyEntity(
        id = "strat_p2",
        name = "Pass 2 Strategy",
        type = StrategyType.MARTINGALE.name,
        targetOdds = MoneyMath.ngn("1.50"),
        waitBelowOdds = MoneyMath.ngn("1.50"),
        consecutiveRounds = 3,
        lossCooldownRounds = 1,
        skipInstantCrash = 1,
        baseStake = MoneyMath.ngn(100),
        lossMultiplier = MoneyMath.ngn("2.20"),
        maxSteps = 5,
        panelAssignment = PanelAssignment.PANEL_1.name,
        takeProfit = MoneyMath.ngn(4000),
        stopLoss = MoneyMath.ngn(3000),
        customLadderJson = customLadderJson,
        extraConfigJson = calculator.encodeExtra(extra),
        progressionMode = progressionMode.name,
        betPanelIndex = betPanelIndex,
        coldPauseEnabled = 1,
        coldPauseAfterStep = 3,
        maxSingleBetCap = MoneyMath.ngn(maxSingleBetCap),
        maxSequenceRiskPctWallet = MoneyMath.ngn(maxSeqRiskPct),
        updatedAt = 0L
    )

    @Test
    fun breakEvenExact_computesRecoveryWithTargetMarginAndRoundingIncrement() {
        val extra = ExtraStrategyConfig(
            targetNetMarginPerWin = "25.00",
            stakeRoundingIncrement = "10.00"
        )
        val strat = baseEntity(
            progressionMode = ProgressionMode.BREAK_EVEN_EXACT,
            extra = extra
        )
        // Step 2: prior cumulative = 100.00, targetMargin = 25.00 => needed = 125.00 / (1.50 - 1.00) = 250.00
        val step2Stake = calculator.computeStakeForStep(
            strategy = strat,
            extra = extra,
            step = 2,
            previousStake = MoneyMath.ngn(100),
            cumulativeSpentBeforeStep = MoneyMath.ngn(100)
        )
        assertEquals(MoneyMath.ngn("250.00"), step2Stake)

        // Step 3: prior cumulative = 350.00, targetMargin = 25.00 => 375.00 / 0.50 = 750.00
        val step3Stake = calculator.computeStakeForStep(
            strategy = strat,
            extra = extra,
            step = 3,
            previousStake = step2Stake,
            cumulativeSpentBeforeStep = MoneyMath.ngn(350)
        )
        assertEquals(MoneyMath.ngn("750.00"), step3Stake)
    }

    @Test
    fun asymmetricSplit_switchesMultipliersCleanlyAtPivotStep() {
        val extra = ExtraStrategyConfig(
            progressionPivotStep = 3,
            progressionTier1Multiplier = "2.00",
            progressionTier2Multiplier = "3.00",
            stakeRoundingIncrement = "10.00"
        )
        val strat = baseEntity(
            progressionMode = ProgressionMode.ASYMMETRIC_SPLIT,
            extra = extra
        )
        val step2 = calculator.computeStakeForStep(strat, extra, step = 2, previousStake = MoneyMath.ngn(100), cumulativeSpentBeforeStep = MoneyMath.ngn(100))
        val step3 = calculator.computeStakeForStep(strat, extra, step = 3, previousStake = step2, cumulativeSpentBeforeStep = MoneyMath.ngn(300))
        val step4 = calculator.computeStakeForStep(strat, extra, step = 4, previousStake = step3, cumulativeSpentBeforeStep = MoneyMath.ngn(700))

        assertEquals(MoneyMath.ngn("200.00"), step2)
        assertEquals(MoneyMath.ngn("400.00"), step3)
        // Step 4 exceeds pivot=3, so uses Tier 2 multiplier 3.00x
        assertEquals(MoneyMath.ngn("1200.00"), step4)
    }

    @Test
    fun buildPlannedBets_supportsPanel3SlotAndRespectsMaxSingleBetCap() {
        val ladder = listOf(
            CustomLadderStep(1, 100.0, 1.50),
            CustomLadderStep(2, 5000.0, 1.80)
        )
        val strat = baseEntity(
            progressionMode = ProgressionMode.CUSTOM_STEP_TABLE,
            betPanelIndex = 3,
            maxSingleBetCap = "1200",
            customLadderJson = calculator.encodeLadder(ladder)
        )
        val bets = calculator.buildPlannedBets(strat, currentStep = 2, currentStake = MoneyMath.ngn(5000))
        assertEquals(1, bets.size)
        assertEquals(3, bets.first().panel)
        assertEquals(MoneyMath.ngn("1200.00"), bets.first().stake)
        assertEquals(MoneyMath.ngn("1.80"), bets.first().targetOdds)
    }

    @Test
    fun generateLadderPreview_flagsRiskThresholdAndWalletOverflow() {
        val config = StrategyConfig(
            id = "s_preview",
            name = "Preview Test",
            type = StrategyType.MARTINGALE,
            targetOdds = MoneyMath.ngn("1.50"),
            waitBelowOdds = MoneyMath.ngn("1.50"),
            consecutiveRounds = 3,
            lossCooldownRounds = 1,
            skipInstantCrash = true,
            baseStake = MoneyMath.ngn(100),
            lossMultiplier = MoneyMath.ngn("3.00"),
            maxSteps = 4,
            panelAssignment = PanelAssignment.PANEL_1,
            takeProfit = MoneyMath.ngn(4000),
            stopLoss = MoneyMath.ngn(3000),
            maxSequenceRiskPctWallet = MoneyMath.ngn(30)
        )
        // Cumulative spend: S1=100 (10%), S2=400 (40% > 30%), S3=1300 (>1000 wallet)
        val rows = calculator.generateLadderPreview(config, referenceWalletBalance = MoneyMath.ngn(1000))
        assertEquals(4, rows.size)
        assertFalse(rows[0].exceedsRiskThreshold)
        assertFalse(rows[0].exceedsWalletBalance)
        assertTrue(rows[1].exceedsRiskThreshold)
        assertFalse(rows[1].exceedsWalletBalance)
        assertTrue(rows[2].exceedsRiskThreshold)
        assertTrue(rows[2].exceedsWalletBalance)
    }
}
