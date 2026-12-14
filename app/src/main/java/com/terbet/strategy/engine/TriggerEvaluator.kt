package com.terbet.strategy.engine

import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.model.ExtraStrategyConfig
import java.math.BigDecimal

/**
 * Evaluates Entry Triggers (consecutive rounds below/above threshold),
 * 1.00x instant-crash filtering, and the rolling Volatility Meta-Filter.
 */
class TriggerEvaluator {

    /**
     * Updates the consecutive trigger streak count based on the newly observed crash multiplier.
     * Supports both standard "BELOW" (< waitBelowOdds) and momentum "ABOVE" (>= waitBelowOdds).
     */
    fun updateStreak(
        currentStreak: Int,
        lastCrash: BigDecimal,
        waitThreshold: BigDecimal,
        direction: String = "BELOW"
    ): Int {
        val matches = if (direction.equals("ABOVE", ignoreCase = true)) {
            lastCrash >= waitThreshold
        } else {
            lastCrash < waitThreshold
        }
        return if (matches) currentStreak + 1 else 0
    }

    /**
     * Rolling Volatility Meta-Filter:
     * Inspects the last N rounds and verifies that the percentage of rounds >= targetOdds
     * meets the minimum hit-rate threshold.
     *
     * Active when:
     *  - strategy.type == "VOLATILITY_PAUSE"
     *  - extra.enableVolatilityFilter == true
     *  - globalVolatilityPauseEnabled == true (from Autopilot Settings)
     */
    fun passesVolatilityFilter(
        recentMultipliers: List<BigDecimal>,
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        globalVolatilityPauseEnabled: Boolean = false
    ): Boolean {
        val filterActive = strategy.type.equals("VOLATILITY_PAUSE", ignoreCase = true) ||
            extra.enableVolatilityFilter ||
            globalVolatilityPauseEnabled
        if (!filterActive) return true

        val lookback = extra.volatilityLookbackRounds.coerceAtLeast(5)
        if (recentMultipliers.size < lookback) {
            // Allow warmup until we have enough real rounds observed
            return true
        }

        val window = recentMultipliers.takeLast(lookback)
        val target = strategy.targetOdds
        val hits = window.count { it >= target }
        val hitRatePercent = (hits * 100) / window.size
        return hitRatePercent >= extra.volatilityMinHitRatePercent
    }

    /**
     * Returns true when a 1.00x instant crash should be skipped before placing the next bet.
     */
    fun shouldSkipInstantCrash(strategy: StrategyEntity, lastObservedCrash: BigDecimal?): Boolean {
        if (strategy.skipInstantCrash != 1 || lastObservedCrash == null) return false
        return lastObservedCrash.compareTo(MoneyMath.INSTANT_CRASH_ODDS) <= 0
    }

    /**
     * Computes the active consecutive trigger streak from a newest-first history strip
     * (index 0 = most recent crash), respecting skipInstantCrash and trigger direction.
     * Used when arming mid-session so already-met conditions stake immediately.
     */
    fun computeCurrentStreakFromNewestFirstHistory(
        newestFirstHistory: List<BigDecimal>,
        strategy: StrategyEntity,
        direction: String = "BELOW"
    ): Int {
        if (newestFirstHistory.isEmpty()) return 0
        var streak = 0
        for (crash in newestFirstHistory) {
            if (strategy.skipInstantCrash == 1 && crash.compareTo(MoneyMath.INSTANT_CRASH_ODDS) <= 0) {
                continue
            }
            val matches = if (direction.equals("ABOVE", ignoreCase = true)) {
                crash >= strategy.waitBelowOdds
            } else {
                crash < strategy.waitBelowOdds
            }
            if (matches) {
                streak++
            } else {
                break
            }
        }
        return streak
    }
}
