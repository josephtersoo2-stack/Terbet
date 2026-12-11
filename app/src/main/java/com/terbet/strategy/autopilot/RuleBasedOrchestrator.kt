package com.terbet.strategy.autopilot

import com.terbet.core.model.MoneyMath

/**
 * Deterministic v1 Rule-Based Autopilot Orchestrator.
 * Evaluates portfolio splits, rolling game warmth, and stop-loss headroom locally
 * without any network dependency, passing every action through [HardRiskValidator].
 */
class RuleBasedOrchestrator(
    private val riskValidator: HardRiskValidator
) : DecisionProvider {

    override suspend fun evaluate(snapshot: AutopilotSnapshot): ValidatedAutopilotDecision {
        val currentProfit = MoneyMath.safeParseNgn(snapshot.dailyCurrentProfitNgn, MoneyMath.ZERO)
        val stopLoss = MoneyMath.safeParseNgn(snapshot.globalDailyStopLossNgn, MoneyMath.ngn(5000))
        val targetAmount = MoneyMath.safeParseNgn(snapshot.dailyTargetAmountNgn, MoneyMath.ngn(10000))

        val rawAction = when {
            currentProfit <= stopLoss.negate() -> AutopilotAction(
                command = HardRiskValidator.CMD_PAUSE_GAME,
                targetTabId = snapshot.activeTabId,
                reason = "Global daily stop-loss reached — halting active tab"
            )

            targetAmount > MoneyMath.ZERO && currentProfit >= targetAmount -> AutopilotAction(
                command = HardRiskValidator.CMD_PAUSE_GAME,
                targetTabId = snapshot.activeTabId,
                reason = "Daily profit target reached — locking gains"
            )

            snapshot.activeHasPendingBet || snapshot.activeCurrentStep > 1 -> AutopilotAction(
                command = HardRiskValidator.CMD_KEEP_CURRENT,
                targetTabId = snapshot.activeTabId,
                reason = "Active bet or recovery step ${snapshot.activeCurrentStep} in progress — holding current tab"
            )

            else -> {
                val activeGame = snapshot.openGames.firstOrNull { it.tabId == snapshot.activeTabId }
                val activeDone = activeGame != null &&
                    (activeGame.splitStatus.equals("COMPLETED", true) || activeGame.splitStatus.equals("LOCKED", true))
                val activeCold = activeGame != null &&
                    activeGame.recentSampleCount >= MIN_VOLATILITY_SAMPLE &&
                    activeGame.recentHitRatePercent < COLD_HIT_RATE_THRESHOLD

                val bestCandidate = snapshot.openGames
                    .filter {
                        it.tabId != snapshot.activeTabId &&
                            !it.splitStatus.equals("COMPLETED", true) &&
                            !it.splitStatus.equals("LOCKED", true)
                    }
                    .maxByOrNull { it.recentHitRatePercent }

                if ((activeDone || activeCold) && bestCandidate != null &&
                    (activeDone || bestCandidate.recentHitRatePercent >= (activeGame?.recentHitRatePercent ?: 0) + 10)
                ) {
                    AutopilotAction(
                        command = HardRiskValidator.CMD_SWITCH_TAB,
                        targetTabId = bestCandidate.tabId,
                        reason = if (activeDone) {
                            "Current split completed — rotating to ${bestCandidate.gameId}"
                        } else {
                            "Active game cold (${activeGame?.recentHitRatePercent}% hit rate) — rotating to ${bestCandidate.gameId} (${bestCandidate.recentHitRatePercent}%)"
                        }
                    )
                } else {
                    AutopilotAction(
                        command = HardRiskValidator.CMD_KEEP_CURRENT,
                        targetTabId = snapshot.activeTabId,
                        reason = "Active session healthy — staying on current game"
                    )
                }
            }
        }

        return riskValidator.validate(rawAction, snapshot)
    }

    companion object {
        private const val MIN_VOLATILITY_SAMPLE = 10
        private const val COLD_HIT_RATE_THRESHOLD = 35
    }
}
