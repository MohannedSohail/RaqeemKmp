package org.mohtech.app.feature.dashboard.ui

import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.Payer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeeklySpendingChartTest {

    // 2026-11-18 is Wednesday
    // Wednesday 2026-11-18T12:00:00Z -> epoch millis: 1795003200000
    private val wednesdayInstant = Instant.parse("2026-11-18T12:00:00Z")
    private val timeZone = TimeZone.UTC

    @Test
    fun testWeeklySpendingCycleStartsOnSaturdayAndEndsOnFriday() {
        val days = calculateWeeklySpending(
            expenses = emptyList(),
            weeklyBudget = 700.0,
            timeZone = timeZone,
            nowInstant = wednesdayInstant
        )

        assertEquals(7, days.size)
        // Saturday to Friday ordering
        val expectedNames = listOf("السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة")
        val expectedShortNames = listOf("سبت", "أحد", "اثنين", "ثلاثاء", "أربعاء", "خميس", "جمعة")

        for (i in 0..6) {
            assertEquals(i, days[i].dayIndex)
            assertEquals(expectedNames[i], days[i].dayName)
            assertEquals(expectedShortNames[i], days[i].dayShortName)
        }

        assertEquals(LocalDate(2026, 11, 14), days[0].date) // Saturday
        assertEquals(DayOfWeek.SATURDAY, days[0].date.dayOfWeek)
        assertEquals(LocalDate(2026, 11, 15), days[1].date) // Sunday
        assertEquals(LocalDate(2026, 11, 16), days[2].date) // Monday
        assertEquals(LocalDate(2026, 11, 17), days[3].date) // Tuesday
        assertEquals(LocalDate(2026, 11, 18), days[4].date) // Wednesday (Today)
        assertEquals(LocalDate(2026, 11, 19), days[5].date) // Thursday
        assertEquals(LocalDate(2026, 11, 20), days[6].date) // Friday
        assertEquals(DayOfWeek.FRIDAY, days[6].date.dayOfWeek)

        assertFalse(days[0].isToday)
        assertFalse(days[3].isToday)
        assertTrue(days[4].isToday, "Wednesday should be flagged as isToday = true")
        assertFalse(days[5].isToday)
    }

    @Test
    fun testDailyAggregationAndExceededBudgetThreshold() {
        val saturdayMillis = Instant.parse("2026-11-14T09:00:00Z").toEpochMilliseconds()
        val mondayMillis1 = Instant.parse("2026-11-16T10:00:00Z").toEpochMilliseconds()
        val mondayMillis2 = Instant.parse("2026-11-16T15:30:00Z").toEpochMilliseconds()
        val wednesdayMillis = Instant.parse("2026-11-18T08:00:00Z").toEpochMilliseconds()

        val expenses = listOf(
            ExpenseItem(
                id = "1",
                title = "بنزين",
                amount = 80.0,
                category = ExpenseCategory.TRANSPORT,
                timestamp = saturdayMillis
            ),
            ExpenseItem(
                id = "2",
                title = "سوبرماركت",
                amount = 120.0,
                category = ExpenseCategory.GROCERIES,
                timestamp = mondayMillis1
            ),
            ExpenseItem(
                id = "3",
                title = "قهوة",
                amount = 35.0,
                category = ExpenseCategory.DINING,
                timestamp = mondayMillis2
            ),
            ExpenseItem(
                id = "4",
                title = "فطور",
                amount = 50.0,
                category = ExpenseCategory.DINING,
                timestamp = wednesdayMillis
            )
        )

        // Weekly budget 700.0 -> daily threshold is 100.0
        val days = calculateWeeklySpending(
            expenses = expenses,
            weeklyBudget = 700.0,
            timeZone = timeZone,
            nowInstant = wednesdayInstant
        )

        // Saturday: 80.0 <= 100.0 -> isExceeded = false
        assertEquals(80.0, days[0].totalAmount)
        assertFalse(days[0].isExceeded, "Saturday (80.0) is within daily budget (100.0)")

        // Sunday: 0.0 -> isExceeded = false
        assertEquals(0.0, days[1].totalAmount)
        assertFalse(days[1].isExceeded)

        // Monday: 120.0 + 35.0 = 155.0 > 100.0 -> isExceeded = true (CoralRose)
        assertEquals(155.0, days[2].totalAmount)
        assertTrue(days[2].isExceeded, "Monday (155.0) exceeds daily budget (100.0)")

        // Tuesday: 0.0
        assertEquals(0.0, days[3].totalAmount)
        assertFalse(days[3].isExceeded)

        // Wednesday: 50.0 <= 100.0 -> isExceeded = false
        assertEquals(50.0, days[4].totalAmount)
        assertFalse(days[4].isExceeded)

        // Thursday & Friday: 0.0
        assertEquals(0.0, days[5].totalAmount)
        assertEquals(0.0, days[6].totalAmount)
    }

    @Test
    fun testZeroWeeklyBudgetDoesNotFlagExceeded() {
        val saturdayMillis = Instant.parse("2026-11-14T10:00:00Z").toEpochMilliseconds()
        val expenses = listOf(
            ExpenseItem(
                id = "1",
                title = "شراء هاتف",
                amount = 2500.0,
                category = ExpenseCategory.GENERAL,
                timestamp = saturdayMillis
            )
        )

        val days = calculateWeeklySpending(
            expenses = expenses,
            weeklyBudget = 0.0,
            timeZone = timeZone,
            nowInstant = wednesdayInstant
        )

        assertEquals(2500.0, days[0].totalAmount)
        assertFalse(days[0].isExceeded, "When weekly budget is 0.0, days should not be marked as exceeded")
    }

    @Test
    fun testSaturdayAsCurrentDaySetsFirstDayAsToday() {
        val saturdayInstant = Instant.parse("2026-11-14T14:00:00Z")
        val days = calculateWeeklySpending(
            expenses = emptyList(),
            weeklyBudget = 500.0,
            timeZone = timeZone,
            nowInstant = saturdayInstant
        )

        assertTrue(days[0].isToday)
        assertFalse(days[1].isToday)
        assertFalse(days[6].isToday)
    }

    @Test
    fun testFridayAsCurrentDaySetsLastDayAsToday() {
        val fridayInstant = Instant.parse("2026-11-20T20:00:00Z")
        val days = calculateWeeklySpending(
            expenses = emptyList(),
            weeklyBudget = 500.0,
            timeZone = timeZone,
            nowInstant = fridayInstant
        )

        assertFalse(days[0].isToday)
        assertFalse(days[4].isToday)
        assertTrue(days[6].isToday)
    }

    @Test
    fun testReceivableAndDeletedExpensesAreExcludedFromDailyTotals() {
        val tuesdayMillis = Instant.parse("2026-11-17T10:00:00Z").toEpochMilliseconds()
        val wednesdayMillis = Instant.parse("2026-11-18T10:00:00Z").toEpochMilliseconds()
        val expenses = listOf(
            ExpenseItem(
                id = "tuesday_receivable_only",
                title = "دين على خالد",
                amount = 75.0,
                myShare = 0.0,
                category = ExpenseCategory.GENERAL,
                timestamp = tuesdayMillis,
                recordType = ExpenseRecordType.RECEIVABLE
            ),
            ExpenseItem(
                id = "personal_1",
                title = "فطور",
                amount = 30.0,
                category = ExpenseCategory.DINING,
                timestamp = wednesdayMillis,
                recordType = ExpenseRecordType.PERSONAL
            ),
            ExpenseItem(
                id = "receivable_1",
                title = "دين على أحمد",
                amount = 100.0,
                myShare = 0.0,
                category = ExpenseCategory.GENERAL,
                timestamp = wednesdayMillis,
                recordType = ExpenseRecordType.RECEIVABLE
            ),
            ExpenseItem(
                id = "deleted_1",
                title = "محذوف",
                amount = 200.0,
                category = ExpenseCategory.GENERAL,
                timestamp = wednesdayMillis,
                deletedAt = wednesdayMillis + 1000L
            )
        )

        val days = calculateWeeklySpending(
            expenses = expenses,
            weeklyBudget = 700.0,
            timeZone = timeZone,
            nowInstant = wednesdayInstant
        )
        val models = buildWeeklyChartDisplayModels(
            days = days,
            currency = "₪",
            weeklyBudget = 700.0
        )

        // Tuesday (day with only RECEIVABLE) must report 0 total, 0 count, and "0 ₪، بلا مصاريف"
        assertEquals(0.0, days[3].totalAmount)
        assertEquals(0, days[3].expensesCount)
        assertEquals("0 ₪، بلا مصاريف", models[3].tooltipDetail)

        // Wednesday (1 PERSONAL + 1 RECEIVABLE + 1 deleted) must count only the PERSONAL expense
        assertEquals(30.0, days[4].totalAmount)
        assertEquals(1, days[4].expensesCount)
    }

    @Test
    fun testMapDragXToDayIndexHandlesRtlLtrAndEdgeCases() {
        val width = 700f

        // LTR: 0 -> 0, 699 -> 6, all 7 buckets covered
        for (bucket in 0..6) {
            val x = bucket * 100f + 50f
            assertEquals(bucket, mapDragXToDayIndex(x, width, isRtl = false))
        }
        assertEquals(0, mapDragXToDayIndex(-50f, width, isRtl = false))
        assertEquals(6, mapDragXToDayIndex(900f, width, isRtl = false))

        // RTL: right edge -> 0 (Saturday), left edge -> 6 (Friday)
        for (bucket in 0..6) {
            val x = bucket * 100f + 50f
            assertEquals(6 - bucket, mapDragXToDayIndex(x, width, isRtl = true))
        }
        assertEquals(6, mapDragXToDayIndex(-50f, width, isRtl = true))
        assertEquals(0, mapDragXToDayIndex(900f, width, isRtl = true))

        // Exact k/7 boundary consistency across LTR & RTL (no 1-ULP float truncation)
        assertEquals(3, mapDragXToDayIndex(300f, width, isRtl = false))
        assertEquals(3, mapDragXToDayIndex(400f, width, isRtl = true))
        for (k in 1..6) {
            assertEquals(k, mapDragXToDayIndex(k * 100f, width, isRtl = false))
            assertEquals(k, mapDragXToDayIndex(width - k * 100f, width, isRtl = true))
        }

        // Invalid width / NaN
        assertEquals(0, mapDragXToDayIndex(Float.NaN, width, isRtl = true))
        assertEquals(0, mapDragXToDayIndex(100f, 0f, isRtl = false))
        assertEquals(0, mapDragXToDayIndex(100f, -10f, isRtl = true))
        assertEquals(0, mapDragXToDayIndex(100f, Float.NaN, isRtl = false))
    }

    @Test
    fun testBuildWeeklyChartDisplayModelsFormatsJodIlsAndArabicPlurals() {
        val days = listOf(
            DaySpendingData(0, "السبت", "سبت", LocalDate(2026, 11, 14), 0.0, 0, false, false),
            DaySpendingData(1, "الأحد", "أحد", LocalDate(2026, 11, 15), 12.345, 1, false, false),
            DaySpendingData(2, "الاثنين", "اثنين", LocalDate(2026, 11, 16), 25.50, 2, false, false),
            DaySpendingData(3, "الثلاثاء", "ثلاثاء", LocalDate(2026, 11, 17), 40.0, 5, true, false),
            DaySpendingData(4, "الأربعاء", "أربعاء", LocalDate(2026, 11, 18), 110.0, 11, false, true),
            DaySpendingData(5, "الخميس", "خميس", LocalDate(2026, 11, 19), 0.0, 0, false, false),
            DaySpendingData(6, "الجمعة", "جمعة", LocalDate(2026, 11, 20), 0.0, 0, false, false)
        )

        val jodModels = buildWeeklyChartDisplayModels(days, currency = "د.أ", weeklyBudget = 700.0)
        assertEquals("0", jodModels[0].formattedAmount)
        assertEquals("بلا مصاريف", jodModels[0].countText)
        assertEquals("12.345", jodModels[1].formattedAmount)
        assertEquals("مصروف واحد", jodModels[1].countText)
        assertEquals("25.5", jodModels[2].formattedAmount)
        assertEquals("مصروفان", jodModels[2].countText)
        assertEquals("40", jodModels[3].formattedAmount)
        assertEquals("5 مصاريف", jodModels[3].countText)
        assertEquals("الثلاثاء (اليوم):", jodModels[3].tooltipHeader)
        assertEquals("11 مصروفاً", jodModels[4].countText)

        val ilsModels = buildWeeklyChartDisplayModels(days, currency = "₪", weeklyBudget = 700.0)
        assertEquals("12.35", ilsModels[1].formattedAmount)
        assertEquals("25.5", ilsModels[2].formattedAmount)

        // Full Arabic plural grammar assertions: 0, 1, 2, 3, 10, 11, 100, 101, 103, 110, 111
        assertEquals("بلا مصاريف", formatArabicExpenseCount(0))
        assertEquals("مصروف واحد", formatArabicExpenseCount(1))
        assertEquals("مصروفان", formatArabicExpenseCount(2))
        assertEquals("3 مصاريف", formatArabicExpenseCount(3))
        assertEquals("10 مصاريف", formatArabicExpenseCount(10))
        assertEquals("11 مصروفاً", formatArabicExpenseCount(11))
        assertEquals("100 مصروف", formatArabicExpenseCount(100))
        assertEquals("101 مصروف", formatArabicExpenseCount(101))
        assertEquals("103 مصاريف", formatArabicExpenseCount(103))
        assertEquals("110 مصاريف", formatArabicExpenseCount(110))
        assertEquals("111 مصروفاً", formatArabicExpenseCount(111))
    }
}
