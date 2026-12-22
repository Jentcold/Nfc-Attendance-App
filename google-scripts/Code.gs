const CONFIG_SHEET_NAME = "Config";

const PULL_MONTHS_BACK = 1;

const MAX_IMPORT_BATCH = 1000;

const MAX_OVERNIGHT_HOURS = 16;

// Handles requests from the app
function doPost(e) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(10000)) {
    return jsonResponse({ error: "Server busy, try again" });
  }

  try {
    var data = JSON.parse(e.postData.contents);
    var action = data.action;
    var ss = SpreadsheetApp.getActiveSpreadsheet();
    var sheet = ss.getSheets()[0];
    var tz = Session.getScriptTimeZone();

    if (action === "sync_user") {
      var uid = String(data.uid).trim();
      var name = String(data.name).trim();

      ensureUserConfig(ss, uid, name);

      return jsonResponse({ success: true });
    } else if (action === "sync_attendance") {
      var uid = String(data.uid).trim();
      var name = String(data.name).trim();
      var arrivalStr = String(data.arrival || "").trim();
      var leaveStr = String(data.leave || "").trim();
      var dateStr = String(data.date).trim();

      var attCol = 4;
      var colDH = sheet.getRange(1, attCol, sheet.getMaxRows(), 5).getValues();
      var attLastRow = 1;
      var targetRow = -1;

      for (var i = 1; i < colDH.length; i++) {
        var rowUid = String(colDH[i][0]).trim();
        var rawDate = colDH[i][4];
        if (rowUid !== "" || rawDate !== "") {
          attLastRow = i + 1;
        }
        if (!rowUid || !rawDate) continue;

        var rowDate = (rawDate instanceof Date)
          ? Utilities.formatDate(rawDate, tz, "yyyy-MM-dd")
          : String(rawDate).trim();
        var rowArrival = formatSheetTime(colDH[i][2], tz);
        var rowLeave = formatSheetTime(colDH[i][3], tz);

        if (rowUid === uid && rowDate === dateStr) {
          if (rowArrival === arrivalStr || rowLeave === "") {
            targetRow = i + 1;
            break;
          }
        }
      }

      if (targetRow === -1) {
        targetRow = attLastRow + 1;
      }

      sheet.getRange(targetRow, attCol).setNumberFormat("@").setValue(uid);
      sheet.getRange(targetRow, attCol + 1).setNumberFormat("@").setValue(name);
      sheet.getRange(targetRow, attCol + 2).setNumberFormat("@").setValue(arrivalStr);
      sheet.getRange(targetRow, attCol + 3).setNumberFormat("@").setValue(leaveStr);
      sheet.getRange(targetRow, attCol + 4).setNumberFormat("@").setValue(dateStr);

      return jsonResponse({ success: true });
    } else if (action === "pull_all") {
      var users = readConfigUsers(ss);
      var records = [];

      var cutoff = pullCutoffDate(tz);
      var lastRow = sheet.getLastRow();

      if (lastRow > 1) {
        var att = sheet.getRange(2, 4, lastRow - 1, 5).getValues();
        for (var i = 0; i < att.length; i++) {
          var aUid = String(att[i][0]).trim();
          var aName = String(att[i][1]).trim();
          var aArrival = formatSheetTime(att[i][2], tz);
          var aLeave = formatSheetTime(att[i][3], tz);
          var aDate = toDateStr(att[i][4], tz);

          if (aUid && aDate && aDate >= cutoff) {
            records.push({
              uid: aUid,
              name: aName,
              arrival: aArrival,
              leave: aLeave,
              date: aDate
            });
          }
        }
      }

      return jsonResponse({
        success: true,
        users: users,
        records: records,
        since: cutoff
      });
    } else if (action === "get_monthly_report") {
      var monthPrefix = String(data.month || "").trim();
      if (!/^\d{4}-\d{2}$/.test(monthPrefix)) {
        return jsonResponse({ error: "Invalid month format. Expected YYYY-MM." });
      }

      var result = buildAndSaveMonthlyReport(monthPrefix);

      return jsonResponse({
        success: true,
        month: monthPrefix,
        rows: result.rows,
        sheetUrl: result.sheetUrl
      });
    } else if (action === "bulk_import") {
      var recs = data.records;
      if (!Array.isArray(recs) || recs.length === 0) {
        return jsonResponse({ error: "No records" });
      }
      if (recs.length > MAX_IMPORT_BATCH) {
        return jsonResponse({ error: "Too many records in one batch (max " + MAX_IMPORT_BATCH + ")" });
      }

      var imp = bulkImportAttendance(sheet, recs, tz, data.sort === true);
      return jsonResponse({ success: true, added: imp.added, skipped: imp.skipped });
    }

    return jsonResponse({ error: "Unknown action" });

  } catch (err) {
    return jsonResponse({ error: err.toString() });
  } finally {
    lock.releaseLock();
  }
}

