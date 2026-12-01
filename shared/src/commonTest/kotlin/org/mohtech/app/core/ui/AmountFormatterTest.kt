package org.mohtech.app.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AmountFormatterTest {

    @Test
    fun testZeroAndNegativeZeroFormatAsZero() {
        assertEquals("0", formatCurrencyAmount(0.0, "₪"))
        assertEquals("0", formatCurrencyAmount(-0.0, "₪"))
        assertEquals("0", formatCurrencyAmount(0.0, "د.أ"))
        assertEquals("0", formatCurrencyAmount(-0.0, "JOD"))
        assertEquals("0", formatCurrencyAmount(0.0, null))
    }

    @Test
    fun testNonFiniteValuesReturnZero() {
        assertEquals("0", formatCurrencyAmount(Double.NaN, "₪"))
        assertEquals("0", formatCurrencyAmount(Double.POSITIVE_INFINITY, "₪"))
        assertEquals("0", formatCurrencyAmount(Double.NEGATIVE_INFINITY, "د.أ"))
    }

    @Test
    fun testTwoDecimalCurrencyFormattingAndTrailingZeroStripping() {
        assertEquals("50", formatCurrencyAmount(50.00, "₪"))
        assertEquals("12.5", formatCurrencyAmount(12.50, "₪"))
        assertEquals("12.34", formatCurrencyAmount(12.34, "ر.س"))
        assertEquals("0.05", formatCurrencyAmount(0.05, "$"))
        assertEquals("0.3", formatCurrencyAmount(0.1 + 0.2, "₪"))
    }

    @Test
    fun testThreeDecimalJodCurrencyFormatting() {
        assertEquals("12.345", formatCurrencyAmount(12.345, "د.أ"))
        assertEquals("3.334", formatCurrencyAmount(3.334, "JOD"))
        assertEquals("3.334", formatCurrencyAmount(3.334, "jod"))
        assertEquals("3.334", formatCurrencyAmount(3.334, "jd"))
        assertEquals("3.334", formatCurrencyAmount(3.334, " د.أ "))
        assertEquals("3.3", formatCurrencyAmount(3.300, "د.أ"))
        assertEquals("0.005", formatCurrencyAmount(0.005, "JD"))
        assertEquals("10", formatCurrencyAmount(10.000, "د.أ"))
    }

    @Test
    fun testNegativeAmountsPreserveMinusSignAndSubUnitZero() {
        assertEquals("-50", formatCurrencyAmount(-50.0, "₪"))
        assertEquals("-12.5", formatCurrencyAmount(-12.50, "₪"))
        assertEquals("-12.345", formatCurrencyAmount(-12.345, "د.أ"))
        assertEquals("-0.05", formatCurrencyAmount(-0.05, "JOD"))
        assertEquals("0", formatCurrencyAmount(-0.001, "₪"))
        assertFalse(formatCurrencyAmount(-0.0, "₪").startsWith("-0"))
        assertFalse(formatCurrencyAmount(-0.0001, "₪").startsWith("-0"))
        assertFalse(formatCurrencyAmount(-0.0001, "د.أ").startsWith("-0"))
        assertFalse(formatCurrencyAmount(-1e-300, "₪").startsWith("-0"))
    }

    @Test
    fun testLargeNumbersAvoidScientificNotationAndIntOverflow() {
        val large = formatCurrencyAmount(1_234_567.89, "₪")
        assertEquals("1234567.89", large)
        assertFalse(large.contains('E') || large.contains('e'))

        // Exceeds Int.MAX_VALUE (~2.14B)
        val beyondInt = formatCurrencyAmount(3_000_000_000.25, "₪")
        assertEquals("3000000000.25", beyondInt)
        assertFalse(beyondInt.contains('E') || beyondInt.contains('e'))

        // Exceeds Long.MAX_VALUE / 2 minor-unit threshold without collapsing to "0" / "-0" or emitting scientific notation
        val negLarge = formatCurrencyAmount(-1e18, "₪")
        assertEquals("-1000000000000000000", negLarge)
        assertFalse(negLarge.startsWith("-0"))
        assertFalse(negLarge.contains('E') || negLarge.contains('e'))

        val jod5e15 = formatCurrencyAmount(5e15, "د.أ")
        assertEquals("5000000000000000", jod5e15)
        assertFalse(jod5e15.contains('E') || jod5e15.contains('e'))

        val jodBoundary = formatCurrencyAmount((Long.MAX_VALUE / 1000L).toDouble(), "د.أ")
        assertFalse(jodBoundary == "0" || jodBoundary.startsWith("-0"))
        assertFalse(jodBoundary.contains('E') || jodBoundary.contains('e'))

        val maxDouble = formatCurrencyAmount(Double.MAX_VALUE, "₪")
        assertFalse(maxDouble == "0" || maxDouble.startsWith("-0"))
        assertFalse(maxDouble.contains('E') || maxDouble.contains('e'))
    }
}

