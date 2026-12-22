package com.example.AttendanceApp

data class UserRecord(
    val uid: String,
    val name: String
)

data class AttendanceRecord(
    val id: Long,
    val uid: String,
    val name: String,
    val date: String,
    val arrival: String,
    val leave: String
)

data class ScanResult(
    val statusMessage: String,
    val isRefused: Boolean,
    val updatedRecord: AttendanceRecord? = null
)
