package com.example.AttendanceApp

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class SheetData(
    val users: List<UserRecord>,
    val records: List<AttendanceRecord>
)

class SheetApi(private val serverUrl: String) {

    // Sends a user to the sheet
    fun pushUser(user: UserRecord): Boolean = isAccepted(
        JSONObject()
            .put("action", "sync_user")
            .put("uid", user.uid)
            .put("name", user.name)
    )

    // Sends an attendance row to the sheet
    fun pushAttendance(record: AttendanceRecord): Boolean = isAccepted(
        JSONObject()
            .put("action", "sync_attendance")
            .put("uid", record.uid)
            .put("name", record.name)
            .put("date", record.date)
            .put("arrival", record.arrival)
            .put("leave", record.leave)
    )

    // Downloads the raw sheet contents
    fun pull(): String = post(JSONObject().put("action", "pull_all"))

    // Builds and returns a monthly report
    fun monthlyReport(month: String): JSONArray {
        val response = post(JSONObject().put("action", "get_monthly_report").put("month", month))
        return requireSuccess(response, "Failed to build report").getJSONArray("rows")
    }

    // Posts a body and reports whether the sheet accepted it
    private fun isAccepted(body: JSONObject): Boolean = try {
        JSONObject(post(body)).optBoolean("success", false)
    } catch (_: Exception) {
        false
    }

    // Posts JSON and returns the response text
    private fun post(body: JSONObject): String {
        val connection = URL(serverUrl).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 45_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }

        if (connection.responseCode >= 400) {
            connection.disconnect()
            throw IOException("HTTP ${connection.responseCode}")
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    companion object {
        // Parses downloaded sheet contents
        fun parse(response: String): SheetData {
            val json = requireSuccess(response, "Pull failed")
            val users = json.getJSONArray("users")
            val records = json.getJSONArray("records")
            return SheetData(
                users = List(users.length()) { i ->
                    val user = users.getJSONObject(i)
                    UserRecord(user.getString("uid"), user.getString("name"))
                },
                records = List(records.length()) { i ->
                    val record = records.getJSONObject(i)
                    AttendanceRecord(
                        id = 0L,
                        uid = record.getString("uid"),
                        name = record.getString("name"),
                        date = record.getString("date"),
                        arrival = record.optString("arrival", ""),
                        leave = record.optString("leave", "")
                    )
                }
            )
        }

        // Parses a response and throws if it reports an error
        private fun requireSuccess(response: String, fallback: String): JSONObject {
            val json = JSONObject(response)
            if (!json.optBoolean("success", false)) throw IOException(json.optString("error", fallback))
            return json
        }
    }
}
