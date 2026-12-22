package com.example.AttendanceApp

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class RecordScanTest {

    private class TestDbContext(base: Context) : ContextWrapper(base) {
        override fun getDatabasePath(name: String): File = super.getDatabasePath("test_$name")
    }

    private lateinit var context: Context
    private lateinit var db: AttendanceDbHelper

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase("test_workshop_attendance.db")
        db = AttendanceDbHelper(TestDbContext(context))
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase("test_workshop_attendance.db")
    }

    // Records a scan at a given time
    private fun scan(date: String, time: String): ScanResult {
        val millis = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.US).parse("$date $time")!!.time
        return db.recordScan("U1", "Test", date, time, millis)
    }

    // Lists the times of one day
    private fun rows(date: String) = db.getAttendanceForDate(date).map { it.arrival to it.leave }

    // Replaces local rows with the sheet rows
    private fun syncFromSheet(vararg dates: String) =
        db.replaceAllWithSheetData(listOf(UserRecord("U1", "Test")), dates.flatMap { db.getAttendanceForDate(it) })

    @Test
    fun leaveAfterMidnightClosesTheArrivalDaysRow() {
        scan("2026-12-21", "04:00 PM")
        val leave = scan("2026-12-22", "12:30 AM")

        assertEquals("Left at 12:30 AM", leave.statusMessage)
        assertEquals("2026-12-21", leave.updatedRecord!!.date)
        assertEquals(listOf("04:00 PM" to "12:30 AM"), rows("2026-12-21"))
        assertTrue(rows("2026-12-22").isEmpty())
    }

    @Test
    fun secondTapAfterSyncIsStillRefused() {
        scan("2026-12-21", "04:00 PM")
        scan("2026-12-22", "12:30 AM")
        syncFromSheet("2026-12-21", "2026-12-22")

        assertTrue(scan("2026-12-22", "12:40 AM").isRefused)
    }

    @Test
    fun sameDayScansAreUnchanged() {
        assertEquals("Arrived at 10:00 AM", scan("2026-12-21", "10:00 AM").statusMessage)
        assertTrue(scan("2026-12-21", "10:10 AM").isRefused)
        assertEquals("Left at 02:00 PM", scan("2026-12-21", "02:00 PM").statusMessage)
        assertEquals("Arrived at 04:00 PM", scan("2026-12-21", "04:00 PM").statusMessage)
        assertEquals("Left at 09:00 PM", scan("2026-12-21", "09:00 PM").statusMessage)
        assertEquals(listOf("10:00 AM" to "02:00 PM", "04:00 PM" to "09:00 PM"), rows("2026-12-21"))
    }

    @Test
    fun forgottenLeaveStillGivesNewArrivalNextMorning() {
        scan("2026-12-21", "04:00 PM")
        assertEquals("Arrived at 10:00 AM", scan("2026-12-22", "10:00 AM").statusMessage)
        assertEquals(listOf("04:00 PM" to ""), rows("2026-12-21"))
        assertEquals(listOf("10:00 AM" to ""), rows("2026-12-22"))
    }

    @Test
    fun shiftStartedAfterMidnightStaysOnItsOwnDate() {
        assertEquals("Arrived at 12:30 AM", scan("2026-12-22", "12:30 AM").statusMessage)
        assertEquals("Left at 03:00 AM", scan("2026-12-22", "03:00 AM").statusMessage)
        assertEquals(listOf("12:30 AM" to "03:00 AM"), rows("2026-12-22"))
    }

    @Test
    fun scanDuringSyncIsNotOverwritten() {
        val revision = db.revision
        scan("2026-12-21", "10:00 AM")

        assertFalse(db.replaceAllWithSheetData(emptyList(), emptyList(), revision))
        assertEquals(listOf("10:00 AM" to ""), rows("2026-12-21"))
        assertEquals(1, db.getUnsyncedAttendance().size)
    }

    @Test
    fun lateArrivalUploadDoesNotHideAnUnsentLeave() {
        val arrival = scan("2026-12-21", "10:00 AM").updatedRecord!!
        val leave = scan("2026-12-21", "02:00 PM").updatedRecord!!

        db.markAttendanceSynced(arrival)
        assertEquals(listOf(leave), db.getUnsyncedAttendance())
        db.markAttendanceSynced(leave)
        assertTrue(db.getUnsyncedAttendance().isEmpty())
    }

    @Test
    fun upgradeFromVersionFiveKeepsData() {
        scan("2026-12-21", "10:00 AM")
        db.writableDatabase.apply {
            execSQL("DROP INDEX idx_attendance_uid")
            execSQL("DROP INDEX idx_attendance_date")
            version = 5
        }
        db.close()
        db = AttendanceDbHelper(TestDbContext(context))

        assertEquals(listOf("10:00 AM" to ""), rows("2026-12-21"))
        assertEquals(6, db.readableDatabase.version)
    }
}
