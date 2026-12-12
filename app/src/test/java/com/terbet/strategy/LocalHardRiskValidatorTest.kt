package com.terbet.strategy

import com.terbet.core.network.MidGameActionDto
import com.terbet.strategy.autopilot.AutonomyMode
import com.terbet.strategy.autopilot.LocalHardRiskValidator
import com.terbet.strategy.autopilot.LocalRiskValidationContext
import com.terbet.strategy.autopilot.LocalRiskVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHardRiskValidatorTest {

    private val validator = LocalHardRiskValidator()

    @Test
    fun switchTab_rejectedWhenActiveTabHasInFlightBet() {
        val action = MidGameActionDto(
            command = "SWITCH_TAB",
            fromTabId = "tab-1",
            toTabId = "tab-2",
            reason = "Scout tab looks warmer"
        )
        val context = LocalRiskValidationContext(
            autonomyMode = AutonomyMode.FULL_AUTOPILOT,
            martingaleSwitchPolicy = "CUT_LOSS",
            fromTabHasInFlightBet = true,
            fromTabCurrentStep = 1,
            knownOpenTabIds = setOf("tab-1", "tab-2")
        )

        val verdict = validator.validate(action, context)
        assertTrue(verdict is LocalRiskVerdict.Rejected)
        assertTrue((verdict as LocalRiskVerdict.Rejected).reason.contains("in-flight", ignoreCase = true))
    }

    @Test
    fun switchTab_rejectedMidRecoveryUnderFinishRecoveryPolicy_andAllowedUnderCutLoss() {
        val action = MidGameActionDto(
            command = "SWITCH_TAB",
            fromTabId = "tab-1",
            toTabId = "tab-2"
        )

        val finishRecoveryContext = LocalRiskValidationContext(
            autonomyMode = AutonomyMode.SUPERVISED,
            martingaleSwitchPolicy = "FINISH_RECOVERY",
            fromTabHasInFlightBet = false,
            fromTabCurrentStep = 3,
            knownOpenTabIds = setOf("tab-1", "tab-2")
        )
        val rejectedVerdict = validator.validate(action, finishRecoveryContext)
        assertTrue(rejectedVerdict is LocalRiskVerdict.Rejected)
        assertTrue((rejectedVerdict as LocalRiskVerdict.Rejected).reason.contains("FINISH_RECOVERY"))

        val cutLossContext = finishRecoveryContext.copy(martingaleSwitchPolicy = "CUT_LOSS")
        val allowedVerdict = validator.validate(action, cutLossContext)
        assertTrue(allowedVerdict is LocalRiskVerdict.ExecuteAuto)
    }

    @Test
    fun adjustParams_clampsOutOfRangeBoundsStrictly() {
        val lowAction = MidGameActionDto(
            command = "ADJUST_PARAMS",
            tabId = "tab-1",
            targetOdds = 0.50,
            waitBelowRounds = -3,
            lossCooldownRounds = -1
        )
        val highAction = MidGameActionDto(
            command = "ADJUST_PARAMS",
            tabId = "tab-1",
            targetOdds = 50.0,
            waitBelowRounds = 25,
            lossCooldownRounds = 9
        )
        val ctx = LocalRiskValidationContext(
            autonomyMode = AutonomyMode.SUPERVISED,
            martingaleSwitchPolicy = "FINISH_RECOVERY"
        )

        val lowVerdict = validator.validate(lowAction, ctx) as LocalRiskVerdict.ExecuteAuto
        assertTrue(lowVerdict.wasClamped)
        assertEquals(1.05, lowVerdict.sanitizedAction.targetOdds!!, 0.0001)
        assertEquals(0, lowVerdict.sanitizedAction.waitBelowRounds)
        assertEquals(0, lowVerdict.sanitizedAction.lossCooldownRounds)

        val highVerdict = validator.validate(highAction, ctx) as LocalRiskVerdict.ExecuteAuto
        assertTrue(highVerdict.wasClamped)
        assertEquals(10.0, highVerdict.sanitizedAction.targetOdds!!, 0.0001)
        assertEquals(10, highVerdict.sanitizedAction.waitBelowRounds)
        assertEquals(5, highVerdict.sanitizedAction.lossCooldownRounds)
    }

    @Test
    fun autonomyModes_enforceCopilotSupervisedAndFullAutopilotGates() {
        val action = MidGameActionDto(
            command = "PAUSE_TAB",
            tabId = "tab-1",
            reason = "Cold cluster detected"
        )

        val copilotVerdict = validator.validate(
            action,
            LocalRiskValidationContext(
                autonomyMode = AutonomyMode.COPILOT,
                martingaleSwitchPolicy = "FINISH_RECOVERY"
            )
        )
        assertTrue(copilotVerdict is LocalRiskVerdict.RequireUserApproval)

        val supervisedMidGame = validator.validate(
            action,
            LocalRiskValidationContext(
                autonomyMode = AutonomyMode.SUPERVISED,
                martingaleSwitchPolicy = "FINISH_RECOVERY",
                isTargetPlanProposal = false
            )
        )
        assertTrue(supervisedMidGame is LocalRiskVerdict.ExecuteAuto)

        val supervisedTargetPlan = validator.validate(
            action,
            LocalRiskValidationContext(
                autonomyMode = AutonomyMode.SUPERVISED,
                martingaleSwitchPolicy = "FINISH_RECOVERY",
                isTargetPlanProposal = true
            )
        )
        assertTrue(supervisedTargetPlan is LocalRiskVerdict.RequireUserApproval)

        val fullAutopilotTargetPlan = validator.validate(
            action,
            LocalRiskValidationContext(
                autonomyMode = AutonomyMode.FULL_AUTOPILOT,
                martingaleSwitchPolicy = "FINISH_RECOVERY",
                isTargetPlanProposal = true
            )
        )
        assertTrue(fullAutopilotTargetPlan is LocalRiskVerdict.ExecuteAuto)
    }
}
