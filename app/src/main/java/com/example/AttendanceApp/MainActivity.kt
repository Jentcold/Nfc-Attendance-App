package com.example.AttendanceApp

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

const val SERVER: String = BuildConfig.SERVER
const val MIN_SCAN_INTERVAL_MINUTES = 30L
const val SYNC_INTERVAL_MS = 10_000L

class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    private var nfc: NfcAdapter? = null
    @Volatile private var busy = false
    private val isSyncing = AtomicBoolean(false)
    private lateinit var dbHelper: AttendanceDbHelper

    private lateinit var statusCard: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var nfcBadge: TextView
    private lateinit var syncBadge: TextView
    private lateinit var burgerButton: TextView
    private lateinit var tableTitle: TextView
    private lateinit var tableContainer: LinearLayout
    private lateinit var dateButton: Button
    private var pullScroll: PullRefreshScrollView? = null
    @Volatile private var onSyncFinished: (() -> Unit)? = null

    private var selectedDateStr: String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    private val syncHandler = Handler(Looper.getMainLooper())
    private val syncRunnable = object : Runnable {
        override fun run() {
            syncWithSheet()
            syncHandler.postDelayed(this, SYNC_INTERVAL_MS)
        }
    }

    private val bgDark = Color.parseColor("#0F172A")
    private val cardDefault = Color.parseColor("#1E293B")
    private val borderDefault = Color.parseColor("#334155")
    private val textPrimary = Color.parseColor("#F8FAFC")
    private val textSecondary = Color.parseColor("#94A3B8")

    private val colorReady = Color.parseColor("#38BDF8")
    private val colorBusy = Color.parseColor("#FBBF24")
    private val colorSuccess = Color.parseColor("#22C55E")
    private val colorError = Color.parseColor("#EF4444")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgDark
        window.navigationBarColor = bgDark

        dbHelper = AttendanceDbHelper(this)
        buildUi()

        nfc = NfcAdapter.getDefaultAdapter(this)
        when {
            nfc == null -> {
                updateBadge(nfcBadge, "NO NFC", colorError)
                setCardState("Hardware Error", "Device does not support NFC", colorError)
            }
            !nfc!!.isEnabled -> {
                updateBadge(nfcBadge, "DISABLED", colorBusy)
                setCardState("NFC is Off", "Enable NFC in settings", colorBusy)
            }
            else -> {
                updateBadge(nfcBadge, "● ACTIVE", colorSuccess)
                setCardState("Ready to Scan", "Hold tag against back of device", colorReady)
            }
        }

        refreshLocalTable()
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (nfc != null && nfc!!.isEnabled) {
            updateBadge(nfcBadge, "● ACTIVE", colorSuccess)
            nfc?.enableReaderMode(
                this, this,
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                        NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                        NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null
            )
        }
        syncWithSheet()
        syncHandler.postDelayed(syncRunnable, SYNC_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
        syncHandler.removeCallbacks(syncRunnable)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            setPadding(dp(16), dp(20), dp(16), dp(12))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginEnd = dp(10)
            }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val appTitle = TextView(this).apply {
            text = "Workshop Attendance"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
        }

        val appSub = TextView(this).apply {
            text = "30m Cooldown • 10s Live Sync"
            textSize = 11f
            setTextColor(textSecondary)
        }

        titleCol.addView(appTitle)
        titleCol.addView(appSub)

        val rightControlsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        burgerButton = TextView(this).apply {
            text = "☰"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(2), dp(10), dp(3))
            background = makeRoundedBg(cardDefault, borderDefault, dp(8), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            setOnClickListener { showBurgerMenu() }
        }

        val badgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        syncBadge = TextView(this).apply {
            text = "☁ SYNCED"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorSuccess)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = makeRoundedBg(cardDefault, colorSuccess, dp(20), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { syncWithSheet() }
        }

        nfcBadge = TextView(this).apply {
            text = "● CHECKING"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorReady)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = makeRoundedBg(cardDefault, borderDefault, dp(20), dp(1))
        }

        badgesRow.addView(syncBadge)
        badgesRow.addView(nfcBadge)

        rightControlsCol.addView(burgerButton)
        rightControlsCol.addView(badgesRow)

        header.addView(logo)
        header.addView(titleCol)
        header.addView(rightControlsCol)
        root.addView(header)

        statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(22), dp(20), dp(22))
            background = makeRoundedBg(cardDefault, colorReady, dp(14), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }

        statusTitle = TextView(this).apply {
            text = "Ready to Scan"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        }

        statusSubtitle = TextView(this).apply {
            text = "Tap tag to log arrival/departure"
            textSize = 12f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }

        statusCard.addView(statusTitle)
        statusCard.addView(statusSubtitle)
        root.addView(statusCard)

        val tableHeaderLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }

        tableTitle = TextView(this).apply {
            text = "DAILY LOG"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        dateButton = Button(this).apply {
            text = "📅 $selectedDateStr"
            textSize = 11f
            setTextColor(textPrimary)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { showDatePicker() }
        }

        tableHeaderLayout.addView(tableTitle)
        tableHeaderLayout.addView(dateButton)
        root.addView(tableHeaderLayout)

        val colHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = makeRoundedBg(Color.parseColor("#172033"), borderDefault, dp(6), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }

        val hName = TextView(this).apply {
            text = "NAME"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
        }
        val hArrival = TextView(this).apply {
            text = "ARRIVE"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorSuccess)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val hLeave = TextView(this).apply {
            text = "LEAVE"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorReady)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        colHeaderRow.addView(hName)
        colHeaderRow.addView(hArrival)
        colHeaderRow.addView(hLeave)
        root.addView(colHeaderRow)

        val pullIndicator = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 12f
            setTextColor(colorReady)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        }
        root.addView(pullIndicator)

        val scroll = PullRefreshScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isVerticalScrollBarEnabled = false
            indicator = pullIndicator
            onRefresh = {
                onSyncFinished = { pullScroll?.finishRefresh() }
                syncWithSheet(showFeedback = true)
            }
        }
        pullScroll = scroll

        tableContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        scroll.addView(tableContainer)
        root.addView(scroll)

        setContentView(root)
    }

    private fun createDarkSpinnerAdapter(items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(textPrimary)
                tv.setBackgroundColor(cardDefault)
                tv.setPadding(dp(10), dp(10), dp(10), dp(10))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(textPrimary)
                tv.setBackgroundColor(bgDark)
                tv.setPadding(dp(12), dp(12), dp(12), dp(12))
                return tv
            }
        }.apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun showBurgerMenu() {
        val popup = PopupMenu(this, burgerButton)
        popup.menu.add(0, 1, 0, "📊 Monthly Report")

        popup.setOnMenuItemClickListener { item ->
            if (item.itemId == 1) {
                showMonthPickerForReport()
                true
            } else {
                false
            }
        }
        popup.show()
    }

    private fun showMonthPickerForReport() {
        val cal = Calendar.getInstance()
        val currentYear = cal.get(Calendar.YEAR)
        val currentMonth = cal.get(Calendar.MONTH)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            gravity = Gravity.CENTER
        }

        val months = arrayOf(
            "01 - January", "02 - February", "03 - March", "04 - April",
            "05 - May", "06 - June", "07 - July", "08 - August",
            "09 - September", "10 - October", "11 - November", "12 - December"
        )
        val monthSpinner = Spinner(this).apply {
            adapter = createDarkSpinnerAdapter(months.toList())
            setSelection(currentMonth)
            setBackgroundColor(cardDefault)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply {
                marginEnd = dp(8)
            }
        }

        val years = List(5) { idx -> (currentYear - 2 + idx).toString() }
        val yearSpinner = Spinner(this).apply {
            adapter = createDarkSpinnerAdapter(years)
            setSelection(2)
            setBackgroundColor(cardDefault)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        container.addView(monthSpinner)
        container.addView(yearSpinner)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Monthly Report")
            .setMessage("Select the month to build in Google Sheets:")
            .setView(container)
            .setPositiveButton("Generate") { _, _ ->
                val selectedMonthNum = monthSpinner.selectedItemPosition + 1
                val selectedYearStr = yearSpinner.selectedItem.toString()
                val monthPrefix = String.format(Locale.US, "%s-%02d", selectedYearStr, selectedMonthNum)
                fetchMonthlyReport(monthPrefix)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun fetchMonthlyReport(monthPrefix: String) {
        if (busy) return
        busy = true
        setCardState("Generating Report...", "Building $monthPrefix report in Google Sheets", colorBusy)

        Thread {
            try {
                val res = post(
                    JSONObject()
                        .put("action", "get_monthly_report")
                        .put("month", monthPrefix)
                )

                if (!res.optBoolean("success", false)) {
                    throw Exception(res.optString("error", "Failed to build report"))
                }

                val rowsArray = res.getJSONArray("rows")

                runOnUiThread {
                    setCardState(
                        "Report Ready ($monthPrefix)",
                        "${rowsArray.length()} staff records",
                        colorSuccess
                    )
                    busy = false
                    showReportPreview(monthPrefix, rowsArray)
                }
                vibrate()
            } catch (e: Exception) {
                runOnUiThread {
                    setCardState("Report Failed", e.message ?: "Network error", colorError)
                    busy = false
                }
            }
        }.start()
    }

    private fun showReportPreview(monthPrefix: String, rows: JSONArray) {
        var totalHours = 0.0
        var attendanceSum = 0.0
        var counted = 0
        for (i in 0 until rows.length()) {
            val r = rows.optJSONObject(i) ?: continue
            totalHours += r.optDouble("totalHours", 0.0)
            attendanceSum += r.optDouble("attendanceRatePct", 0.0)
            counted++
        }
        val avgAttendance = if (counted > 0) attendanceSum / counted else 0.0

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }

        content.addView(TextView(this).apply {
            text = String.format(
                Locale.US, "%d staff  •  Avg attendance %.1f%%  •  %.1f h total",
                counted, avgAttendance, totalHours
            )
            setTextColor(textSecondary)
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
        })

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (counted == 0) {
            list.addView(TextView(this).apply {
                text = "No attendance records for this month."
                setTextColor(textSecondary)
                textSize = 14f
                setPadding(0, dp(8), 0, dp(8))
            })
        }

        for (i in 0 until rows.length()) {
            val r = rows.optJSONObject(i) ?: continue
            val net = r.optDouble("netVarianceHours", 0.0)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = makeRoundedBg(cardDefault, borderDefault, dp(12), dp(1))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            card.addView(TextView(this).apply {
                text = r.optString("person", "")
                setTextColor(textPrimary)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = String.format(
                    Locale.US, "Attendance %.1f%%  (%s days)",
                    r.optDouble("attendanceRatePct", 0.0),
                    r.optString("daysAttendedRatio", "0/0")
                )
                setTextColor(colorReady)
                textSize = 13f
            })
            card.addView(TextView(this).apply {
                text = String.format(
                    Locale.US, "Total %.1f h  •  Avg %.2f h/day  •  Target %.1f h",
                    r.optDouble("totalHours", 0.0),
                    r.optDouble("avgHoursPerDay", 0.0),
                    r.optDouble("shiftHours", 5.0)
                )
                setTextColor(textSecondary)
                textSize = 12f
            })
            card.addView(TextView(this).apply {
                text = if (net >= 0) String.format(Locale.US, "Overtime +%.1f h", net)
                else String.format(Locale.US, "Deficit %.1f h", net)
                setTextColor(if (net >= 0) colorSuccess else colorError)
                textSize = 12f
            })
            list.addView(card)
        }

        content.addView(ScrollView(this).apply {
            addView(list)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.5).toInt()
            )
        })

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Report $monthPrefix")
            .setView(content)
            .create()

        content.addView(Button(this).apply {
            text = "Close"
            isAllCaps = false
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            background = makeRoundedBg(cardDefault, borderDefault, dp(26), dp(1))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14); bottomMargin = dp(8) }
            setOnClickListener { dialog.dismiss() }
        })

        dialog.show()
    }

    private fun showDatePicker() {
        val cal = Calendar.getInstance()
        DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                selectedDateStr = String.format(Locale.getDefault(), "%04d-%02d-%02d", year, month + 1, dayOfMonth)
                dateButton.text = "📅 $selectedDateStr"
                refreshLocalTable()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun refreshLocalTable() {
        val records = dbHelper.getAttendanceForDate(selectedDateStr)
        val uniquePeopleCount = records.map { it.uid }.distinct().size
        runOnUiThread {
            tableTitle.text = if (records.isEmpty()) {
                "DAILY LOG"
            } else {
                "DAILY LOG • $uniquePeopleCount STAFF (${records.size} SHIFTS)"
            }
            tableContainer.removeAllViews()
            if (records.isEmpty()) {
                val emptyTv = TextView(this).apply {
                    text = "No records found for $selectedDateStr"
                    textSize = 13f
                    setTextColor(textSecondary)
                    setPadding(dp(16), dp(20), dp(16), dp(20))
                    gravity = Gravity.CENTER
                }
                tableContainer.addView(emptyTv)
            } else {
                for (rec in records) {
                    addTableRow(rec.name, rec.arrival, rec.leave)
                }
            }
        }
    }

    private fun addTableRow(name: String, arrival: String, leave: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = makeRoundedBg(cardDefault, borderDefault, dp(8), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }

        val nameTv = TextView(this).apply {
            text = name
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
        }

        val arrivalTv = TextView(this).apply {
            text = if (arrival.isBlank()) "-" else arrival
            textSize = 11f
            setTextColor(colorSuccess)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val leaveTv = TextView(this).apply {
            text = if (leave.isBlank()) "-" else leave
            textSize = 11f
            setTextColor(colorReady)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        row.addView(nameTv)
        row.addView(arrivalTv)
        row.addView(leaveTv)

        tableContainer.addView(row)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != NfcAdapter.ACTION_TECH_DISCOVERED &&
            action != NfcAdapter.ACTION_TAG_DISCOVERED &&
            action != NfcAdapter.ACTION_NDEF_DISCOVERED
        ) return

        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        val tag: Tag? = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        setIntent(Intent())
        if (tag != null) onTagDiscovered(tag)
    }

    override fun onTagDiscovered(tag: Tag) {
        if (busy) return
        busy = true
        val uid = tag.id.joinToString(":") { "%02x".format(it) }

        val existingUser = dbHelper.findUser(uid)
        if (existingUser != null) {
            processAttendanceLocallyAndPost(uid, existingUser.name)
            busy = false
        } else {
            runOnUiThread { askName(uid) }
        }
    }

    private fun askName(uid: String) {
        setCardState("Unregistered Tag", "Enter name to register ($uid)", colorBusy)

        val container = FrameLayout(this).apply { setPadding(dp(20), dp(12), dp(20), 0) }
        val input = EditText(this).apply {
            hint = "Full Name"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
        }
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Register New Tag")
            .setMessage("Tag UID: $uid")
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("Register & Log") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    setCardState("Cancelled", "Name cannot be empty", colorError)
                    busy = false
                    return@setPositiveButton
                }
                val newUser = UserRecord(uid = uid, name = name)
                dbHelper.registerUser(newUser)
                pushUserImmediately(newUser)
                processAttendanceLocallyAndPost(uid, name)
                busy = false
            }
            .setNegativeButton("Cancel") { _, _ ->
                setCardState("Ready to Scan", "Hold tag against back of device", colorReady)
                busy = false
            }
            .show()
    }

    private fun processAttendanceLocallyAndPost(uid: String, name: String) {
        val nowMillis = System.currentTimeMillis()
        val nowDate = Date(nowMillis)
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(nowDate)
        val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(nowDate)

        val result = dbHelper.recordScan(uid, name, todayStr, timeStr, nowMillis)
        val accent = if (result.isRefused) colorError else colorSuccess

        runOnUiThread {
            setCardState(name, result.statusMessage.uppercase(Locale.getDefault()), accent)
            if (selectedDateStr == todayStr && !result.isRefused) {
                refreshLocalTable()
            }
        }
        vibrate()

        if (!result.isRefused && result.updatedRecord != null) {
            pushAttendanceImmediately(result.updatedRecord)
        }
    }

    private fun pushUserImmediately(user: UserRecord) {
        runOnUiThread { updateBadge(syncBadge, "↻ POSTING", colorBusy) }
        Thread {
            try {
                val res = post(
                    JSONObject()
                        .put("action", "sync_user")
                        .put("uid", user.uid)
                        .put("name", user.name)
                )
                if (res.optBoolean("success", false)) {
                    dbHelper.markUserSynced(user.uid)
                    runOnUiThread { updateBadge(syncBadge, "☁ SYNCED", colorSuccess) }
                } else {
                    runOnUiThread { updateBadge(syncBadge, "⚠ OFFLINE", colorBusy) }
                }
            } catch (_: Exception) {
                runOnUiThread { updateBadge(syncBadge, "⚠ OFFLINE", colorBusy) }
            }
        }.start()
    }

    private fun pushAttendanceImmediately(record: AttendanceRecord) {
        runOnUiThread { updateBadge(syncBadge, "↻ POSTING", colorBusy) }
        Thread {
            try {
                val res = post(
                    JSONObject()
                        .put("action", "sync_attendance")
                        .put("uid", record.uid)
                        .put("name", record.name)
                        .put("date", record.date)
                        .put("arrival", record.arrival)
                        .put("leave", record.leave)
                )
                if (res.optBoolean("success", false)) {
                    dbHelper.markAttendanceSynced(record.id)
                    runOnUiThread { updateBadge(syncBadge, "☁ SYNCED", colorSuccess) }
                } else {
                    runOnUiThread { updateBadge(syncBadge, "⚠ OFFLINE", colorBusy) }
                }
            } catch (_: Exception) {
                runOnUiThread { updateBadge(syncBadge, "⚠ OFFLINE", colorBusy) }
            }
        }.start()
    }

    private fun syncWithSheet(showFeedback: Boolean = false) {
        if (!isSyncing.compareAndSet(false, true)) {
            runOnUiThread { onSyncFinished?.invoke(); onSyncFinished = null }
            return
        }

        if (showFeedback) {
            runOnUiThread {
                setCardState("Syncing from Sheet...", "Mirroring Google Sheet database", colorBusy)
                updateBadge(syncBadge, "⬇ PULLING", colorBusy)
            }
        }

        Thread {
            try {
                var pendingPushFailed = false

                val unsyncedUsers = dbHelper.getUnsyncedUsers()
                val unsyncedLogs = dbHelper.getUnsyncedAttendance()

                if (unsyncedUsers.isNotEmpty() || unsyncedLogs.isNotEmpty()) {
                    runOnUiThread { updateBadge(syncBadge, "↻ RETRYING", colorBusy) }
                }

                for (u in unsyncedUsers) {
                    try {
                        val res = post(
                            JSONObject()
                                .put("action", "sync_user")
                                .put("uid", u.uid)
                                .put("name", u.name)
                        )
                        if (res.optBoolean("success", false)) {
                            dbHelper.markUserSynced(u.uid)
                        } else {
                            pendingPushFailed = true
                        }
                    } catch (_: Exception) {
                        pendingPushFailed = true
                    }
                }

                for (log in unsyncedLogs) {
                    try {
                        val res = post(
                            JSONObject()
                                .put("action", "sync_attendance")
                                .put("uid", log.uid)
                                .put("name", log.name)
                                .put("date", log.date)
                                .put("arrival", log.arrival)
                                .put("leave", log.leave)
                        )
                        if (res.optBoolean("success", false)) {
                            dbHelper.markAttendanceSynced(log.id)
                        } else {
                            pendingPushFailed = true
                        }
                    } catch (_: Exception) {
                        pendingPushFailed = true
                    }
                }

                if (pendingPushFailed) {
                    runOnUiThread {
                        updateBadge(syncBadge, "⚠ OFFLINE", colorBusy)
                        if (showFeedback) {
                            setCardState("Sync Failed", "Could not reach Google Sheet — will retry automatically", colorError)
                        }
                    }
                    return@Thread
                }

                val pullRes = post(JSONObject().put("action", "pull_all"))
                if (!pullRes.optBoolean("success", false)) {
                    throw Exception(pullRes.optString("error", "Pull failed"))
                }

                val usersJson = pullRes.getJSONArray("users")
                val recordsJson = pullRes.getJSONArray("records")

                val pulledUsers = mutableListOf<UserRecord>()
                for (i in 0 until usersJson.length()) {
                    val u = usersJson.getJSONObject(i)
                    pulledUsers.add(
                        UserRecord(uid = u.getString("uid"), name = u.getString("name"))
                    )
                }

                val pulledRecords = mutableListOf<AttendanceRecord>()
                for (i in 0 until recordsJson.length()) {
                    val r = recordsJson.getJSONObject(i)
                    pulledRecords.add(
                        AttendanceRecord(
                            id = 0L,
                            uid = r.getString("uid"),
                            name = r.getString("name"),
                            date = r.getString("date"),
                            arrival = r.optString("arrival", ""),
                            leave = r.optString("leave", "")
                        )
                    )
                }

                dbHelper.replaceAllWithSheetData(pulledUsers, pulledRecords)

                runOnUiThread {
                    refreshLocalTable()
                    updateBadge(syncBadge, "☁ SYNCED", colorSuccess)
                    if (showFeedback) {
                        setCardState(
                            "Sheet Sync Complete",
                            "Loaded ${pulledUsers.size} users & ${pulledRecords.size} shifts",
                            colorSuccess
                        )
                        vibrate()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateBadge(syncBadge, "⚠ OFFLINE", colorError)
                    if (showFeedback) {
                        setCardState("Force Sync Failed", e.message ?: "Network error", colorError)
                    }
                }
            } finally {
                isSyncing.set(false)
                runOnUiThread { onSyncFinished?.invoke(); onSyncFinished = null }
            }
        }.start()
    }

    private fun post(body: JSONObject): JSONObject {
        val url = URL(SERVER)
        var c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 10000
        c.readTimeout = 45000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }

        if (c.responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
            c.responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
            c.responseCode == HttpURLConnection.HTTP_SEE_OTHER
        ) {
            val newUrl = URL(c.getHeaderField("Location"))
            c = newUrl.openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }

        if (c.responseCode >= 400) throw Exception("HTTP ${c.responseCode}")
        return JSONObject(c.inputStream.bufferedReader().readText())
    }

    private fun setCardState(title: String, subtitle: String, accentColor: Int) {
        statusTitle.text = title
        statusTitle.setTextColor(accentColor)
        statusSubtitle.text = subtitle
        statusCard.background = makeRoundedBg(cardDefault, accentColor, dp(14), dp(2))
    }

    private fun updateBadge(badge: TextView, text: String, color: Int) {
        badge.text = text
        badge.setTextColor(color)
        badge.background = makeRoundedBg(cardDefault, color, dp(20), dp(1))
    }

    private fun makeRoundedBg(fillColor: Int, strokeColor: Int, radiusPx: Int, strokePx: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            setStroke(strokePx, strokeColor)
            cornerRadius = radiusPx.toFloat()
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            v.vibrate(100)
        }
    }
}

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