// Imports many attendance rows, skipping duplicates
function bulkImportAttendance(sheet, recs, tz, doSort) {
  var attCol = 4;
  var last = sheet.getLastRow();
  var existing = {};
  var attLastRow = 1;

  if (last > 1) {
    var cur = sheet.getRange(2, attCol, last - 1, 5).getValues();
    for (var i = 0; i < cur.length; i++) {
      var u = String(cur[i][0]).trim();
      var d = toDateStr(cur[i][4], tz);
      if (u !== "" || d !== "") attLastRow = i + 2;
      if (u && d) {
        existing[u + "|" + d + "|" + formatSheetTime(cur[i][2], tz)] = true;
      }
    }
  }

  var out = [];
  var skipped = 0;
  for (var r = 0; r < recs.length; r++) {
    var uid = String(recs[r].uid || "").trim();
    var name = String(recs[r].name || "").trim();
    var arrival = String(recs[r].arrival || "").trim();
    var leave = String(recs[r].leave || "").trim();
    var date = String(recs[r].date || "").trim();

    if (!uid || !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      skipped++;
      continue;
    }

    var key = uid + "|" + date + "|" + arrival;
    if (existing[key]) {
      skipped++;
      continue;
    }
    existing[key] = true;
    out.push([uid, name, arrival, leave, date]);
  }

  var finalLast = attLastRow;
  if (out.length) {
    var rng = sheet.getRange(attLastRow + 1, attCol, out.length, 5);
    rng.setNumberFormat("@");
    rng.setValues(out);
    finalLast = attLastRow + out.length;
  }

  if (doSort && finalLast > 2) {
    sheet.getRange(2, attCol, finalLast - 1, 5).sort({ column: 8, ascending: true });
  }

  return { added: out.length, skipped: skipped };
}

// Returns the oldest date sent to the app
function pullCutoffDate(tz) {
  var now = new Date();
  var d = new Date(now.getFullYear(), now.getMonth() - PULL_MONTHS_BACK, 1);
  return Utilities.formatDate(d, tz, "yyyy-MM-dd");
}

// Converts a cell to a date string
function toDateStr(raw, tz) {
  return (raw instanceof Date)
    ? Utilities.formatDate(raw, tz, "yyyy-MM-dd")
    : String(raw).trim();
}

// Adds or renames a user in Config
function ensureUserConfig(ss, uid, name) {
  var cfgSheet = ss.getSheetByName(CONFIG_SHEET_NAME);
  if (!cfgSheet) {
    cfgSheet = ss.insertSheet(CONFIG_SHEET_NAME);
    cfgSheet.getRange(1, 1, 1, 4)
      .setValues([["UID", "Name", "Shift Hours", "Work Days / Week"]])
      .setFontWeight("bold");
    cfgSheet.setFrozenRows(1);
  }

  var lastRow = cfgSheet.getLastRow();
  if (lastRow > 1) {
    var uids = cfgSheet.getRange(2, 1, lastRow - 1, 1).getValues();
    for (var i = 0; i < uids.length; i++) {
      if (String(uids[i][0]).trim() === uid) {
        cfgSheet.getRange(i + 2, 2).setNumberFormat("@").setValue(name);
        return;
      }
    }
  }

  var newRow = lastRow + 1;
  cfgSheet.getRange(newRow, 1).setNumberFormat("@").setValue(uid);
  cfgSheet.getRange(newRow, 2).setNumberFormat("@").setValue(name);
  cfgSheet.getRange(newRow, 3).setValue(5.0);
  cfgSheet.getRange(newRow, 4).setValue(5);
}

