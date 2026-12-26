package org.mohtech.app.core.ui

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Formats an epoch-millisecond timestamp into a concise 12-hour Arabic time string
 * (e.g. "3:05 م" or "11:40 ص").
 */
fun formatExpenseTime(
    timestampMs: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val localTime = Instant.fromEpochMilliseconds(timestampMs).toLocalDateTime(timeZone).time
    val hour24 = localTime.hour
    val hour12 = when {
        hour24 == 0 -> 12
        hour24 > 12 -> hour24 - 12
        else -> hour24
    }
    val period = if (hour24 < 12) "ص" else "م"
    val minute = localTime.minute.toString().padStart(2, '0')
    return "$hour12:$minute $period"
}

