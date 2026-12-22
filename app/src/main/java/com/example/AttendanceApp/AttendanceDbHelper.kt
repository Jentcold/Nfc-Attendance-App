package com.example.AttendanceApp

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.TimeUnit

const val MIN_SCAN_INTERVAL_MINUTES = 30L

class AttendanceDbHelper(context: Context) : SQLiteOpenHelper(context, "workshop_attendance.db", null, 6) {

    @Volatile
    var revision = 0L
        private set

    // Creates the tables
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE users (
                uid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                synced INTEGER DEFAULT 0
            )
        """)
        db.execSQL("""
            CREATE TABLE attendance (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uid TEXT NOT NULL,
                name TEXT NOT NULL,
                date TEXT NOT NULL,
                arrival TEXT DEFAULT '',
                leave TEXT DEFAULT '',
                last_scan_millis INTEGER NOT NULL,
                synced INTEGER DEFAULT 0
            )
        """)
        createIndexes(db)
    }

    // Upgrades an older database
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 5) {
            db.execSQL("DROP TABLE IF EXISTS attendance")
            db.execSQL("DROP TABLE IF EXISTS users")
            onCreate(db)
        } else if (oldVersion < 6) {
            createIndexes(db)
        }
    }

    // Indexes the columns used by lookups
    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_attendance_uid ON attendance(uid)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_attendance_date ON attendance(date)")
    }

    // Replaces local data unless a scan happened since expectedRevision
    @Synchronized
    fun replaceAllWithSheetData(
        users: List<UserRecord>,
        records: List<AttendanceRecord>,
        expectedRevision: Long = revision
    ): Boolean {
        if (revision != expectedRevision) return false

        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("users", null, null)
            db.delete("attendance", null, null)

            for (user in users) saveUser(db, user, synced = true)
            for (record in records) {
                val scanMillis = lastScanMillis(record.date, record.arrival, record.leave)
                insertAttendance(db, record, scanMillis, synced = true)
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }

    // Finds a user by tag
    fun findUser(uid: String): UserRecord? =
        readableDatabase.rawQuery("SELECT uid, name FROM users WHERE uid = ?", arrayOf(uid))
            .use { if (it.moveToFirst()) it.toUser() else null }

    // Saves a new user
    @Synchronized
    fun registerUser(user: UserRecord) {
        revision++
        saveUser(writableDatabase, user, synced = false)
    }

    // Records a scan as an arrival or a leave
    @Synchronized
    fun recordScan(uid: String, name: String, date: String, time: String, nowMillis: Long): ScanResult {
        val db = writableDatabase
        val cooldownMillis = TimeUnit.MINUTES.toMillis(MIN_SCAN_INTERVAL_MINUTES)

        db.rawQuery(
            "SELECT id, date, arrival, leave, last_scan_millis FROM attendance WHERE uid = ? ORDER BY id DESC LIMIT 1",
            arrayOf(uid)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val lastId = cursor.getLong(0)
                val lastDate = cursor.getString(1)
                val lastArrival = cursor.getString(2).orEmpty()
                val lastLeave = cursor.getString(3).orEmpty()
                val elapsedMillis = nowMillis - cursor.getLong(4)

                if (elapsedMillis < cooldownMillis) {
                    val remainingMinutes = (cooldownMillis - elapsedMillis + 59_999L) / 60_000L
                    return ScanResult(
                        statusMessage = "Refused: Wait $remainingMinutes min (${MIN_SCAN_INTERVAL_MINUTES}m rule)",
                        isRefused = true
                    )
                }

                val belongsToRow = lastDate == date || isLeaveAfterMidnight(lastDate, lastArrival, date, time)
                if (belongsToRow && lastArrival.isNotEmpty() && lastLeave.isEmpty()) {
                    val values = ContentValues().apply {
                        put("name", name)
                        put("leave", time)
                        put("last_scan_millis", nowMillis)
                        put("synced", 0)
                    }
                    revision++
                    db.update("attendance", values, "id = ?", arrayOf(lastId.toString()))
                    return ScanResult(
                        statusMessage = "Left at $time",
                        isRefused = false,
                        updatedRecord = AttendanceRecord(lastId, uid, name, lastDate, lastArrival, time)
                    )
                }
            }
        }

        val arrival = AttendanceRecord(0L, uid, name, date, time, "")
        revision++
        val newId = insertAttendance(db, arrival, nowMillis, synced = false)
        return ScanResult(
            statusMessage = "Arrived at $time",
            isRefused = false,
            updatedRecord = arrival.copy(id = newId)
        )
    }

    // Lists the attendance of one day
    fun getAttendanceForDate(date: String): List<AttendanceRecord> =
        queryAttendance("date = ?", arrayOf(date))

    // Lists attendance waiting for upload
    fun getUnsyncedAttendance(): List<AttendanceRecord> =
        queryAttendance("synced = 0", null)

    // Lists users waiting for upload
    fun getUnsyncedUsers(): List<UserRecord> =
        readableDatabase.rawQuery("SELECT uid, name FROM users WHERE synced = 0", null)
            .use { cursor -> cursor.mapRows { toUser() } }

    // Marks a user as uploaded
    @Synchronized
    fun markUserSynced(user: UserRecord) {
        writableDatabase.update(
            "users", syncedValues(), "uid = ? AND name = ?", arrayOf(user.uid, user.name)
        )
    }

    // Marks an attendance row as uploaded
    @Synchronized
    fun markAttendanceSynced(record: AttendanceRecord) {
        writableDatabase.update(
            "attendance", syncedValues(), "id = ? AND leave = ?", arrayOf(record.id.toString(), record.leave)
        )
    }

    // Builds the values that flag a row as uploaded
    private fun syncedValues() = ContentValues().apply { put("synced", 1) }

    // Writes a user row
    private fun saveUser(db: SQLiteDatabase, user: UserRecord, synced: Boolean) {
        val values = ContentValues().apply {
            put("uid", user.uid)
            put("name", user.name)
            put("synced", if (synced) 1 else 0)
        }
        db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // Writes an attendance row
    private fun insertAttendance(
        db: SQLiteDatabase,
        record: AttendanceRecord,
        scanMillis: Long,
        synced: Boolean
    ): Long {
        val values = ContentValues().apply {
            put("uid", record.uid)
            put("name", record.name)
            put("date", record.date)
            put("arrival", record.arrival)
            put("leave", record.leave)
            put("last_scan_millis", scanMillis)
            put("synced", if (synced) 1 else 0)
        }
        return db.insertOrThrow("attendance", null, values)
    }

    // Reads attendance rows matching a filter
    private fun queryAttendance(where: String, args: Array<String>?): List<AttendanceRecord> =
        readableDatabase.rawQuery(
            "SELECT id, uid, name, date, arrival, leave FROM attendance WHERE $where ORDER BY id ASC", args
        ).use { cursor ->
            cursor.mapRows {
                AttendanceRecord(
                    id = getLong(0),
                    uid = getString(1),
                    name = getString(2),
                    date = getString(3),
                    arrival = getString(4).orEmpty(),
                    leave = getString(5).orEmpty()
                )
            }
        }

    // Reads a user from the current row
    private fun Cursor.toUser() = UserRecord(uid = getString(0), name = getString(1))

    // Maps every row of a cursor
    private inline fun <T> Cursor.mapRows(transform: Cursor.() -> T): List<T> =
        ArrayList<T>(count).also { while (moveToNext()) it.add(transform()) }

    companion object {
        @Volatile
        private var instance: AttendanceDbHelper? = null

        // Returns the shared database
        fun get(context: Context): AttendanceDbHelper = instance ?: synchronized(this) {
            instance ?: AttendanceDbHelper(context.applicationContext).also { instance = it }
        }
    }
}
