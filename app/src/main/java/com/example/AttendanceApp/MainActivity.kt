package com.example.AttendanceApp

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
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
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val SYNC_INTERVAL_MS = 10_000L

private const val BG_DARK = 0xFF0F172A.toInt()
private const val BG_TABLE_HEADER = 0xFF172033.toInt()
private const val CARD = 0xFF1E293B.toInt()
private const val BORDER = 0xFF334155.toInt()
private const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
private const val TEXT_SECONDARY = 0xFF94A3B8.toInt()
private const val TEXT_HINT = 0xFF64748B.toInt()
private const val READY = 0xFF38BDF8.toInt()
private const val BUSY = 0xFFFBBF24.toInt()
private const val SUCCESS = 0xFF22C55E.toInt()
private const val ERROR = 0xFFEF4444.toInt()

private val MONTHS = listOf(
    "01 - January", "02 - February", "03 - March", "04 - April",
    "05 - May", "06 - June", "07 - July", "08 - August",
    "09 - September", "10 - October", "11 - November", "12 - December"
)

class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    private val api = SheetApi(BuildConfig.SERVER)
    private lateinit var db: AttendanceDbHelper

    private val network = Executors.newCachedThreadPool()
    private val tableLoader = Executors.newSingleThreadExecutor()

    private var nfc: NfcAdapter? = null
    private var nfcEnabled: Boolean? = null
    private val isScanning = AtomicBoolean(false)
    private val isReporting = AtomicBoolean(false)
    private val isSyncing = AtomicBoolean(false)

    private var appliedPayload: String? = null
    private var appliedRevision = -1L

    private lateinit var statusCard: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var nfcBadge: TextView
    private lateinit var syncBadge: TextView
    private lateinit var burgerButton: TextView
    private lateinit var tableTitle: TextView
    private lateinit var tableContainer: LinearLayout
    private lateinit var dateButton: Button
    private lateinit var pullScroll: PullRefreshScrollView

    private var selectedDate = sheetDate(Date())
    private var isFollowingToday = true
    private var shownDate: String? = null
    private var shownRecords: List<AttendanceRecord>? = null

    private val syncHandler = Handler(Looper.getMainLooper())
    private val syncRunnable = object : Runnable {
        // Syncs and schedules the next sync
        override fun run() {
            followToday()
            syncWithSheet()
            syncHandler.postDelayed(this, SYNC_INTERVAL_MS)
        }
    }

    // Sets up the screen
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG_DARK
        window.navigationBarColor = BG_DARK

        db = AttendanceDbHelper.get(this)
        nfc = NfcAdapter.getDefaultAdapter(this)
        buildUi()
        updateNfcState()
        refreshTable()
        handleIntent(intent)
    }

    // Starts scanning and syncing
    override fun onResume() {
        super.onResume()
        if (nfc != null) updateNfcState()
        if (nfcEnabled == true) {
            nfc?.enableReaderMode(
                this, this,
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                    NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null
            )
        }
        syncRunnable.run()
    }

    // Stops scanning and syncing
    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
        syncHandler.removeCallbacks(syncRunnable)
    }

    // Stops the table loader
    override fun onDestroy() {
        super.onDestroy()
        tableLoader.shutdown()
    }

    // Shows whether NFC is available
    private fun updateNfcState() {
        val adapter = nfc
        if (adapter == null) {
            setBadge(nfcBadge, "NO NFC", ERROR)
            setStatus("Hardware Error", "Device does not support NFC", ERROR)
            return
        }

        val enabled = adapter.isEnabled
        if (enabled == nfcEnabled) return
        nfcEnabled = enabled
        if (enabled) {
            setBadge(nfcBadge, "● ACTIVE", SUCCESS)
            showReady()
        } else {
            setBadge(nfcBadge, "DISABLED", BUSY)
            setStatus("NFC is Off", "Enable NFC in settings", BUSY)
        }
    }

    // Builds the whole screen
    @Suppress("DEPRECATION")
    private fun buildUi() {
        val root = column().apply {
            setBackgroundColor(BG_DARK)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(
                    dp(16) + insets.systemWindowInsetLeft,
                    dp(20) + insets.systemWindowInsetTop,
                    dp(16) + insets.systemWindowInsetRight,
                    dp(12) + insets.systemWindowInsetBottom
                )
                insets
            }
        }

        root.addView(buildHeader())
        root.addView(buildStatusCard())
        root.addView(buildTableTitleRow())
        root.addView(buildTableHeader())

        val pullIndicator = label("", 12f, READY, bold = true, align = Gravity.CENTER)
        root.addView(pullIndicator, LinearLayout.LayoutParams(MATCH_PARENT, 0))

        tableContainer = column()
        pullScroll = PullRefreshScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            indicator = pullIndicator
            onRefresh = { syncWithSheet(showFeedback = true) }
            addView(tableContainer)
        }
        root.addView(pullScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    // Builds the logo, title, menu and badges
    private fun buildHeader(): View {
        val logo = ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }

        val titles = column().apply {
            addView(label("Workshop Attendance", 18f, TEXT_PRIMARY, bold = true))
            addView(label("30m Cooldown • 10s Live Sync", 11f, TEXT_SECONDARY))
        }

        burgerButton = label("☰", 16f, TEXT_PRIMARY, bold = true, align = Gravity.CENTER).apply {
            setPadding(dp(10), dp(2), dp(10), dp(3))
            background = roundedBackground(CARD, BORDER, 8)
            contentDescription = "Menu"
            setOnClickListener { showMenu() }
        }

        syncBadge = badge("☁ SYNCED", SUCCESS, SUCCESS).apply {
            setOnClickListener { syncWithSheet() }
        }
        nfcBadge = badge("● CHECKING", READY, BORDER)

        val badges = row().apply {
            addView(syncBadge, wrapParams().apply { marginEnd = dp(6) })
            addView(nfcBadge)
        }

        val controls = column().apply {
            gravity = Gravity.END
            addView(burgerButton, wrapParams().apply { bottomMargin = dp(6) })
            addView(badges, wrapParams())
        }

        return row().apply {
            setPadding(0, 0, 0, dp(12))
            addView(logo, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })
            addView(titles, weightParams(1f))
            addView(controls)
        }
    }

    // Builds the scan status card
    private fun buildStatusCard(): View {
        statusTitle = label("Ready to Scan", 20f, TEXT_PRIMARY, bold = true, align = Gravity.CENTER)
        statusSubtitle = label("Tap tag to log arrival/departure", 12f, TEXT_SECONDARY, align = Gravity.CENTER)
            .apply { setPadding(0, dp(4), 0, 0) }

        statusCard = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(22), dp(20), dp(22))
            background = roundedBackground(CARD, READY, 14, 2)
            layoutParams = fullWidthParams(bottom = 12)
            addView(statusTitle)
            addView(statusSubtitle)
        }
        return statusCard
    }

    // Builds the log title and date button
    private fun buildTableTitleRow(): View {
        tableTitle = label("DAILY LOG", 11f, TEXT_SECONDARY, bold = true).apply { letterSpacing = 0.08f }
        dateButton = Button(this).apply {
            text = "📅 $selectedDate"
            textSize = 11f
            setTextColor(TEXT_PRIMARY)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { showDatePicker() }
        }
        return row().apply {
            setPadding(0, 0, 0, dp(6))
            addView(tableTitle, weightParams(1f))
            addView(dateButton)
        }
    }

    // Builds the table column names
    private fun buildTableHeader(): View = row().apply {
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = roundedBackground(BG_TABLE_HEADER, BORDER, 6)
        layoutParams = fullWidthParams(bottom = 6)
        addView(label("NAME", 11f, TEXT_SECONDARY, bold = true), weightParams(1.2f))
        addView(label("ARRIVE", 11f, SUCCESS, bold = true, align = Gravity.CENTER), weightParams(1f))
        addView(label("LEAVE", 11f, READY, bold = true, align = Gravity.CENTER), weightParams(1f))
    }

    // Opens the menu
    private fun showMenu() {
        PopupMenu(this, burgerButton).apply {
            menu.add("📊 Monthly Report").setOnMenuItemClickListener {
                showMonthPicker()
                true
            }
            show()
        }
    }

    // Asks which month to report
    private fun showMonthPicker() {
        val now = Calendar.getInstance()
        val currentYear = now.get(Calendar.YEAR)
        val years = List(5) { (currentYear - 2 + it).toString() }

        val monthSpinner = darkSpinner(MONTHS, now.get(Calendar.MONTH))
        val yearSpinner = darkSpinner(years, 2)
        val content = row().apply {
            setPadding(dp(20), dp(16), dp(20), dp(8))
            gravity = Gravity.CENTER
            addView(monthSpinner, weightParams(1.4f).apply { marginEnd = dp(8) })
            addView(yearSpinner, weightParams(1f))
        }

        dialogBuilder()
            .setTitle("Monthly Report")
            .setMessage("Select the month to build in Google Sheets:")
            .setView(content)
            .setPositiveButton("Generate") { _, _ ->
                val month = monthSpinner.selectedItemPosition + 1
                fetchMonthlyReport(String.format(Locale.US, "%s-%02d", yearSpinner.selectedItem, month))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Creates a dark dropdown
    private fun darkSpinner(items: List<String>, selected: Int): Spinner {
        val darkAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            // Styles the selected item
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                style(super.getView(position, convertView, parent), CARD, 10)

            // Styles a dropdown item
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                style(super.getDropDownView(position, convertView, parent), BG_DARK, 12)

            // Applies the dark colors
            private fun style(view: View, fill: Int, padding: Int): View = (view as TextView).apply {
                setTextColor(TEXT_PRIMARY)
                setBackgroundColor(fill)
                setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
            }
        }
        darkAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        return Spinner(this).apply {
            adapter = darkAdapter
            setSelection(selected)
            setBackgroundColor(CARD)
        }
    }

    // Requests a monthly report
    private fun fetchMonthlyReport(month: String) {
        if (!isReporting.compareAndSet(false, true)) return
        setStatus("Generating Report...", "Building $month report in Google Sheets", BUSY)

        network.execute {
            try {
                val rows = api.monthlyReport(month)
                onUi {
                    setStatus("Report Ready ($month)", "${rows.length()} staff records", SUCCESS)
                    showReport(month, rows)
                    vibrate()
                }
            } catch (e: Exception) {
                onUi { setStatus("Report Failed", e.message ?: "Network error", ERROR) }
            } finally {
                isReporting.set(false)
            }
        }
    }

    // Shows a monthly report
    private fun showReport(month: String, rows: JSONArray) {
        val people = List(rows.length()) { rows.optJSONObject(it) }.filterNotNull()
        val totalHours = people.sumOf { it.optDouble("totalHours", 0.0) }
        val averageAttendance =
            if (people.isEmpty()) 0.0 else people.sumOf { it.optDouble("attendanceRatePct", 0.0) } / people.size

        val list = column()
        if (people.isEmpty()) {
            list.addView(label("No attendance records for this month.", 14f, TEXT_SECONDARY).apply {
                setPadding(0, dp(8), 0, dp(8))
            })
        }
        for (person in people) {
            val net = person.optDouble("netVarianceHours", 0.0)
            val attendance = String.format(
                Locale.US, "Attendance %.1f%%  (%s days)",
                person.optDouble("attendanceRatePct", 0.0),
                person.optString("daysAttendedRatio", "0/0")
            )
            val hours = String.format(
                Locale.US, "Total %.1f h  •  Avg %.2f h/day  •  Target %.1f h",
                person.optDouble("totalHours", 0.0),
                person.optDouble("avgHoursPerDay", 0.0),
                person.optDouble("shiftHours", 5.0)
            )
            val variance = String.format(Locale.US, if (net >= 0) "Overtime +%.1f h" else "Deficit %.1f h", net)

            list.addView(column().apply {
                background = roundedBackground(CARD, BORDER, 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = fullWidthParams(bottom = 8)
                addView(label(person.optString("person", ""), 15f, TEXT_PRIMARY, bold = true))
                addView(label(attendance, 13f, READY))
                addView(label(hours, 12f, TEXT_SECONDARY))
                addView(label(variance, 12f, if (net >= 0) SUCCESS else ERROR))
            })
        }

        val summary = String.format(
            Locale.US, "%d staff  •  Avg attendance %.1f%%  •  %.1f h total",
            people.size, averageAttendance, totalHours
        )
        val content = column().apply {
            setPadding(dp(16), dp(12), dp(16), dp(4))
            addView(label(summary, 13f, TEXT_SECONDARY).apply { setPadding(0, 0, 0, dp(10)) })
            addView(
                ScrollView(this@MainActivity).apply { addView(list) },
                LinearLayout.LayoutParams(MATCH_PARENT, resources.displayMetrics.heightPixels / 2)
            )
        }

        val dialog = dialogBuilder().setTitle("Report $month").setView(content).create()
        content.addView(Button(this).apply {
            text = "Close"
            isAllCaps = false
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TEXT_PRIMARY)
            background = roundedBackground(CARD, BORDER, 26)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = fullWidthParams(top = 14, bottom = 8)
            setOnClickListener { dialog.dismiss() }
        })
        dialog.show()
    }

    // Asks which day to show
    private fun showDatePicker() {
        val now = Calendar.getInstance()
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                isFollowingToday = picked == sheetDate(Date())
                showDate(picked)
            },
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH),
            now.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    // Moves the log to the new day after midnight
    private fun followToday() {
        val today = sheetDate(Date())
        if (isFollowingToday && selectedDate != today) showDate(today)
    }

    // Shows the log of a day
    private fun showDate(date: String) {
        selectedDate = date
        dateButton.text = "📅 $date"
        refreshTable()
    }

    // Loads the selected day in the background
    private fun refreshTable() {
        val date = selectedDate
        tableLoader.execute {
            val records = db.getAttendanceForDate(date)
            onUi { if (date == selectedDate) showTable(date, records) }
        }
    }

    // Draws the log if it changed
    private fun showTable(date: String, records: List<AttendanceRecord>) {
        if (date == shownDate && records == shownRecords) return
        shownDate = date
        shownRecords = records

        tableContainer.removeAllViews()
        if (records.isEmpty()) {
            tableTitle.text = "DAILY LOG"
            tableContainer.addView(
                label("No records found for $date", 13f, TEXT_SECONDARY, align = Gravity.CENTER).apply {
                    setPadding(dp(16), dp(20), dp(16), dp(20))
                },
                fullWidthParams()
            )
            return
        }

        val staffCount = records.distinctBy { it.uid }.size
        tableTitle.text = "DAILY LOG • $staffCount STAFF (${records.size} SHIFTS)"
        for (record in records) tableContainer.addView(buildTableRow(record))
    }

    // Builds one log row
    private fun buildTableRow(record: AttendanceRecord): View = row().apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = roundedBackground(CARD, BORDER, 8)
        layoutParams = fullWidthParams(bottom = 6)
        addView(label(record.name, 13f, TEXT_PRIMARY, bold = true), weightParams(1.2f))
        addView(label(record.arrival.ifBlank { "-" }, 11f, SUCCESS, align = Gravity.CENTER), weightParams(1f))
        addView(label(record.leave.ifBlank { "-" }, 11f, READY, align = Gravity.CENTER), weightParams(1f))
    }

    // Receives a tag while the app is open
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // Reads the tag that opened the app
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

    // Logs a known tag or registers a new one
    override fun onTagDiscovered(tag: Tag) {
        if (!isScanning.compareAndSet(false, true)) return
        val uid = tag.id.joinToString(":") { "%02x".format(Locale.US, it) }

        val user = db.findUser(uid)
        if (user == null) {
            onUi { askName(uid) }
        } else {
            logScan(user)
            isScanning.set(false)
        }
    }

    // Asks for the name of a new tag
    private fun askName(uid: String) {
        setStatus("Unregistered Tag", "Enter name to register ($uid)", BUSY)

        val input = EditText(this).apply {
            hint = "Full Name"
            setTextColor(Color.WHITE)
            setHintTextColor(TEXT_HINT)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
        }
        val content = FrameLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(input)
        }

        dialogBuilder()
            .setTitle("Register New Tag")
            .setMessage("Tag UID: $uid")
            .setView(content)
            .setCancelable(false)
            .setPositiveButton("Register & Log") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    setStatus("Cancelled", "Name cannot be empty", ERROR)
                } else {
                    val user = UserRecord(uid, name)
                    db.registerUser(user)
                    push { api.pushUser(user).also { if (it) db.markUserSynced(user) } }
                    logScan(user)
                }
                isScanning.set(false)
            }
            .setNegativeButton("Cancel") { _, _ ->
                showReady()
                isScanning.set(false)
            }
            .show()
    }

    // Saves a scan and uploads it
    private fun logScan(user: UserRecord) {
        val now = Date()
        val result = db.recordScan(user.uid, user.name, sheetDate(now), sheetTime(now), now.time)

        onUi {
            val accent = if (result.isRefused) ERROR else SUCCESS
            setStatus(user.name, result.statusMessage.uppercase(Locale.US), accent)
            if (!result.isRefused) refreshTable()
        }
        vibrate()

        val record = result.updatedRecord ?: return
        push { api.pushAttendance(record).also { if (it) db.markAttendanceSynced(record) } }
    }

    // Runs an upload and shows its result
    private fun push(upload: () -> Boolean) {
        onUi { setBadge(syncBadge, "↻ POSTING", BUSY) }
        network.execute {
            val uploaded = upload()
            onUi {
                if (uploaded) setBadge(syncBadge, "☁ SYNCED", SUCCESS) else setBadge(syncBadge, "⚠ OFFLINE", BUSY)
            }
        }
    }

    // Uploads pending changes, then downloads the sheet
    private fun syncWithSheet(showFeedback: Boolean = false) {
        if (!isSyncing.compareAndSet(false, true)) {
            pullScroll.finishRefresh()
            return
        }
        if (showFeedback) {
            setStatus("Syncing from Sheet...", "Mirroring Google Sheet database", BUSY)
            setBadge(syncBadge, "⬇ PULLING", BUSY)
        }

        network.execute {
            try {
                val revision = db.revision
                if (uploadPending()) {
                    downloadSheet(revision, showFeedback)
                } else {
                    onUi {
                        setBadge(syncBadge, "⚠ OFFLINE", BUSY)
                        if (showFeedback) {
                            setStatus("Sync Failed", "Could not reach Google Sheet — will retry automatically", ERROR)
                        }
                    }
                }
            } catch (e: Exception) {
                onUi {
                    setBadge(syncBadge, "⚠ OFFLINE", ERROR)
                    if (showFeedback) setStatus("Force Sync Failed", e.message ?: "Network error", ERROR)
                }
            } finally {
                isSyncing.set(false)
                onUi { pullScroll.finishRefresh() }
            }
        }
    }

    // Uploads rows that are not in the sheet yet
    private fun uploadPending(): Boolean {
        val users = db.getUnsyncedUsers()
        val records = db.getUnsyncedAttendance()
        if (users.isNotEmpty() || records.isNotEmpty()) {
            onUi { setBadge(syncBadge, "↻ RETRYING", BUSY) }
        }

        var uploaded = true
        for (user in users) {
            if (api.pushUser(user)) db.markUserSynced(user) else uploaded = false
        }
        for (record in records) {
            if (api.pushAttendance(record)) db.markAttendanceSynced(record) else uploaded = false
        }
        return uploaded
    }

    // Applies the sheet contents if they changed
    private fun downloadSheet(revision: Long, showFeedback: Boolean) {
        val payload = api.pull()
        val isUnchanged = payload == appliedPayload && revision == appliedRevision
        val data = if (isUnchanged && !showFeedback) null else SheetApi.parse(payload)

        var isCurrent = isUnchanged
        if (data != null && !isUnchanged && db.replaceAllWithSheetData(data.users, data.records, revision)) {
            appliedPayload = payload
            appliedRevision = revision
            isCurrent = true
        }

        onUi {
            refreshTable()
            setBadge(syncBadge, "☁ SYNCED", SUCCESS)
            if (showFeedback && isCurrent && data != null) {
                setStatus(
                    "Sheet Sync Complete",
                    "Loaded ${data.users.size} users & ${data.records.size} shifts",
                    SUCCESS
                )
                vibrate()
            }
        }
    }

    // Runs on the main thread while the screen exists
    private fun onUi(action: () -> Unit) = runOnUiThread { if (!isDestroyed) action() }

    // Shows the idle status
    private fun showReady() = setStatus("Ready to Scan", "Hold tag against back of device", READY)

    // Updates the status card
    private fun setStatus(title: String, subtitle: String, accent: Int) {
        statusTitle.text = title
        statusTitle.setTextColor(accent)
        statusSubtitle.text = subtitle
        statusCard.background = roundedBackground(CARD, accent, 14, 2)
    }

    // Updates a badge
    private fun setBadge(badge: TextView, text: String, color: Int) {
        if (badge.text.toString() == text && badge.currentTextColor == color) return
        badge.text = text
        badge.setTextColor(color)
        badge.background = roundedBackground(CARD, color, 20)
    }

    // Creates a badge
    private fun badge(text: String, color: Int, border: Int): TextView =
        label(text, 10f, color, bold = true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = roundedBackground(CARD, border, 20)
        }

    // Creates a text view
    private fun label(
        text: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
        align: Int = Gravity.START
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        gravity = align
    }

    // Creates a vertical layout
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    // Creates a horizontal layout
    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    // Creates content-sized layout params
    private fun wrapParams() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    // Creates weighted layout params
    private fun weightParams(weight: Float) = LinearLayout.LayoutParams(0, WRAP_CONTENT, weight)

    // Creates full-width layout params
    private fun fullWidthParams(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    // Creates a dark dialog
    private fun dialogBuilder() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    // Creates a rounded background
    private fun roundedBackground(fill: Int, border: Int, radius: Int, stroke: Int = 1) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(stroke), border)
        cornerRadius = dp(radius).toFloat()
    }

    // Converts dp to pixels
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // Vibrates briefly
    @Suppress("DEPRECATION")
    private fun vibrate() {
        val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(100)
        }
    }
}
