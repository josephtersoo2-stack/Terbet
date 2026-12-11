package com.terbet.core.browser

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TabHeartbeatWatchdogTest {

    @Test
    fun detectsStalledArmedTabAfter15SecondsAndTriggersPauseAndReload() = runTest {
        var fakeClockMs = 100_000L
        val stalledTabs = mutableListOf<String>()
        val reloadedTabs = mutableListOf<String>()

        val watchdog = TabHeartbeatWatchdog(
            stallThresholdMs = 15_000L,
            nowProvider = { fakeClockMs },
            isNetworkOnline = { true }
        )

        watchdog.registerArmedTab("tab_hero")

        // 10s elapsed -> healthy
        fakeClockMs += 10_000L
        val healthyPass = watchdog.evaluateOnce(
            recoveryScope = this,
            onTabStalled = { id, _ -> stalledTabs.add(id) },
            onReloadTab = { id -> reloadedTabs.add(id) }
        )
        advanceUntilIdle()
        assertTrue(healthyPass.isEmpty())
        assertTrue(stalledTabs.isEmpty())

        // Telemetry heartbeat resets timer
        watchdog.recordTelemetryHeartbeat("tab_hero")
        fakeClockMs += 12_000L
        val resetPass = watchdog.evaluateOnce(
            recoveryScope = this,
            onTabStalled = { id, _ -> stalledTabs.add(id) },
            onReloadTab = { id -> reloadedTabs.add(id) }
        )
        advanceUntilIdle()
        assertTrue(resetPass.isEmpty())

        // Now stall 16 seconds without telemetry -> triggers pause & reload
        fakeClockMs += 16_000L
        val stalledPass = watchdog.evaluateOnce(
            recoveryScope = this,
            onTabStalled = { id, _ -> stalledTabs.add(id) },
            onReloadTab = { id -> reloadedTabs.add(id) }
        )
        advanceUntilIdle()
        assertEquals(listOf("tab_hero"), stalledPass)
        assertEquals(listOf("tab_hero"), stalledTabs)
        assertEquals(listOf("tab_hero"), reloadedTabs)

        // Further silence without recovery must NOT trigger an infinite auto-refresh loop
        fakeClockMs += 60_000L
        val secondPass = watchdog.evaluateOnce(
            recoveryScope = this,
            onTabStalled = { id, _ -> stalledTabs.add(id) },
            onReloadTab = { id -> reloadedTabs.add(id) }
        )
        advanceUntilIdle()
        assertTrue(secondPass.isEmpty())
        assertEquals(1, reloadedTabs.size)
    }
}
