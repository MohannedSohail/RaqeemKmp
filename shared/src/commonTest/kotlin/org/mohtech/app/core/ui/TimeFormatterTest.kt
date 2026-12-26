package org.mohtech.app.core.ui

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeFormatterTest {

    private val utc = TimeZone.UTC

    private fun epochFor(hour: Int, minute: Int): Long =
        LocalDateTime(2026, 12, 1, hour, minute, 0, 0).toInstant(utc).toEpochMilliseconds()

    @Test
    fun formatsMidnightAs12AmArabic() {
        assertEquals("12:00 ص", formatExpenseTime(epochFor(0, 0), utc))
    }

    @Test
    fun formatsMorningWithZeroPaddedMinutes() {
        assertEquals("9:05 ص", formatExpenseTime(epochFor(9, 5), utc))
    }

    @Test
    fun formatsNoonAs12PmArabic() {
        assertEquals("12:00 م", formatExpenseTime(epochFor(12, 0), utc))
    }

    @Test
    fun formatsAfternoonIn12HourArabic() {
        assertEquals("3:52 م", formatExpenseTime(epochFor(15, 52), utc))
    }
}

