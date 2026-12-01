package org.mohtech.app.core.ui

import kotlin.math.abs
import org.mohtech.app.data.accounting.Money

/**
 * Formats a monetary amount using currency-aware minor units (3 decimals for JOD / د.أ,
 * 2 decimals for all other currencies), stripping redundant trailing zeros after the decimal
 * point, preserving negative signs (while normalizing -0.0 to "0"), guarding NaN/Infinity,
 * and avoiding scientific notation or Double.toInt() overflow.
 */
fun formatCurrencyAmount(amount: Double, currency: String? = null): String {
    if (!amount.isFinite()) return "0"

    val normalizedCurrency = currency?.trim()?.uppercase().orEmpty()
    val decimals = Money.getCurrencyDecimals(normalizedCurrency)
    val factor = if (decimals == 3) 1000L else 100L

    val scaledAbs = abs(amount) * factor.toDouble()
    if (!scaledAbs.isFinite() || scaledAbs >= (Long.MAX_VALUE / 2L).toDouble()) {
        // Format large finite values cleanly without scientific notation and never emit "-0"
        val plain = expandUnsignedDecimalString(abs(amount).toString(), decimals)
        if (plain == "0") return "0"
        return if (amount < 0.0) "-$plain" else plain
    }

    val minor = Money.doubleToMinor(amount, normalizedCurrency)
    if (minor == 0L) return "0"

    val isNegative = minor < 0L
    val absMinor = abs(minor)
    val whole = absMinor / factor
    val frac = absMinor % factor
    val signPrefix = if (isNegative) "-" else ""

    if (frac == 0L) {
        return "$signPrefix$whole"
    }

    val fracStr = frac.toString().padStart(decimals, '0').trimEnd('0')
    return "$signPrefix$whole.$fracStr"
}

private fun expandUnsignedDecimalString(raw: String, maxDecimals: Int): String {
    val eIdx = raw.indexOfAny(charArrayOf('E', 'e'))
    val mantissa = if (eIdx >= 0) raw.substring(0, eIdx) else raw
    val exponent = if (eIdx >= 0) raw.substring(eIdx + 1).toIntOrNull() ?: 0 else 0

    val dotIdx = mantissa.indexOf('.')
    val beforeDot = if (dotIdx >= 0) mantissa.substring(0, dotIdx) else mantissa
    val afterDot = if (dotIdx >= 0) mantissa.substring(dotIdx + 1) else ""
    val allDigits = beforeDot + afterDot
    if (allDigits.isEmpty() || allDigits.all { it == '0' }) return "0"

    val decimalPointIndex = beforeDot.length + exponent

    val intPartRaw: String
    val fracPartRaw: String
    when {
        decimalPointIndex <= 0 -> {
            intPartRaw = "0"
            fracPartRaw = "0".repeat(-decimalPointIndex) + allDigits
        }
        decimalPointIndex >= allDigits.length -> {
            intPartRaw = allDigits + "0".repeat(decimalPointIndex - allDigits.length)
            fracPartRaw = ""
        }
        else -> {
            intPartRaw = allDigits.substring(0, decimalPointIndex)
            fracPartRaw = allDigits.substring(decimalPointIndex)
        }
    }

    val intPart = intPartRaw.trimStart('0').ifEmpty { "0" }
    val fracPart = if (maxDecimals <= 0) "" else fracPartRaw.take(maxDecimals).trimEnd('0')

    return when {
        fracPart.isEmpty() -> intPart
        else -> "$intPart.$fracPart"
    }
}

