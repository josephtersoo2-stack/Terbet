package com.terbet.strategy

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ProgressionCalculatorTest {

    private val calculator = ProgressionCalculator()

    private fun baseEntity(
        type: String,
        baseStake: BigDecimal = MoneyMath.ngn(100),
        lossMultiplier: BigDecimal = MoneyMath.ngn("2.20"),
        maxSteps: Int = 6,
        panelAssignment: String = "PANEL_1",
        customLadderJson: String? = null,
        extraConfigJson: String? = null
    ) = StrategyEntity(
        id = "test_$type",
        name = "Test $type",
        type = type,
        targetOdds = MoneyMath.ngn("1.50"),
        waitBelowOdds = MoneyMath.ngn("1.50"),
        consecutiveRounds = 3,
        lossCooldownRounds = 1,
        skipInstantCrash = 1,
        baseStake = baseStake,
        lossMultiplier = lossMultiplier,
        maxSteps = maxSteps,
        panelAssignment = panelAssignment,
        takeProfit = MoneyMath.ngn(4000),
        stopLoss = MoneyMath.ngn(3000),
        customLadderJson = customLadderJson,
        extraConfigJson = extraConfigJson,
        updatedAt = 0L
    )

    @Test
    fun martingale_scalesBy2_2xOnLosses_andResetsOnWin() {
        val strat = baseEntity(
            type = "MARTINGALE",
            baseStake = MoneyMath.ngn(100),
            lossMultiplier = MoneyMath.ngn("2.20"),
            maxSteps = 4,
            extraConfigJson = calculator.encodeExtra(ExtraStrategyConfig(stakeRoundingIncrement = "0.00"))
        )

        val step2 = calculator.advanceAfterOutcome(strat, 1, MoneyMath.ngn(100), 0, roundWon = false)
        assertEquals(2, step2.nextStep)
        assertEquals(MoneyMath.ngn("220.00"), step2.nextStake)

        val step3 = calculator.advanceAfterOutcome(strat, 2, step2.nextStake, 0, roundWon = false)
        assertEquals(3, step3.nextStep)
        assertEquals(MoneyMath.ngn("484.00"), step3.nextStake)

        val onWin = calculator.advanceAfterOutcome(strat, 3, step3.nextStake, 0, roundWon = true)
        assertEquals(1, onWin.nextStep)
        assertEquals(MoneyMath.ngn("100.00"), onWin.nextStake)
        assertTrue(onWin.resetTriggerStreak)
    }

    @Test
    fun martingale_wrapsToStep1_afterMaxStepsReached() {
        val strat = baseEntity("MARTINGALE", maxSteps = 3)
        val afterMax = calculator.advanceAfterOutcome(strat, 3, MoneyMath.ngn(484), 0, roundWon = false)
        assertEquals(1, afterMax.nextStep)
        assertEquals(MoneyMath.ngn("100.00"), afterMax.nextStake)
    }

    @Test
    fun recoveryLadder_usesExactCustomStepStakesAndOdds() {
        val ladder = listOf(
            CustomLadderStep(1, 150.0, 1.50),
            CustomLadderStep(2, 350.0, 1.80),
            CustomLadderStep(3, 800.0, 2.10)
        )
        val strat = baseEntity(
            type = "RECOVERY_LADDER",
            baseStake = MoneyMath.ngn(150),
            maxSteps = 3,
            customLadderJson = calculator.encodeLadder(ladder)
        )

        val bet2 = calculator.buildPlannedBets(strat, currentStep = 2, currentStake = MoneyMath.ngn(350))
        assertEquals(1, bet2.size)
        assertEquals(MoneyMath.ngn("350.00"), bet2.first().stake)
        assertEquals(MoneyMath.ngn("1.80"), bet2.first().targetOdds)

        val nextAfterLoss = calculator.advanceAfterOutcome(strat, 2, MoneyMath.ngn(350), 0, roundWon = false)
        assertEquals(3, nextAfterLoss.nextStep)
        assertEquals(MoneyMath.ngn("800.00"), nextAfterLoss.nextStake)
    }

    @Test
    fun paroli_doublesOnWinUpToTargetStreak_andResetsOnLoss() {
        val extra = calculator.encodeExtra(ExtraStrategyConfig(paroliWinMultiplier = 2.0, paroliTargetStreak = 3))
        val strat = baseEntity("PAROLI", baseStake = MoneyMath.ngn(200), extraConfigJson = extra)

        val win1 = calculator.advanceAfterOutcome(strat, 1, MoneyMath.ngn(200), 0, roundWon = true)
        assertEquals(2, win1.nextStep)
        assertEquals(MoneyMath.ngn("400.00"), win1.nextStake)
        assertEquals(1, win1.nextWinStreak)

        val win2 = calculator.advanceAfterOutcome(strat, 2, win1.nextStake, win1.nextWinStreak, roundWon = true)
        assertEquals(3, win2.nextStep)
        assertEquals(MoneyMath.ngn("800.00"), win2.nextStake)
        assertEquals(2, win2.nextWinStreak)

        // Reaching target streak 3 locks profit and resets to base stake
        val win3 = calculator.advanceAfterOutcome(strat, 3, win2.nextStake, win2.nextWinStreak, roundWon = true)
        assertEquals(1, win3.nextStep)
        assertEquals(MoneyMath.ngn("200.00"), win3.nextStake)
        assertEquals(0, win3.nextWinStreak)

        // Loss resets immediately
        val loss = calculator.advanceAfterOutcome(strat, 2, MoneyMath.ngn(400), 1, roundWon = false)
        assertEquals(1, loss.nextStep)
        assertEquals(MoneyMath.ngn("200.00"), loss.nextStake)
    }

    @Test
    fun dAlembert_addsLossUnit_subtractsWinUnit_andRespectsCeiling() {
        val extra = calculator.encodeExtra(
            ExtraStrategyConfig(dAlembertLossUnit = 50.0, dAlembertWinUnit = 50.0, dAlembertMaxCeiling = 200.0)
        )
        val strat = baseEntity("D_ALEMBERT", baseStake = MoneyMath.ngn(100), maxSteps = 5, extraConfigJson = extra)

        val loss1 = calculator.advanceAfterOutcome(strat, 1, MoneyMath.ngn(100), 0, roundWon = false)
        assertEquals(MoneyMath.ngn("150.00"), loss1.nextStake)

        val loss2 = calculator.advanceAfterOutcome(strat, 2, loss1.nextStake, 0, roundWon = false)
        assertEquals(MoneyMath.ngn("200.00"), loss2.nextStake)

        // Clamped at ceiling ₦200
        val loss3 = calculator.advanceAfterOutcome(strat, 3, loss2.nextStake, 0, roundWon = false)
        assertEquals(MoneyMath.ngn("200.00"), loss3.nextStake)

        // Win reduces by ₦50 back to ₦150
        val win1 = calculator.advanceAfterOutcome(strat, 4, loss3.nextStake, 0, roundWon = true)
        assertEquals(MoneyMath.ngn("150.00"), win1.nextStake)
    }

    @Test
    fun fibonacci_movesPlus1OnLoss_andMinus2OnWin() {
        val strat = baseEntity("FIBONACCI", baseStake = MoneyMath.ngn(100), maxSteps = 7)

        // Sequence: 1, 1, 2, 3, 5, 8, 13
        val s2 = calculator.advanceAfterOutcome(strat, 1, MoneyMath.ngn(100), 0, roundWon = false)
        assertEquals(2, s2.nextStep)
        assertEquals(MoneyMath.ngn("100.00"), s2.nextStake)

        val s3 = calculator.advanceAfterOutcome(strat, 2, s2.nextStake, 0, roundWon = false)
        assertEquals(3, s3.nextStep)
        assertEquals(MoneyMath.ngn("200.00"), s3.nextStake)

        val s4 = calculator.advanceAfterOutcome(strat, 3, s3.nextStake, 0, roundWon = false)
        assertEquals(4, s4.nextStep)
        assertEquals(MoneyMath.ngn("300.00"), s4.nextStake)

        val s5 = calculator.advanceAfterOutcome(strat, 4, s4.nextStake, 0, roundWon = false)
        assertEquals(5, s5.nextStep)
        assertEquals(MoneyMath.ngn("500.00"), s5.nextStake)

        // Win at Step 5 moves back 2 steps -> Step 3 (2x base = ₦200)
        val afterWin = calculator.advanceAfterOutcome(strat, 5, s5.nextStake, 0, roundWon = true)
        assertEquals(3, afterWin.nextStep)
        assertEquals(MoneyMath.ngn("200.00"), afterWin.nextStake)
    }

    @Test
    fun dualHedge_buildsTwoIndependentPanelBets() {
        val extra = calculator.encodeExtra(ExtraStrategyConfig(panel2Stake = 120.0, panel2TargetOdds = 3.50))
        val strat = baseEntity("DUAL_HEDGE", baseStake = MoneyMath.ngn(250), panelAssignment = "DUAL", extraConfigJson = extra)

        val bets = calculator.buildPlannedBets(strat, currentStep = 1, currentStake = MoneyMath.ngn(250))
        assertEquals(2, bets.size)
        assertEquals(1, bets[0].panel)
        assertEquals(MoneyMath.ngn("250.00"), bets[0].stake)
        assertEquals(MoneyMath.ngn("1.50"), bets[0].targetOdds)
        assertEquals(2, bets[1].panel)
        assertEquals(MoneyMath.ngn("120.00"), bets[1].stake)
        assertEquals(MoneyMath.ngn("3.50"), bets[1].targetOdds)
    }

    @Test
    fun flatStrategy_neverEscalatesStake() {
        val strat = baseEntity("FLAT", baseStake = MoneyMath.ngn(250), maxSteps = 1)
        val afterLoss = calculator.advanceAfterOutcome(strat, 1, MoneyMath.ngn(250), 0, roundWon = false)
        assertEquals(1, afterLoss.nextStep)
        assertEquals(MoneyMath.ngn("250.00"), afterLoss.nextStake)
    }

    @Test
    fun tableLimits_clampStakesBetween10And150000() {
        assertEquals(MoneyMath.ngn("10.00"), MoneyMath.clampStake(MoneyMath.ngn("5.00")))
        assertEquals(MoneyMath.ngn("150000.00"), MoneyMath.clampStake(MoneyMath.ngn("250000.00")))
    }

    @Test
    fun bigDecimalMath_zeroRoundingDriftAcross1000Rounds() {
        val strat = baseEntity("MARTINGALE", baseStake = MoneyMath.ngn("100.00"), lossMultiplier = MoneyMath.ngn("2.15"), maxSteps = 5)
        var step = 1
        var stake = MoneyMath.ngn("100.00")
        var netPnl = MoneyMath.ZERO
        var winStreak = 0

        repeat(1000) { idx ->
            val won = (idx % 3 == 2)
            val pnl = if (won) MoneyMath.computeWinPnl(stake, strat.targetOdds) else MoneyMath.computeLossPnl(stake)
            netPnl = netPnl.add(pnl)
            assertEquals(2, netPnl.scale())
            val res = calculator.advanceAfterOutcome(strat, step, stake, winStreak, won)
            step = res.nextStep
            stake = res.nextStake
            winStreak = res.nextWinStreak
            assertEquals(2, stake.scale())
        }
    }

    @Test
    fun computeMaxExposure_calculatesExactCumulativeMartingaleRisk() {
        val config = StrategyConfig(
            id = "s1",
            name = "Martingale 3-Step",
            type = StrategyType.MARTINGALE,
            targetOdds = MoneyMath.ngn("1.50"),
            waitBelowOdds = MoneyMath.ngn("1.50"),
            consecutiveRounds = 3,
            lossCooldownRounds = 1,
            skipInstantCrash = true,
            baseStake = MoneyMath.ngn(100),
            lossMultiplier = MoneyMath.ngn("2.00"),
            maxSteps = 3,
            panelAssignment = PanelAssignment.PANEL_1,
            takeProfit = MoneyMath.ngn(4000),
            stopLoss = MoneyMath.ngn(3000)
        )
        // Step 1: 100 + Step 2: 200 + Step 3: 400 = ₦700.00
        assertEquals(MoneyMath.ngn("700.00"), calculator.computeMaxExposure(config))
    }
}
