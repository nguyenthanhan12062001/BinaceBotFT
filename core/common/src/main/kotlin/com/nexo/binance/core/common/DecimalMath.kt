package com.nexo.binance.core.common

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

object DecimalMath {
    val ZERO: BigDecimal = BigDecimal.ZERO
    val ONE: BigDecimal = BigDecimal.ONE
    val TWO: BigDecimal = BigDecimal("2")
    val HUNDRED: BigDecimal = BigDecimal("100")

    fun dec(value: Any?): BigDecimal = when (value) {
        is BigDecimal -> value
        is Number -> BigDecimal.valueOf(value.toDouble())
        is String -> value.trim().takeIf { it.isNotEmpty() }?.let { BigDecimal(it) } ?: BigDecimal.ZERO
        else -> BigDecimal.ZERO
    }

    fun roundStep(value: BigDecimal, step: BigDecimal, mode: RoundingMode): BigDecimal {
        if (step <= BigDecimal.ZERO) return value
        val units = value.divide(step, 0, mode)
        return units.multiply(step).stripTrailingZeros().let {
            if (it.compareTo(BigDecimal.ZERO) == 0) BigDecimal.ZERO else it
        }
    }

    fun formatPlain(value: BigDecimal, decimals: Int = 2): String =
        value.setScale(decimals, RoundingMode.HALF_UP).toPlainString()

    fun formatPrice(value: Double): String = when {
        value >= 1000.0 -> String.format(Locale.US, "%,.1f", value)
        value >= 10.0 -> String.format(Locale.US, "%,.2f", value)
        value >= 1.0 -> String.format(Locale.US, "%.3f", value)
        else -> String.format(Locale.US, "%.5f", value)
    }

    fun formatUsdt(value: Double, signed: Boolean = false): String {
        val fmt = if (signed) "%+,.2f" else "%,.2f"
        return String.format(Locale.US, fmt, value)
    }

    fun formatPct(value: Double, signed: Boolean = false): String {
        val fmt = if (signed) "%+.2f%%" else "%.2f%%"
        return String.format(Locale.US, fmt, value)
    }

    fun formatQty(value: BigDecimal): String =
        value.stripTrailingZeros().toPlainString()
}
