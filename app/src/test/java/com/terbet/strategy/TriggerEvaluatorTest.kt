package com.terbet.strategy

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.engine.TriggerEvaluator
import com.terbet.strategy.model.ExtraStrategyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerEvaluatorTest {

    private val evaluator = TriggerEvaluator()

    private fun volatilityStrategy(
        type: String = "VOLATILITY_PAUSE",
        skipInstant: Int = 1
    ) = StrategyEntity(
        id = "strat_vol",
        name = "Volatility Pause",
        type = type,
        targetOdds = MoneyMath.ngn("1.50"),
        waitBelowOdds = MoneyMath.ngn("1.50"),
        consecutiveRounds = 3,
        lossCooldownRounds = 1,
        skipInstantCrash = skipInstant,
        baseStake = MoneyMath.ngn(100),
        lossMultiplier = MoneyMath.ngn("2.00"),
        maxSteps = 5,
        panelAssignment = "PANEL_1",
        takeProfit = MoneyMath.ngn(3000),
        stopLoss = MoneyMath.ngn(2000),
        updatedAt = 0L
    )

    @Test
    fun updateStreak_belowMode_incrementsBelowThresholdAndResetsAtOrAbove() {
        val threshold = MoneyMath.ngn("1.50")
        var streak = 0
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("1.12"), threshold, "BELOW")
        assertEquals(1, streak)
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("1.34"), threshold, "BELOW")
        assertEquals(2, streak)
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("1.49"), threshold, "BELOW")
        assertEquals(3, streak)

        // Hit 1.50x or higher -> resets streak to 0
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("1.50"), threshold, "BELOW")
        assertEquals(0, streak)
    }

    @Test
    fun updateStreak_aboveMomentumMode_incrementsAtOrAboveThreshold() {
        val threshold = MoneyMath.ngn("2.00")
        var streak = 0
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("2.00"), threshold, "ABOVE")
        assertEquals(1, streak)
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("4.35"), threshold, "ABOVE")
        assertEquals(2, streak)
        streak = evaluator.updateStreak(streak, MoneyMath.ngn("1.99"), threshold, "ABOVE")
        assertEquals(0, streak)
    }

    @Test
    fun shouldSkipInstantCrash_skips1_00xOnlyWhenEnabled() {
        val enabledStrat = volatilityStrategy(skipInstant = 1)
        val disabledStrat = volatilityStrategy(skipInstant = 0)

        assertTrue(evaluator.shouldSkipInstantCrash(enabledStrat, MoneyMath.ngn("1.00")))
        assertFalse(evaluator.shouldSkipInstantCrash(enabledStrat, MoneyMath.ngn("1.01")))
        assertFalse(evaluator.shouldSkipInstantCrash(disabledStrat, MoneyMath.ngn("1.00")))
    }

    @Test
    fun volatilityMetaFilter_pausesDuringColdStreak_andPassesWhenHealthy() {
        val strat = volatilityStrategy("VOLATILITY_PAUSE")
        val extra = ExtraStrategyConfig(
            volatilityLookbackRounds = 20,
            volatilityMinHitRatePercent = 45,
            enableVolatilityFilter = true
        )

        // Warmup (< 20 rounds) -> passes
        val shortHistory = List(10) { MoneyMath.ngn("1.10") }
        assertTrue(evaluator.passesVolatilityFilter(shortHistory, strat, extra))

        // Cold streak: only 6/20 rounds >= 1.50x (30% < 45%) -> PAUSE (false)
        val coldHistory = List(14) { MoneyMath.ngn("1.20") } + List(6) { MoneyMath.ngn("1.80") }
        assertFalse(evaluator.passesVolatilityFilter(coldHistory, strat, extra))

        // Healthy streak: 10/20 rounds >= 1.50x (50% >= 45%) -> PASS (true)
        val healthyHistory = List(10) { MoneyMath.ngn("1.20") } + List(10) { MoneyMath.ngn("2.10") }
        assertTrue(evaluator.passesVolatilityFilter(healthyHistory, strat, extra))
    }
}
