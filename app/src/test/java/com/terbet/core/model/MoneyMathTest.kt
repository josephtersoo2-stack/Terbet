package com.terbet.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

class MoneyMathTest {

    @Test
    fun bigDecimalZeroFloatingPointDriftAcross10000SimulatedSteps() {
        val baseStake = MoneyMath.ngn("100.00")
        val targetOdds = MoneyMath.ngn("1.50")
        val expectedPerWin = MoneyMath.ngn("50.00")

        var cumulative = MoneyMath.ZERO
        repeat(10_000) {
            val winPnl = MoneyMath.computeWinPnl(baseStake, targetOdds)
            assertEquals(expectedPerWin, winPnl)
            cumulative = cumulative.add(winPnl)
        }
        assertEquals(BigDecimal("500000.00"), cumulative)
        assertEquals("₦500,000", MoneyMath.formatNaira(cumulative))
    }

    @Test
    fun martingaleProgressionScaleMatchesExactPrecision() {
        val base = MoneyMath.ngn("100.00")
        val mult = MoneyMath.ngn("2.20")

        assertEquals(BigDecimal("100.00"), MoneyMath.computeMartingaleStake(base, mult, 1))
        assertEquals(BigDecimal("220.00"), MoneyMath.computeMartingaleStake(base, mult, 2))
        assertEquals(BigDecimal("484.00"), MoneyMath.computeMartingaleStake(base, mult, 3))
        assertEquals(BigDecimal("1064.80"), MoneyMath.computeMartingaleStake(base, mult, 4))
    }
}
