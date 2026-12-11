package com.terbet.strategy

import com.terbet.strategy.autopilot.AutopilotAction
import com.terbet.strategy.autopilot.AutopilotSnapshot
import com.terbet.strategy.autopilot.GameMarketSummary
import com.terbet.strategy.autopilot.HardRiskValidator
import com.terbet.strategy.autopilot.LlmOrchestrator
import com.terbet.strategy.autopilot.RuleBasedOrchestrator
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardRiskValidatorTest {

    private val validator = HardRiskValidator()
    private val ruleBased = RuleBasedOrchestrator(validator)

    private fun sampleSnapshot(
        activeStep: Int = 1,
        hasPending: Boolean = false,
        activeSplitStatus: String = "ACTIVE"
    ) = AutopilotSnapshot(
        activeTabId = "tab_1",
        activeCurrentStep = activeStep,
        activeHasPendingBet = hasPending,
        dailyTargetAmountNgn = "10000.00",
        dailyCurrentProfitNgn = "1500.00",
        globalDailyStopLossNgn = "5000.00",
        openGames = listOf(
            GameMarketSummary(
                tabId = "tab_1",
                providerId = "FOOTBALL_COM",
                gameId = "SUPER_HERO",
                splitStatus = activeSplitStatus,
                isRunning = true,
                currentStep = activeStep,
                hasPendingBet = hasPending,
                recentHitRatePercent = 25,
                recentSampleCount = 15
            ),
            GameMarketSummary(
                tabId = "tab_2",
                providerId = "FOOTBALL_COM",
                gameId = "AVIATOR",
                splitStatus = "WAITING",
                isRunning = false,
                currentStep = 1,
                hasPendingBet = false,
                recentHitRatePercent = 65,
                recentSampleCount = 15
            )
        )
    )

    @Test
    fun rule1BlocksUnauthorizedCommands() {
        val snapshot = sampleSnapshot()
        val result = validator.validate(
            AutopilotAction(command = "INCREASE_BASE_STAKE", targetTabId = "tab_1", reason = "go big"),
            snapshot
        )
        assertTrue(result.wasModifiedBySandbox)
        assertEquals(HardRiskValidator.CMD_KEEP_CURRENT, result.action.command)
    }

    @Test
    fun rule2BlocksSwitchTabWhenPendingBetExists() {
        val snapshot = sampleSnapshot(activeStep = 1, hasPending = true)
        val result = validator.validate(
            AutopilotAction(command = "SWITCH_TAB", targetTabId = "tab_2", reason = "rotate"),
            snapshot
        )
        assertTrue(result.wasModifiedBySandbox)
        assertEquals(HardRiskValidator.CMD_KEEP_CURRENT, result.action.command)
        assertEquals("tab_1", result.action.targetTabId)
    }

    @Test
    fun rule2BlocksSwitchTabDuringMidRecoveryStep() {
        val snapshot = sampleSnapshot(activeStep = 3, hasPending = false)
        val result = validator.validate(
            AutopilotAction(command = "SWITCH_TAB", targetTabId = "tab_2", reason = "rotate"),
            snapshot
        )
        assertTrue(result.wasModifiedBySandbox)
        assertEquals(HardRiskValidator.CMD_KEEP_CURRENT, result.action.command)
    }

    @Test
    fun allowsValidSwitchTabAtStep1WithNoPendingBets() {
        val snapshot = sampleSnapshot(activeStep = 1, hasPending = false)
        val result = validator.validate(
            AutopilotAction(command = "SWITCH_TAB", targetTabId = "tab_2", reason = "healthier game"),
            snapshot
        )
        assertFalse(result.wasModifiedBySandbox)
        assertEquals(HardRiskValidator.CMD_SWITCH_TAB, result.action.command)
        assertEquals("tab_2", result.action.targetTabId)
    }

    @Test
    fun llmOrchestratorSilentlyFallsBackToRuleBasedOnTimeoutOrMalformedJson() = runTest {
        val snapshot = sampleSnapshot(activeStep = 1, hasPending = false, activeSplitStatus = "COMPLETED")

        // 1. Timeout fallback
        val slowLlm = LlmOrchestrator(
            riskValidator = validator,
            fallbackOrchestrator = ruleBased,
            timeoutMs = 100L,
            remoteDecide = {
                delay(1_000L)
                Result.success("""{"command":"KEEP_CURRENT"}""")
            }
        )
        val timeoutDecision = slowLlm.evaluate(snapshot)
        assertEquals(HardRiskValidator.CMD_SWITCH_TAB, timeoutDecision.action.command)
        assertEquals("tab_2", timeoutDecision.action.targetTabId)
        assertTrue(timeoutDecision.sandboxNote!!.contains("fallback", ignoreCase = true))

        // 2. Malformed JSON fallback
        val brokenLlm = LlmOrchestrator(
            riskValidator = validator,
            fallbackOrchestrator = ruleBased,
            timeoutMs = 500L,
            remoteDecide = { Result.success("{not valid json") }
        )
        val malformedDecision = brokenLlm.evaluate(snapshot)
        assertEquals(HardRiskValidator.CMD_SWITCH_TAB, malformedDecision.action.command)
        assertEquals("tab_2", malformedDecision.action.targetTabId)
    }
}
