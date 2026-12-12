package com.terbet.strategy.scout

import com.terbet.core.database.StrategyEntity
import kotlin.math.sqrt

enum class VolatilityRegime {
    COLD_BLEED,
    CHOPPY,
    STEADY_MID,
    HOT_SPIKE
}

data class TabTemperatureMetrics(
    val tabId: String,
    val hitRateLast20: Float,
    val cold1xCountLast10: Int,
    val meanMultiplierLast15: Float,
    val stdDevLast15: Float,
    val triggerProximityScore: Float, // 0.0 (cold) -> 1.0 (imminent trigger)
    val volatilityRegime: VolatilityRegime
)

/**
 * Pure-Kotlin, zero-token mathematical scorer (Task 6D.6) that computes live game temperature
 * and volatility regimes locally on Android across the active staking tab and up to 3 passive
 * scouting tabs. Never streams raw multiplier ticks to Django or Ably.
 */
class GameTemperatureScorer {

    fun score(
        tabId: String,
        recentMultipliers: List<Double>,
        currentTriggerStreak: Int,
        strategy: StrategyEntity?
    ): TabTemperatureMetrics {
        if (recentMultipliers.isEmpty()) {
            return TabTemperatureMetrics(
                tabId = tabId,
                hitRateLast20 = 0f,
                cold1xCountLast10 = 0,
                meanMultiplierLast15 = 0f,
                stdDevLast15 = 0f,
                triggerProximityScore = 0f,
                volatilityRegime = VolatilityRegime.CHOPPY
            )
        }

        val targetOdds = (strategy?.targetOdds?.toDouble() ?: 1.50).coerceAtLeast(1.05)
        val requiredRounds = (strategy?.consecutiveRounds ?: 3).coerceAtLeast(1)

        // Most recent entries may be at the front or back depending on caller; we treat
        // recentMultipliers as newest-first (matching live telemetry history) and slice safely.
        val last20 = recentMultipliers.take(20)
        val last15 = recentMultipliers.take(15)
        val last10 = recentMultipliers.take(10)

        val hits20 = last20.count { it >= targetOdds }
        val hitRateLast20 = hits20.toFloat() / last20.size.toFloat()

        val cold1xCountLast10 = last10.count { it < 1.20 }

        val mean15 = last15.average()
        val variance15 = last15.sumOf { (it - mean15) * (it - mean15) } / last15.size.toDouble()
        val stdDev15 = sqrt(variance15.coerceAtLeast(0.0))

        // Trigger proximity combines streak progress toward consecutiveRounds + recent hit health,
        // penalized by heavy < 1.20x cold bleed clusters.
        val streakRatio = (currentTriggerStreak.coerceAtLeast(0).toFloat() / requiredRounds.toFloat())
            .coerceIn(0f, 1f)
        val coldPenalty = (cold1xCountLast10 / 10f).coerceIn(0f, 0.5f)
        val triggerProximity = (
            (streakRatio * 0.55f) +
                (hitRateLast20 * 0.45f) -
                (coldPenalty * 0.35f)
            ).coerceIn(0f, 1f)

        val regime = classifyRegime(
            cold1xCountLast10 = cold1xCountLast10,
            hitRateLast20 = hitRateLast20,
            mean15 = mean15,
            stdDev15 = stdDev15,
            last10 = last10
        )

        return TabTemperatureMetrics(
            tabId = tabId,
            hitRateLast20 = hitRateLast20,
            cold1xCountLast10 = cold1xCountLast10,
            meanMultiplierLast15 = mean15.toFloat(),
            stdDevLast15 = stdDev15.toFloat(),
            triggerProximityScore = triggerProximity,
            volatilityRegime = regime
        )
    }

    private fun classifyRegime(
        cold1xCountLast10: Int,
        hitRateLast20: Float,
        mean15: Double,
        stdDev15: Double,
        last10: List<Double>
    ): VolatilityRegime {
        if (cold1xCountLast10 >= 4 || (cold1xCountLast10 >= 3 && hitRateLast20 < 0.40f)) {
            return VolatilityRegime.COLD_BLEED
        }
        val highSpikesLast10 = last10.count { it >= 5.0 }
        if (highSpikesLast10 >= 2 && hitRateLast20 >= 0.50f && mean15 >= 2.6) {
            return VolatilityRegime.HOT_SPIKE
        }
        if (hitRateLast20 >= 0.50f && cold1xCountLast10 <= 2 && stdDev15 <= 3.5) {
            return VolatilityRegime.STEADY_MID
        }
        return VolatilityRegime.CHOPPY
    }
}
