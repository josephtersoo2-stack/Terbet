package com.terbet.strategy

import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.recovery.BalanceDesyncGuard
import com.terbet.strategy.recovery.DesyncCheckResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BalanceDesyncGuardTest {

    private val guard = BalanceDesyncGuard()

    @Test
    fun realMode_discrepancyAbove1Ngn_triggersDesyncDetected() {
        val result = guard.verify(
            executionMode = ExecutionMode.REAL,
            guardEnabled = true,
            expectedBalance = MoneyMath.ngn("15000.00"),
            actualDomBalance = MoneyMath.ngn("14500.00")
        )
        assertTrue(result is DesyncCheckResult.DesyncDetected)
        val detected = result as DesyncCheckResult.DesyncDetected
        assertEquals(MoneyMath.ngn("500.00"), detected.discrepancy)
        assertEquals(MoneyMath.ngn("15000.00"), detected.expectedBalance)
        assertEquals(MoneyMath.ngn("14500.00"), detected.actualBalance)
    }

    @Test
    fun realMode_differenceWithinTolerance_returnsValid() {
        val result = guard.verify(
            executionMode = ExecutionMode.REAL,
            guardEnabled = true,
            expectedBalance = MoneyMath.ngn("15000.00"),
            actualDomBalance = MoneyMath.ngn("14999.50")
        )
        assertTrue(result is DesyncCheckResult.Valid)
    }

    @Test
    fun paperMode_alwaysBypassesDesyncGuard() {
        val result = guard.verify(
            executionMode = ExecutionMode.PAPER,
            guardEnabled = true,
            expectedBalance = MoneyMath.ngn("50000.00"),
            actualDomBalance = MoneyMath.ngn("120.00")
        )
        assertTrue(result is DesyncCheckResult.Valid)
    }

    @Test
    fun firstRoundZeroBaseline_bypassesDesyncGuard() {
        val result = guard.verify(
            executionMode = ExecutionMode.REAL,
            guardEnabled = true,
            expectedBalance = MoneyMath.ZERO,
            actualDomBalance = MoneyMath.ngn("25000.00")
        )
        assertTrue(result is DesyncCheckResult.Valid)
    }

    @Test
    fun guardDisabled_returnsValid() {
        val result = guard.verify(
            executionMode = ExecutionMode.REAL,
            guardEnabled = false,
            expectedBalance = MoneyMath.ngn("15000.00"),
            actualDomBalance = MoneyMath.ngn("10000.00")
        )
        assertTrue(result is DesyncCheckResult.Valid)
    }
}
