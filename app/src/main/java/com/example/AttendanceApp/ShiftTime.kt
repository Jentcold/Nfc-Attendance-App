package com.example.AttendanceApp

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

const val LATE_LEAVE_CUTOFF_MINUTES = 4 * 60

private val CLOCK_PATTERN = Regex("(\\d+):(\\d+)\\s*(AM|PM)", RegexOption.IGNORE_CASE)

// Formats a date the way the sheet stores it
internal fun sheetDate(date: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

// Formats a time the way the sheet stores it
internal fun sheetTime(date: Date): String = SimpleDateFormat("hh:mm a", Locale.US).format(date)

// Converts a 12-hour time to minutes since midnight
internal fun clockMinutes(time: String): Int? {
    val match = CLOCK_PATTERN.find(time) ?: return null
    val (hour, minute, period) = match.destructured
    val hour24 = hour.toInt() % 12 + if (period.equals("PM", ignoreCase = true)) 12 else 0
    return hour24 * 60 + minute.toInt()
}

// Checks if a scan closes a shift from the day before
internal fun isLeaveAfterMidnight(rowDate: String, arrival: String, scanDate: String, scanTime: String): Boolean {
    val arrivalMinutes = clockMinutes(arrival) ?: return false
    val scanMinutes = clockMinutes(scanTime) ?: return false
    if (scanMinutes >= LATE_LEAVE_CUTOFF_MINUTES || arrivalMinutes <= scanMinutes) return false

    val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return try {
        parser.parse(scanDate)!!.time - parser.parse(rowDate)!!.time == TimeUnit.DAYS.toMillis(1)
    } catch (_: Exception) {
        false
    }
}

// Returns when a row was last scanned
internal fun lastScanMillis(date: String, arrival: String, leave: String): Long {
    val latestTime = leave.ifBlank { arrival }
    if (latestTime.isBlank()) return 0L
    return try {
        val parsed = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.US).parse("$date $latestTime") ?: return 0L
        val arrivalMinutes = clockMinutes(arrival)
        val leaveMinutes = clockMinutes(leave)
        val leftAfterMidnight = arrivalMinutes != null && leaveMinutes != null &&
            leaveMinutes < arrivalMinutes && leaveMinutes < LATE_LEAVE_CUTOFF_MINUTES
        Calendar.getInstance().apply {
            time = parsed
            if (leftAfterMidnight) add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
    } catch (_: Exception) {
        0L
    }
}
