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

    data class ColdResumeProgress(
        val isReadyToResume: Boolean,
        val consecutiveClears: Int,
        val cooloffRoundsRemaining: Int,
        val statusSummary: String
    )

    /**
     * Cold-Wave Pause Trigger:
     * Activates after a loss at >= [strategy.coldPauseAfterStep] when the rolling window contains
     * at least [extra.coldClusterMinLowHits] low crashes (< targetOdds or < waitBelowOdds).
     */
    fun shouldEnterColdWavePause(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        stepJustLost: Int,
        recentMultipliersOldestFirst: List<BigDecimal>
    ): Boolean {
        if (strategy.coldPauseEnabled != 1) return false
        if (stepJustLost < strategy.coldPauseAfterStep.coerceAtLeast(1)) return false
        val windowSize = extra.coldClusterWindowRounds.coerceAtLeast(1)
        val minLowHits = extra.coldClusterMinLowHits.coerceAtLeast(1)
        val window = recentMultipliersOldestFirst.takeLast(windowSize)
        if (window.isEmpty()) return false
        val lowCeiling = strategy.targetOdds.max(strategy.waitBelowOdds)
        val lowCount = window.count { it < lowCeiling }
        return lowCount >= minLowHits
    }

    /**
     * Evaluates whether a tab currently in PARKED_COOLOFF is ready to resume.
     */
    fun evaluateColdWaveResume(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        latestCrash: BigDecimal?,
        currentConsecutiveClears: Int,
        cooloffRoundsRemaining: Int,
        cooloffUntilMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): ColdResumeProgress {
        return when (extra.coldResumeMode.uppercase()) {
            "CONSECUTIVE_CLEARS" -> {
                val req = extra.coldConsecutiveClearsRequired.coerceAtLeast(1)
                val nextClears = if (latestCrash != null && latestCrash >= strategy.targetOdds) {
                    currentConsecutiveClears + 1
                } else {
                    0
                }
                val ready = nextClears >= req
                ColdResumeProgress(
                    isReadyToResume = ready,
                    consecutiveClears = nextClears,
                    cooloffRoundsRemaining = 0,
                    statusSummary = if (ready) {
                        "Cold-Wave cleared ($nextClears/$req ≥ ${MoneyMath.formatMultiplier(strategy.targetOdds)})"
                    } else {
                        "Cooloff $nextClears/$req clears (≥ ${MoneyMath.formatMultiplier(strategy.targetOdds)})"
                    }
                )
            }

            "COOLDOWN_ROUNDS" -> {
                val rem = (cooloffRoundsRemaining - 1).coerceAtLeast(0)
                ColdResumeProgress(
                    isReadyToResume = rem == 0,
                    consecutiveClears = 0,
                    cooloffRoundsRemaining = rem,
                    statusSummary = if (rem == 0) {
                        "Cooldown rounds complete"
                    } else {
                        "Cooloff $rem round(s) remaining"
                    }
                )
            }

            "COOLDOWN_MINUTES" -> {
                val ready = nowMs >= cooloffUntilMs
                val remSec = ((cooloffUntilMs - nowMs) / 1000L).coerceAtLeast(0L)
                ColdResumeProgress(
                    isReadyToResume = ready,
                    consecutiveClears = 0,
                    cooloffRoundsRemaining = 0,
                    statusSummary = if (ready) {
                        "Cooldown timer elapsed"
                    } else {
                        "Cooloff ${remSec}s remaining"
                    }
                )
            }

            else -> {
                ColdResumeProgress(
                    isReadyToResume = false,
                    consecutiveClears = currentConsecutiveClears,
                    cooloffRoundsRemaining = cooloffRoundsRemaining,
                    statusSummary = "Paused (Manual resume required)"
                )
            }
        }
    }
}

