package com.terbet.strategy.recovery

import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import java.math.BigDecimal

sealed class DesyncCheckResult {
    data object Valid : DesyncCheckResult()
    data class DesyncDetected(
        val expectedBalance: BigDecimal,
        val actualBalance: BigDecimal,
        val discrepancy: BigDecimal
    ) : DesyncCheckResult()
}

/**
 * Compares the live sportsbook DOM balance against the engine's expected settled balance
 * prior to dispatching a real-money entry. Prevents runaway stakes if a manual wager,
 * deposit/withdrawal, or unrecorded network timeout caused wallet drift.
 */
class BalanceDesyncGuard(
    private val toleranceNgn: BigDecimal = MoneyMath.ngn("1.00")
) {
    fun verify(
        executionMode: ExecutionMode,
        guardEnabled: Boolean,
        expectedBalance: BigDecimal,
        actualDomBalance: BigDecimal?
    ): DesyncCheckResult {
        if (executionMode == ExecutionMode.PAPER || !guardEnabled) {
            return DesyncCheckResult.Valid
        }
        if (actualDomBalance == null || expectedBalance <= MoneyMath.ZERO) {
            // First round baseline before any balance is known — allow and sync baseline
            return DesyncCheckResult.Valid
        }
        val diff = actualDomBalance.subtract(expectedBalance).abs()
            .setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        return if (diff > toleranceNgn) {
            DesyncCheckResult.DesyncDetected(
                expectedBalance = expectedBalance.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING),
                actualBalance = actualDomBalance.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING),
                discrepancy = diff
            )
        } else {
            DesyncCheckResult.Valid
        }
    }
}
