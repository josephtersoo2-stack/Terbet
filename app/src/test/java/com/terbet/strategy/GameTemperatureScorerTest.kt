package com.terbet.strategy

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.scout.GameTemperatureScorer
import com.terbet.strategy.scout.VolatilityRegime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTemperatureScorerTest {

    private val scorer = GameTemperatureScorer()

    private fun sampleStrategy(targetOdds: String = "1.50", consecutiveRounds: Int = 3): StrategyEntity {
        return StrategyEntity(
            id = "strat-test",
            name = "Test Strategy",
            type = "MARTINGALE",
            targetOdds = MoneyMath.ngn(targetOdds),
            waitBelowOdds = MoneyMath.ngn("1.50"),
            consecutiveRounds = consecutiveRounds,
            lossCooldownRounds = 1,
            skipInstantCrash = 1,
            baseStake = MoneyMath.ngn(100),
            lossMultiplier = MoneyMath.ngn("2.0"),
            maxSteps = 5,
            panelAssignment = "PANEL_1",
            takeProfit = MoneyMath.ngn(5000),
            stopLoss = MoneyMath.ngn(5000),
            updatedAt = 0L
        )
    }

    @Test
    fun score_classifiesColdBleedOnHeavySub120Cluster() {
        val multipliers = listOf(
            1.02, 1.15, 1.08, 1.19, 1.35, 1.05, 1.10, 1.40, 1.25, 1.12,
            1.60, 1.22, 1.09, 1.31, 1.44
        )
        val result = scorer.score(
            tabId = "tab-cold",
            recentMultipliers = multipliers,
            currentTriggerStreak = 1,
            strategy = sampleStrategy()
        )

        assertEquals(VolatilityRegime.COLD_BLEED, result.volatilityRegime)
        assertTrue(result.cold1xCountLast10 >= 4)
        assertTrue(result.triggerProximityScore in 0f..1f)
    }

    @Test
    fun score_classifiesHotSpikeOnStrongSpikesAndHitRate() {
        val multipliers = listOf(
            6.40, 2.30, 8.15, 1.95, 5.20, 2.10, 1.85, 3.40, 1.75, 2.60,
            1.90, 2.20, 4.10, 1.65, 2.50
        )
        val result = scorer.score(
            tabId = "tab-hot",
            recentMultipliers = multipliers,
            currentTriggerStreak = 0,
            strategy = sampleStrategy()
        )

        assertEquals(VolatilityRegime.HOT_SPIKE, result.volatilityRegime)
        assertTrue(result.hitRateLast20 >= 0.80f)
        assertTrue(result.meanMultiplierLast15 >= 2.6f)
    }

    @Test
    fun score_classifiesSteadyMidOnConsistentMidRangeRounds() {
        val multipliers = listOf(
            1.85, 2.10, 1.65, 2.40, 1.90, 1.72, 2.25, 1.60, 2.05, 1.80,
            1.95, 2.15, 1.70, 2.30, 1.88
        )
        val result = scorer.score(
            tabId = "tab-steady",
            recentMultipliers = multipliers,
            currentTriggerStreak = 0,
            strategy = sampleStrategy()
        )

        assertEquals(VolatilityRegime.STEADY_MID, result.volatilityRegime)
        assertEquals(0, result.cold1xCountLast10)
    }

    @Test
    fun score_triggerProximityRisesWithTriggerStreakAndStaysWithinBounds() {
        val multipliers = listOf(1.30, 1.40, 1.80, 2.10, 1.65, 1.95, 1.75, 2.00, 1.55, 1.85)
        val strategy = sampleStrategy(consecutiveRounds = 3)

        val lowStreak = scorer.score("tab-1", multipliers, currentTriggerStreak = 0, strategy = strategy)
        val highStreak = scorer.score("tab-1", multipliers, currentTriggerStreak = 3, strategy = strategy)
        val overStreak = scorer.score("tab-1", multipliers, currentTriggerStreak = 99, strategy = strategy)

        assertTrue(highStreak.triggerProximityScore > lowStreak.triggerProximityScore)
        assertTrue(lowStreak.triggerProximityScore in 0f..1f)
        assertTrue(highStreak.triggerProximityScore in 0f..1f)
        assertTrue(overStreak.triggerProximityScore in 0f..1f)
    }
}
