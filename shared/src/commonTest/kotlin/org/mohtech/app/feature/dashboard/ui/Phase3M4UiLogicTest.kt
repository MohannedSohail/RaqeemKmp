package org.mohtech.app.feature.dashboard.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import org.mohtech.app.core.ui.TickerCharSlot
import org.mohtech.app.core.ui.buildTickerCharSlots
import org.mohtech.app.core.ui.formatTickerAmount
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem

class Phase3M4UiLogicTest {

    @Test
    fun testRollingTickerFormatterHandlesJodNegativesAndLargeValues() {
        assertEquals("0", formatTickerAmount(-0.0, "₪"))
        assertEquals("0", formatTickerAmount(Double.NaN, "د.أ"))
        assertEquals("-50", formatTickerAmount(-50.0, "₪"))
        assertEquals("-12.345", formatTickerAmount(-12.345, "د.أ"))
        assertEquals("12.345", formatTickerAmount(12.345, "د.أ"))
        assertEquals("0.004", formatTickerAmount(0.004, "JOD"))
        assertEquals("12.5", formatTickerAmount(12.50, "₪"))
        assertEquals("1234567.89", formatTickerAmount(1_234_567.89, "₪"))
    }

    @Test
    fun testTickerCharSlotsKeyFromLeastSignificantSide() {
        val slots95 = buildTickerCharSlots("95")
        val slots105 = buildTickerCharSlots("105")

        // Least-significant character '5' keeps reverseIndex = 0 across digit-count growth
        assertEquals(TickerCharSlot('9', 1), slots95[0])
        assertEquals(TickerCharSlot('5', 0), slots95[1])

        assertEquals(TickerCharSlot('1', 2), slots105[0])
        assertEquals(TickerCharSlot('0', 1), slots105[1])
        assertEquals(TickerCharSlot('5', 0), slots105[2])
    }

    @Test
    fun testVoiceButtonTargetScaleForHydraulicStates() {
        // Pressed always compresses regardless of recording state
        assertEquals(0.90f, computeVoiceButtonTargetScale(isPressed = true, isRecording = false))
        assertEquals(0.90f, computeVoiceButtonTargetScale(isPressed = true, isRecording = true))

        // Released while recording expands; released while idle rests at 1.0
        assertEquals(1.12f, computeVoiceButtonTargetScale(isPressed = false, isRecording = true))
        assertEquals(1.0f, computeVoiceButtonTargetScale(isPressed = false, isRecording = false))
    }

    @Test
    fun testVoiceAmplitudeClampingGuardsNonFiniteAndBounds() {
        assertEquals(0f, clampVoiceAmplitude(Float.NaN))
        assertEquals(0f, clampVoiceAmplitude(Float.POSITIVE_INFINITY))
        assertEquals(0f, clampVoiceAmplitude(Float.NEGATIVE_INFINITY))
        assertEquals(0f, clampVoiceAmplitude(-0.25f))
        assertEquals(0.45f, clampVoiceAmplitude(0.45f))
        assertEquals(1f, clampVoiceAmplitude(1.75f))
    }

    @Test
    fun testChartDisplayModelsPrecomputeFormattingAndRatios() {
        val now = Instant.parse("2026-11-18T12:00:00Z")
        val wedMillis = Instant.parse("2026-11-18T08:00:00Z").toEpochMilliseconds()
        val expenses = listOf(
            ExpenseItem(
                id = "e1",
                title = "قهوة",
                amount = 3.334,
                currency = "د.أ",
                category = ExpenseCategory.DINING,
                timestamp = wedMillis
            )
        )
        val days = calculateWeeklySpending(
            expenses = expenses,
            weeklyBudget = 70.0,
            timeZone = TimeZone.UTC,
            nowInstant = now
        )
        val models = buildWeeklyChartDisplayModels(
            days = days,
            currency = "د.أ",
            weeklyBudget = 70.0
        )

        val wedModel = models[4]
        assertEquals("3.334", wedModel.formattedAmount)
        assertEquals("مصروف واحد", wedModel.countText)
        assertEquals("الأربعاء (اليوم):", wedModel.tooltipHeader)
        assertEquals("3.334 د.أ، مصروف واحد", wedModel.tooltipDetail)
        assertEquals(0.3334f, wedModel.heightRatio, 0.001f)
    }
}

