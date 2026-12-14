package com.terbet.strategy.autopilot

import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.network.AutonomousStepDto
import com.terbet.strategy.engine.StrategyEngineManager
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveReadinessAndMissionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    @Test
    fun `telemetry update deserializes betPanelReady flag and defaults false when omitted`() {
        val readyPayload = """
            {
              "type": "TELEMETRY_UPDATE",
              "tabId": "tab_1",
              "phase": "WAITING",
              "multiplier": 1.0,
              "balance": 2065.80,
              "history": [1.02, 14.97, 2.55],
              "detectedGame": true,
              "betPanelReady": true
            }
        """.trimIndent()
        val readyEvent = json.decodeFromString(GameEvent.serializer(), readyPayload) as GameEvent.TelemetryUpdate
        assertTrue(readyEvent.detectedGame)
        assertTrue(readyEvent.betPanelReady)
        assertEquals(2065.80, readyEvent.balance ?: 0.0, 0.001)

        val splashPayload = """
            {
              "type": "TELEMETRY_UPDATE",
              "tabId": "tab_1",
              "phase": "IDLE",
              "multiplier": 1.0,
              "detectedGame": true
            }
        """.trimIndent()
        val splashEvent = json.decodeFromString(GameEvent.serializer(), splashPayload) as GameEvent.TelemetryUpdate
        assertFalse(splashEvent.betPanelReady)
    }

    @Test
    fun `auto switch Paper to Real triggers on funded balance unless user pinned Paper`() {
        assertTrue(
            StrategyEngineManager.shouldAutoSwitchPaperToReal(
                currentMode = ExecutionMode.PAPER,
                detectedWalletBalance = MoneyMath.ngn("2065.80"),
                minStakeRequired = MoneyMath.ngn("100"),
                userPinnedToPaper = false
            )
        )

        // Explicit manual Paper toggle must be respected
        assertFalse(
            StrategyEngineManager.shouldAutoSwitchPaperToReal(
                currentMode = ExecutionMode.PAPER,
                detectedWalletBalance = MoneyMath.ngn("2065.80"),
                minStakeRequired = MoneyMath.ngn("100"),
                userPinnedToPaper = true
            )
        )

        // Insufficient or missing balance should stay Paper
        assertFalse(
            StrategyEngineManager.shouldAutoSwitchPaperToReal(
                currentMode = ExecutionMode.PAPER,
                detectedWalletBalance = MoneyMath.ngn("50"),
                minStakeRequired = MoneyMath.ngn("100"),
                userPinnedToPaper = false
            )
        )
        assertFalse(
            StrategyEngineManager.shouldAutoSwitchPaperToReal(
                currentMode = ExecutionMode.PAPER,
                detectedWalletBalance = null,
                minStakeRequired = MoneyMath.ngn("100"),
                userPinnedToPaper = false
            )
        )

        // Already in REAL mode -> no switch needed
        assertFalse(
            StrategyEngineManager.shouldAutoSwitchPaperToReal(
                currentMode = ExecutionMode.REAL,
                detectedWalletBalance = MoneyMath.ngn("2065.80"),
                minStakeRequired = MoneyMath.ngn("100"),
                userPinnedToPaper = false
            )
        )
    }

    @Test
    fun `withLiveSessionMonitor appends MONITOR_SESSION once for autopilot missions`() {
        val launchSteps = listOf(
            AutonomousStepDto(command = "OPEN_PROVIDER", providerId = "FOOTBALL_COM"),
            AutonomousStepDto(command = "LAUNCH_GAME_VISION", targetGame = "AVIATOR"),
            AutonomousStepDto(command = "START_AUTOPILOT")
        )
        val expanded = AutonomousMissionExecutor.withLiveSessionMonitor(launchSteps)
        assertEquals(4, expanded.size)
        assertEquals("MONITOR_SESSION", expanded.last().command)
        assertEquals(
            "Monitor live session to Target / Stop-Loss",
            AutonomousMissionExecutor.formatStepLabel(expanded.last())
        )

        // Idempotent when already present
        assertEquals(4, AutonomousMissionExecutor.withLiveSessionMonitor(expanded).size)

        // Does not append for non-autopilot or stop-only missions
        val stopOnly = listOf(AutonomousStepDto(command = "STOP_AUTOPILOT"))
        assertEquals(1, AutonomousMissionExecutor.withLiveSessionMonitor(stopOnly).size)
    }

    @Test
    fun `classifySessionEndOutcome distinguishes target hit, stop-loss abort, and manual pause`() {
        val targetHit = AutonomousMissionExecutor.classifySessionEndOutcome(
            statusLog = "Daily Target reached (+₦5,000.00)",
            sessionProfit = MoneyMath.ngn("5000")
        )
        assertTrue(targetHit is AutonomousMissionExecutor.StepExecutionOutcome.Success)

        val stopLossAbort = AutonomousMissionExecutor.classifySessionEndOutcome(
            statusLog = "ABORTED • Stop-Loss limit reached (-₦2,000.00)",
            sessionProfit = MoneyMath.ngn("-2000")
        )
        assertTrue(stopLossAbort is AutonomousMissionExecutor.StepExecutionOutcome.Failed)

        val maxStepsAbort = AutonomousMissionExecutor.classifySessionEndOutcome(
            statusLog = "ABORTED • Max steps recovery limit reached",
            sessionProfit = MoneyMath.ngn("-1300")
        )
        assertTrue(maxStepsAbort is AutonomousMissionExecutor.StepExecutionOutcome.Failed)

        val manualPause = AutonomousMissionExecutor.classifySessionEndOutcome(
            statusLog = "Paused by user",
            sessionProfit = MoneyMath.ngn("450")
        )
        assertTrue(manualPause is AutonomousMissionExecutor.StepExecutionOutcome.Success)
    }
}
