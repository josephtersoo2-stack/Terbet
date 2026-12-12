package com.terbet.strategy.autopilot

import com.terbet.strategy.scout.TabTemperatureMetrics
import com.terbet.strategy.scout.VolatilityRegime

data class AgentWakeUpDecision(
    val shouldWakeAgent: Boolean,
    val triggerReason: String = "",
    val isUrgent: Boolean = false
)

/**
 * Event-Driven Wake-Up Scheduler (Task 6D.6).
 *
 * Keeps LLM token usage near zero during normal operation by ONLY waking the backend
 * PydanticAI agent (`POST /terbet-api/v1/agent/decide/`) when one of 4 concrete
 * portfolio/volatility conditions occurs, guarded by a 45-second cooldown (with urgent bypass).
 */
class AgentDecisionScheduler(
    private val cooldownMs: Long = 45_000L,
    private val routineReviewIntervalRounds: Int = 15,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    @Volatile
    private var lastDecisionCallAtMs: Long = 0L

    @Volatile
    private var completedRoundsSinceLastReview: Int = 0

    fun recordRoundCompleted() {
        completedRoundsSinceLastReview += 1
    }

    fun markAgentCalled() {
        lastDecisionCallAtMs = nowProvider()
        completedRoundsSinceLastReview = 0
    }

    fun reset() {
        lastDecisionCallAtMs = 0L
        completedRoundsSinceLastReview = 0
    }

    fun evaluateWakeUp(
        activeTabMetrics: TabTemperatureMetrics?,
        passiveTabMetrics: List<TabTemperatureMetrics>,
        consecutiveLossesOnActiveTab: Int,
        activeSplitJustCompleted: Boolean
    ): AgentWakeUpDecision {
        val now = nowProvider()
        val elapsedMs = now - lastDecisionCallAtMs
        val cooldownReady = lastDecisionCallAtMs == 0L || elapsedMs >= cooldownMs

        // Condition 1 (Urgent): Active tab suffered >= 2 consecutive losses OR >= 3 cold 1.0x crashes in last 10 rounds
        val coldBleed = (activeTabMetrics?.cold1xCountLast10 ?: 0) >= 3
        if (consecutiveLossesOnActiveTab >= 2 || coldBleed) {
            val reason = when {
                consecutiveLossesOnActiveTab >= 2 -> "Active tab hit $consecutiveLossesOnActiveTab consecutive losses"
                else -> "Active tab entered cold bleed (${activeTabMetrics?.cold1xCountLast10} crashes < 1.20x in last 10)"
            }
            return AgentWakeUpDecision(
                shouldWakeAgent = true,
                triggerReason = reason,
                isUrgent = true
            )
        }

        // Condition 3 (Urgent): Active tab just completed its TargetSplit allocation
        if (activeSplitJustCompleted) {
            return AgentWakeUpDecision(
                shouldWakeAgent = true,
                triggerReason = "Active tab completed its target split allocation",
                isUrgent = true
            )
        }

        if (!cooldownReady) {
            return AgentWakeUpDecision(shouldWakeAgent = false)
        }

        // Condition 2: A passive scouting tab beats the active tab's trigger proximity by >= 0.25 in STEADY_MID or HOT_SPIKE
        if (activeTabMetrics != null) {
            val hotterScout = passiveTabMetrics.firstOrNull { scout ->
                scout.tabId != activeTabMetrics.tabId &&
                    (scout.volatilityRegime == VolatilityRegime.STEADY_MID ||
                        scout.volatilityRegime == VolatilityRegime.HOT_SPIKE) &&
                    (scout.triggerProximityScore - activeTabMetrics.triggerProximityScore) >= 0.25f
            }
            if (hotterScout != null) {
                return AgentWakeUpDecision(
                    shouldWakeAgent = true,
                    triggerReason = "Scout tab ${hotterScout.tabId} is hotter (${hotterScout.volatilityRegime.name})",
                    isUrgent = false
                )
            }
        }

        // Condition 4: Routine portfolio review every 15 completed rounds
        if (completedRoundsSinceLastReview >= routineReviewIntervalRounds) {
            return AgentWakeUpDecision(
                shouldWakeAgent = true,
                triggerReason = "Routine 15-round portfolio health check",
                isUrgent = false
            )
        }

        return AgentWakeUpDecision(shouldWakeAgent = false)
    }
}
