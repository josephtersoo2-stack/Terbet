package com.terbet.core.model

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Fixed-precision financial math helpers for TerBet.
 * All NGN currency and crash-game multiplier math uses BigDecimal (scale 2, HALF_UP)
 * to eliminate floating-point drift across deep progression steps.
 */
object MoneyMath {
    const val SCALE: Int = 2
    val ROUNDING: RoundingMode = RoundingMode.HALF_UP
    val ZERO: BigDecimal = BigDecimal.ZERO.setScale(SCALE, ROUNDING)
    val ONE: BigDecimal = BigDecimal.ONE.setScale(SCALE, ROUNDING)
    val INSTANT_CRASH_ODDS: BigDecimal = ONE
    val MIN_ODDS: BigDecimal = BigDecimal("1.01").setScale(SCALE, ROUNDING)
    val DEFAULT_MIN_TABLE_STAKE: BigDecimal = BigDecimal("20.00").setScale(SCALE, ROUNDING)
    val DEFAULT_MAX_TABLE_STAKE: BigDecimal = BigDecimal("150000.00").setScale(SCALE, ROUNDING)

    fun clampStake(
        stake: BigDecimal,
        minTableStake: BigDecimal = DEFAULT_MIN_TABLE_STAKE,
        maxTableStake: BigDecimal = DEFAULT_MAX_TABLE_STAKE
    ): BigDecimal {
        val scaled = stake.setScale(SCALE, ROUNDING)
        return when {
            scaled < minTableStake -> minTableStake.setScale(SCALE, ROUNDING)
            scaled > maxTableStake -> maxTableStake.setScale(SCALE, ROUNDING)
            else -> scaled
        }
    }

    fun ngn(value: String): BigDecimal =
        BigDecimal(value.trim().ifEmpty { "0" }).setScale(SCALE, ROUNDING)

    fun ngn(value: Double): BigDecimal =
        BigDecimal.valueOf(value).setScale(SCALE, ROUNDING)

    fun ngn(value: Int): BigDecimal =
        BigDecimal.valueOf(value.toLong()).setScale(SCALE, ROUNDING)

    fun safeParseNgn(raw: String, fallback: BigDecimal = ZERO): BigDecimal {
        val cleaned = raw.replace("₦", "").replace(",", "").trim()
        return cleaned.toBigDecimalOrNull()?.setScale(SCALE, ROUNDING) ?: fallback
    }

    /**
     * Computes stake for a 1-indexed Martingale step using pure BigDecimal exponentiation.
     * Step 1 = baseStake, Step 2 = baseStake * lossMultiplier, Step k = baseStake * M^(k-1).
     */
    fun computeMartingaleStake(
        baseStake: BigDecimal,
        lossMultiplier: BigDecimal,
        step: Int
    ): BigDecimal {
        require(step >= 1) { "Progression step must be >= 1" }
        var stake = baseStake.setScale(SCALE, ROUNDING)
        repeat(step - 1) {
            stake = stake.multiply(lossMultiplier).setScale(SCALE, ROUNDING)
        }
        return stake
    }

    /**
     * Computes net profit (positive) for a winning bet at targetOdds:
     * netProfit = stake * (targetOdds - 1.00)
     */
    fun computeWinPnl(stake: BigDecimal, targetOdds: BigDecimal): BigDecimal {
        val profitFactor = targetOdds.subtract(ONE).max(ZERO)
        return stake.multiply(profitFactor).setScale(SCALE, ROUNDING)
    }

    /**
     * Computes net loss (negative) for a losing bet: -stake
     */
    fun computeLossPnl(stake: BigDecimal): BigDecimal =
        stake.negate().setScale(SCALE, ROUNDING)

    /**
     * Computes progress percentage clamped to [0f, 100f].
     */
    fun computeProgressPercent(current: BigDecimal, target: BigDecimal): Float {
        if (target <= ZERO) return 0f
        val pct = current
            .multiply(BigDecimal("100"))
            .divide(target, 4, ROUNDING)
            .toFloat()
        return pct.coerceIn(0f, 100f)
    }

    /**
     * Computes net ROI percentage: (netPnl / turnover) * 100
     */
    fun computeRoiPercent(netPnl: BigDecimal, turnover: BigDecimal): BigDecimal {
        if (turnover <= ZERO) return ZERO
        return netPnl.multiply(BigDecimal("100"))
            .divide(turnover, 1, ROUNDING)
    }

    fun formatNaira(
        amount: BigDecimal,
        includePlusSign: Boolean = false,
        showDecimals: Boolean = false
    ): String {
        val scaled = amount.setScale(SCALE, ROUNDING)
        val isNegative = scaled.signum() < 0
        val absVal = scaled.abs()
        val symbols = DecimalFormatSymbols(Locale.US)
        val pattern = if (showDecimals || absVal.stripTrailingZeros().scale() > 0) {
            "#,##0.00"
        } else {
            "#,##0"
        }
        val formatted = DecimalFormat(pattern, symbols).format(absVal)
        val prefix = when {
            isNegative -> "-₦"
            includePlusSign && scaled.signum() > 0 -> "+₦"
            else -> "₦"
        }
        return "$prefix$formatted"
    }

    fun formatCompactNaira(amount: BigDecimal): String {
        val absVal = amount.abs()
        val sign = if (amount.signum() < 0) "-" else ""
        return when {
            absVal >= BigDecimal("1000000") -> {
                val m = absVal.divide(BigDecimal("1000000"), 1, ROUNDING).stripTrailingZeros()
                "${sign}₦${m.toPlainString()}M"
            }
            absVal >= BigDecimal("1000") -> {
                val k = absVal.divide(BigDecimal("1000"), 1, ROUNDING).stripTrailingZeros()
                "${sign}₦${k.toPlainString()}k"
            }
            else -> formatNaira(amount)
        }
    }

    fun formatMultiplier(odds: BigDecimal): String {
        return "${odds.setScale(SCALE, ROUNDING).toPlainString()}x"
    }
}