// Reads user schedules from Config
function readConfigMap(ss) {
  var map = {};
  var cfgSheet = ss.getSheetByName(CONFIG_SHEET_NAME);
  if (!cfgSheet || cfgSheet.getLastRow() < 2) return map;

  var rows = cfgSheet.getRange(2, 1, cfgSheet.getLastRow() - 1, 4).getValues();
  for (var i = 0; i < rows.length; i++) {
    var uid = String(rows[i][0]).trim();
    if (!uid) continue;

    var shiftHours = parseFloat(rows[i][2]);
    var workDays = parseInt(rows[i][3], 10);
    if (isNaN(shiftHours) || shiftHours <= 0) shiftHours = 5.0;
    if (isNaN(workDays) || workDays < 1 || workDays > 7) workDays = 5;

    map[uid] = {
      name: String(rows[i][1]).trim(),
      shiftHours: shiftHours,
      workDaysPerWeek: workDays
    };
  }
  return map;
}

// Lists users from Config
function readConfigUsers(ss) {
  var users = [];
  var cfgSheet = ss.getSheetByName(CONFIG_SHEET_NAME);
  if (!cfgSheet || cfgSheet.getLastRow() < 2) return users;

  var rows = cfgSheet.getRange(2, 1, cfgSheet.getLastRow() - 1, 2).getValues();
  for (var i = 0; i < rows.length; i++) {
    var uid = String(rows[i][0]).trim();
    var name = String(rows[i][1]).trim();
    if (uid) users.push({ uid: uid, name: name || uid });
  }
  return users;
}

// Copies old users into Config
function migrateUsersFromMainSheet() {
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  var sheet = ss.getSheets()[0];
  var last = sheet.getLastRow();
  if (last < 2) return;

  var existing = readConfigMap(ss);
  var rows = sheet.getRange(2, 1, last - 1, 2).getValues();
  var added = 0;

  for (var i = 0; i < rows.length; i++) {
    var uid = String(rows[i][0]).trim();
    var name = String(rows[i][1]).trim();
    if (uid && name && !existing[uid]) {
      ensureUserConfig(ss, uid, name);
      existing[uid] = true;
      added++;
    }
  }
  Logger.log("Users copied to Config: " + added);
}

