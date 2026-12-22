package com.example.AttendanceApp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OvernightShiftTest {

    // Checks if a scan closes a row
    private fun closes(rowDate: String, arrival: String, scanDate: String, scanTime: String) =
        isLeaveAfterMidnight(rowDate, arrival, scanDate, scanTime)

    @Test
    fun scanAfterMidnightClosesYesterdaysShift() {
        assertTrue(closes("2026-12-21", "04:00 PM", "2026-12-22", "12:30 AM"))
    }

    @Test
    fun cutoffIsFourAm() {
        assertTrue(closes("2026-12-21", "04:00 PM", "2026-12-22", "03:59 AM"))
        assertFalse(closes("2026-12-21", "04:00 PM", "2026-12-22", "04:00 AM"))
        assertFalse(closes("2026-12-21", "04:00 PM", "2026-12-22", "12:30 PM"))
    }

    @Test
    fun worksAcrossMonthAndYearEnd() {
        assertTrue(closes("2026-12-31", "04:00 PM", "2027-01-01", "12:30 AM"))
        assertTrue(closes("2028-02-28", "04:00 PM", "2028-02-29", "12:30 AM"))
    }

    @Test
    fun onlyThePreviousDayCounts() {
        assertFalse(closes("2026-12-20", "04:00 PM", "2026-12-22", "12:30 AM"))
        assertFalse(closes("2026-12-22", "04:00 PM", "2026-12-22", "12:30 AM"))
    }

    @Test
    fun shiftOfTwentyFourHoursOrMoreIsNotClosed() {
        assertFalse(closes("2026-12-21", "12:30 AM", "2026-12-22", "12:30 AM"))
        assertFalse(closes("2026-12-21", "12:10 AM", "2026-12-22", "12:30 AM"))
    }

    @Test
    fun handTypedArrivalIsUnderstood() {
        assertTrue(closes("2026-12-21", "9:30PM", "2026-12-22", "12:30 AM"))
    }

    @Test
    fun unreadableValuesAreNotClosed() {
        assertFalse(closes("bad", "04:00 PM", "2026-12-22", "12:30 AM"))
        assertFalse(closes("2026-12-21", "4:30MP", "2026-12-22", "12:30 AM"))
    }

    @Test
    fun lastScanOfOvernightRowIsOnTheNextDay() {
        assertEquals(
            lastScanMillis("2026-12-22", "12:30 AM", ""),
            lastScanMillis("2026-12-21", "04:00 PM", "12:30 AM")
        )
    }

    @Test
    fun lastScanOfOtherRowsStaysOnTheRowsDate() {
        val fivePm = lastScanMillis("2026-12-21", "05:00 PM", "")
        assertEquals(fivePm, lastScanMillis("2026-12-21", "10:00 AM", "05:00 PM"))
        assertEquals(fivePm, lastScanMillis("2026-12-21", "11:30 PM", "05:00 PM"))
        assertEquals(0L, lastScanMillis("2026-12-21", "", ""))
    }
}