class AttendanceDbHelper(context: Context) : SQLiteOpenHelper(context, "workshop_attendance.db", null, 5) {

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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 5) {
            db.execSQL("DROP TABLE IF EXISTS attendance")
            db.execSQL("DROP TABLE IF EXISTS users")
            onCreate(db)
        }
    }

    fun replaceAllWithSheetData(users: List<UserRecord>, records: List<AttendanceRecord>) {
        val db = writableDatabase
        val parser = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.US)

        db.beginTransaction()
        try {
            db.delete("users", null, null)
            db.delete("attendance", null, null)

            for (u in users) {
                val cv = ContentValues().apply {
                    put("uid", u.uid)
                    put("name", u.name)
                    put("synced", 1)
                }
                db.insertWithOnConflict("users", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            for (r in records) {
                val latestTimeStr = r.leave.ifBlank { r.arrival }
                val parsedMillis = try {
                    if (latestTimeStr.isNotBlank()) {
                        parser.parse("${r.date} $latestTimeStr")?.time ?: 0L
                    } else {
                        0L
                    }
                } catch (_: Exception) {
                    0L
                }

                val cv = ContentValues().apply {
                    put("uid", r.uid)
                    put("name", r.name)
                    put("date", r.date)
                    put("arrival", r.arrival)
                    put("leave", r.leave)
                    put("last_scan_millis", parsedMillis)
                    put("synced", 1)
                }
                db.insert("attendance", null, cv)
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun findUser(uid: String): UserRecord? {
        readableDatabase.rawQuery(
            "SELECT uid, name FROM users WHERE uid = ?",
            arrayOf(uid)
        ).use { cursor ->
            return if (cursor.moveToFirst()) {
                UserRecord(
                    uid = cursor.getString(0),
                    name = cursor.getString(1)
                )
            } else null
        }
    }

    fun registerUser(user: UserRecord) {
        val cv = ContentValues().apply {
            put("uid", user.uid)
            put("name", user.name)
            put("synced", 0)
        }
        writableDatabase.insertWithOnConflict("users", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun recordScan(
        uid: String,
        name: String,
        dateStr: String,
        timeStr: String,
        nowMillis: Long
    ): ScanResult {
        val db = writableDatabase
        val minCooldownMillis = TimeUnit.MINUTES.toMillis(MIN_SCAN_INTERVAL_MINUTES)

        db.rawQuery(
            "SELECT id, date, arrival, leave, last_scan_millis FROM attendance WHERE uid = ? ORDER BY id DESC LIMIT 1",
            arrayOf(uid)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val lastId = cursor.getLong(0)
                val lastDate = cursor.getString(1)
                val existingArrival = cursor.getString(2) ?: ""
                val existingLeave = cursor.getString(3) ?: ""
                val lastScanMillis = cursor.getLong(4)

                val elapsedMillis = nowMillis - lastScanMillis
                if (elapsedMillis < minCooldownMillis) {
                    val remainingMillis = minCooldownMillis - elapsedMillis
                    val remainingMinutes = ((remainingMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
                    return ScanResult(
                        statusMessage = "Refused: Wait $remainingMinutes min (${MIN_SCAN_INTERVAL_MINUTES}m rule)",
                        isRefused = true
                    )
                }

                if (lastDate == dateStr && existingArrival.isNotEmpty() && existingLeave.isEmpty()) {
                    val cv = ContentValues().apply {
                        put("name", name)
                        put("leave", timeStr)
                        put("last_scan_millis", nowMillis)
                        put("synced", 0)
                    }
                    db.update("attendance", cv, "id = ?", arrayOf(lastId.toString()))
                    return ScanResult(
                        statusMessage = "Left at $timeStr",
                        isRefused = false,
                        updatedRecord = AttendanceRecord(lastId, uid, name, dateStr, existingArrival, timeStr)
                    )
                }
            }

            val cv = ContentValues().apply {
                put("uid", uid)
                put("name", name)
                put("date", dateStr)
                put("arrival", timeStr)
                put("leave", "")
                put("last_scan_millis", nowMillis)
                put("synced", 0)
            }
            val newId = db.insert("attendance", null, cv)
            return ScanResult(
                statusMessage = "Arrived at $timeStr",
                isRefused = false,
                updatedRecord = AttendanceRecord(newId, uid, name, dateStr, timeStr, "")
            )
        }
    }

    fun getAttendanceForDate(dateStr: String): List<AttendanceRecord> {
        val list = mutableListOf<AttendanceRecord>()
        readableDatabase.rawQuery(
            "SELECT id, uid, name, date, arrival, leave FROM attendance WHERE date = ? ORDER BY id ASC",
            arrayOf(dateStr)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    AttendanceRecord(
                        id = cursor.getLong(0),
                        uid = cursor.getString(1),
                        name = cursor.getString(2),
                        date = cursor.getString(3),
                        arrival = cursor.getString(4) ?: "",
                        leave = cursor.getString(5) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun getUnsyncedUsers(): List<UserRecord> {
        val list = mutableListOf<UserRecord>()
        readableDatabase.rawQuery(
            "SELECT uid, name FROM users WHERE synced = 0",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    UserRecord(
                        uid = cursor.getString(0),
                        name = cursor.getString(1)
                    )
                )
            }
        }
        return list
    }

    fun markUserSynced(uid: String) {
        val cv = ContentValues().apply { put("synced", 1) }
        writableDatabase.update("users", cv, "uid = ?", arrayOf(uid))
    }

    fun getUnsyncedAttendance(): List<AttendanceRecord> {
        val list = mutableListOf<AttendanceRecord>()
        readableDatabase.rawQuery(
            "SELECT id, uid, name, date, arrival, leave FROM attendance WHERE synced = 0 ORDER BY id ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    AttendanceRecord(
                        id = cursor.getLong(0),
                        uid = cursor.getString(1),
                        name = cursor.getString(2),
                        date = cursor.getString(3),
                        arrival = cursor.getString(4) ?: "",
                        leave = cursor.getString(5) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun markAttendanceSynced(id: Long) {
        val cv = ContentValues().apply { put("synced", 1) }
        writableDatabase.update("attendance", cv, "id = ?", arrayOf(id.toString()))
    }
}

class PullRefreshScrollView(context: Context) : ScrollView(context) {
    var indicator: TextView? = null
    var onRefresh: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val maxPullPx = (80 * density).toInt()
    private val thresholdPx = (56 * density).toInt()
    private val holdPx = (40 * density).toInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var startY = 0f
    private var pulling = false
    private var refreshing = false
    private var currentHeight = 0

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.rawY
                pulling = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrollY > 0) startY = ev.rawY
                val dy = ev.rawY - startY
                if (!pulling && !refreshing && scrollY == 0 && dy > touchSlop) {
                    pulling = true
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                if (pulling) {
                    val pull = ((dy - touchSlop) * 0.5f).toInt().coerceIn(0, maxPullPx)
                    setIndicator(pull, if (pull >= thresholdPx) "Release to sync" else "↓ Pull to sync")
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pulling) {
                    pulling = false
                    if (currentHeight >= thresholdPx) {
                        refreshing = true
                        animateIndicatorTo(holdPx, "Syncing…")
                        onRefresh?.invoke()
                    } else {
                        animateIndicatorTo(0, null)
                    }
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    fun finishRefresh() {
        if (!refreshing) return
        refreshing = false
        animateIndicatorTo(0, null)
    }

    private fun setIndicator(height: Int, text: String?) {
        val v = indicator ?: return
        currentHeight = height
        if (text != null) v.text = text
        v.layoutParams = v.layoutParams.apply { this.height = height }
        v.alpha = (height.toFloat() / thresholdPx).coerceIn(0f, 1f)
    }

    private fun animateIndicatorTo(target: Int, text: String?) {
        if (text != null) indicator?.text = text
        ValueAnimator.ofInt(currentHeight, target).apply {
            duration = 180
            addUpdateListener { setIndicator(it.animatedValue as Int, null) }
            start()
        }
    }
}