// Builds and saves a monthly report
function buildAndSaveMonthlyReport(monthPrefix) {
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  var sheet = ss.getSheets()[0];
  var tz = Session.getScriptTimeZone();

  var parts = monthPrefix.split("-");
  var year = parseInt(parts[0], 10);
  var monthIndex = parseInt(parts[1], 10) - 1;
  var daysInMonth = new Date(year, monthIndex + 1, 0).getDate();

  var configMap = readConfigMap(ss);
  var userMap = {};
  for (var cUid in configMap) {
    userMap[cUid] = {
      name: configMap[cUid].name || cUid,
      shiftHours: configMap[cUid].shiftHours,
      workDaysPerWeek: configMap[cUid].workDaysPerWeek
    };
  }

  var lastRow = sheet.getLastRow();

  var dailyMinutes = {};
  var allUids = {};

  for (var regUid in userMap) {
    allUids[regUid] = true;
    dailyMinutes[regUid] = {};
  }

  if (lastRow > 1) {
    var attData = sheet.getRange(2, 4, lastRow - 1, 5).getValues();
    for (var i = 0; i < attData.length; i++) {
      var uid = String(attData[i][0]).trim();
      var name = String(attData[i][1]).trim();
      var arrival = formatSheetTime(attData[i][2], tz);
      var leave = formatSheetTime(attData[i][3], tz);
      var dateStr = toDateStr(attData[i][4], tz);

      if (!uid || !dateStr.startsWith(monthPrefix)) continue;

      allUids[uid] = true;
      if (!userMap[uid]) {
        var fallbackCfg = configMap[uid] || { shiftHours: 5.0, workDaysPerWeek: 5 };
        userMap[uid] = {
          name: name || uid,
          shiftHours: fallbackCfg.shiftHours,
          workDaysPerWeek: fallbackCfg.workDaysPerWeek
        };
      }
      if (!dailyMinutes[uid]) dailyMinutes[uid] = {};

      if (arrival && leave) {
        var mins = calculateMinutesBetween(arrival, leave);
        if (mins > 0) {
          dailyMinutes[uid][dateStr] = (dailyMinutes[uid][dateStr] || 0) + mins;
        }
      } else if (arrival && !leave) {
        if (dailyMinutes[uid][dateStr] === undefined) {
          dailyMinutes[uid][dateStr] = 0;
        }
      }
    }
  }

  var reportRowsJson = [];
  var sheetRows = [];

  for (var uidKey in allUids) {
    var cfg = userMap[uidKey];
    var targetShiftHours = cfg.shiftHours;
    var workDaysPerWeek = cfg.workDaysPerWeek;
    var nMax = countExpectedDaysInMonth(year, monthIndex, daysInMonth, workDaysPerWeek);

    var daysObj = dailyMinutes[uidKey] || {};
    var attendedDates = Object.keys(daysObj);
    var daysAttended = attendedDates.length;

    var totalHours = 0;
    var shortestHours = null;
    var longestHours = null;
    var daysBelowTarget = 0;
    var daysAboveOrEqualTarget = 0;

    for (var d = 0; d < attendedDates.length; d++) {
      var minsForDay = daysObj[attendedDates[d]];
      var hrsForDay = minsForDay / 60.0;
      totalHours += hrsForDay;

      if (minsForDay > 0) {
        if (shortestHours === null || hrsForDay < shortestHours) shortestHours = hrsForDay;
        if (longestHours === null || hrsForDay > longestHours) longestHours = hrsForDay;
      }

      if (hrsForDay < targetShiftHours) {
        daysBelowTarget += 1;
      } else {
        daysAboveOrEqualTarget += 1;
      }
    }

    var avgHoursPerDay = daysAttended > 0 ? (totalHours / daysAttended) : 0;
    var attendancePct = nMax > 0 ? ((daysAttended / nMax) * 100) : 0;
    var expectedHours = daysAttended * targetShiftHours;
    var netVarianceHours = totalHours - expectedHours;

    var rowObj = {
      uid: uidKey,
      person: cfg.name,
      shiftHours: Number(targetShiftHours.toFixed(2)),
      workDaysPerWeek: workDaysPerWeek,
      daysAttended: daysAttended,
      maxWorkDays: nMax,
      daysAttendedRatio: daysAttended + "/" + nMax,
      attendanceRatePct: Number(attendancePct.toFixed(1)),
      totalHours: Number(totalHours.toFixed(2)),
      avgHoursPerDay: Number(avgHoursPerDay.toFixed(2)),
      shortestDayHours: shortestHours !== null ? Number(shortestHours.toFixed(2)) : 0,
      longestDayHours: longestHours !== null ? Number(longestHours.toFixed(2)) : 0,
      daysBelowTarget: daysBelowTarget,
      daysAboveTarget: daysAboveOrEqualTarget,
      netVarianceHours: Number(netVarianceHours.toFixed(2))
    };

    reportRowsJson.push(rowObj);

    sheetRows.push([
      rowObj.person,
      rowObj.daysAttended,
      rowObj.maxWorkDays,
      rowObj.totalHours,
      rowObj.avgHoursPerDay,
      rowObj.shortestDayHours,
      rowObj.longestDayHours
    ]);
  }

  reportRowsJson.sort(function(a, b) { return a.person.localeCompare(b.person); });
  sheetRows.sort(function(a, b) { return String(a[0]).localeCompare(String(b[0])); });

  var reportTabName = "Report " + monthPrefix;
  var existingSheet = ss.getSheetByName(reportTabName);
  if (existingSheet) {
    ss.deleteSheet(existingSheet);
  }

  var reportSheet = ss.insertSheet(reportTabName, ss.getNumSheets());

  try {
    formatReportSheet(reportSheet, sheetRows);
  } catch (fmtErr) {
    Logger.log("formatReportSheet failed: " + fmtErr);
  }

  PropertiesService.getScriptProperties()
    .setProperty("built:" + reportTabName, String(Date.now()));

  return {
    rows: reportRowsJson,
    sheetUrl: ss.getUrl() + "#gid=" + reportSheet.getSheetId()
  };
}

var REPORT_HEADERS = [
  "Person", "Days Attended", "Expected Days",
  "Total Hours", "Avg Hours / Day", "Shortest Day (h)", "Longest Day (h)"
];

// Writes and styles the report table
function formatReportSheet(sh, rows) {
  var C = REPORT_HEADERS.length;
  var N = rows.length;
  var HEAD = 1;
  var first = 2;
  var NAVY = "#1E3A5F", LINE = "#CBD5E1", GREY = "#64748B";

  sh.setColumnWidths(1, C, 105);
  sh.setColumnWidth(1, 170);

  sh.getRange(HEAD, 1, 1, C).setValues([REPORT_HEADERS])
    .setBackground(NAVY).setFontColor("#FFFFFF").setFontWeight("bold")
    .setHorizontalAlignment("center").setVerticalAlignment("middle").setWrap(true);
  sh.getRange(HEAD, 1).setHorizontalAlignment("left");
  sh.setRowHeight(HEAD, 42);
  sh.setFrozenRows(1);

  if (N === 0) {
    sh.getRange(2, 1).setValue("No attendance records for this month.").setFontStyle("italic").setFontColor(GREY);
    return;
  }

  var body = sh.getRange(first, 1, N, C);
  body.setNumberFormats(rows.map(function() {
    return ["@", "0", "0", "0.00", "0.00", "0.00", "0.00"];
  }));
  body.setValues(rows);
  body.setHorizontalAlignment("center").setVerticalAlignment("middle");
  sh.getRange(first, 1, N, 1).setHorizontalAlignment("left").setFontWeight("bold");
  sh.getRange(HEAD, 1, N + 1, C).setBorder(true, true, true, true, true, true, LINE, SpreadsheetApp.BorderStyle.SOLID);
}

// Counts expected work days in a month
function countExpectedDaysInMonth(year, monthIndex, daysInMonth, workDaysPerWeek) {
  if (workDaysPerWeek >= 7) return daysInMonth;

  var weekdays = 0;
  for (var day = 1; day <= daysInMonth; day++) {
    var dow = new Date(year, monthIndex, day).getDay();
    if (dow !== 0 && dow !== 6) {
      weekdays++;
    }
  }

  if (workDaysPerWeek === 5) return weekdays;
  if (workDaysPerWeek < 5) {
    return Math.round(weekdays * (workDaysPerWeek / 5.0));
  }
  var weekendDays = daysInMonth - weekdays;
  return weekdays + Math.round(weekendDays * 0.5);
}

// Converts a cell to a time string
function formatSheetTime(val, tz) {
  if (!val) return "";
  if (val instanceof Date) {
    return Utilities.formatDate(val, tz, "hh:mm a");
  }
  return String(val).trim();
}

// Returns the minutes between arrival and leave
function calculateMinutesBetween(arriveStr, leaveStr) {
  var parse12h = function(str) {
    var match = str.match(/(\d+):(\d+)\s*(AM|PM)/i);
    if (!match) return null;
    var h = parseInt(match[1], 10);
    var m = parseInt(match[2], 10);
    var period = match[3].toUpperCase();
    if (period === "PM" && h !== 12) h += 12;
    if (period === "AM" && h === 12) h = 0;
    return h * 60 + m;
  };
  var start = parse12h(arriveStr);
  var end = parse12h(leaveStr);
  if (start === null || end === null) return 0;
  if (end >= start) return end - start;

  var overnight = end - start + 24 * 60;
  return overnight <= MAX_OVERNIGHT_HOURS * 60 ? overnight : 0;
}

// Creates a JSON response
function jsonResponse(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
