const MISSING_LEAVE_HOUR = 4;

// Adds the auto leave column to Config
function ensureAutoLeaveConfigColumn(ss) {
  var cfgSheet = ss.getSheetByName(CONFIG_SHEET_NAME);
  if (!cfgSheet) {
    cfgSheet = ss.insertSheet(CONFIG_SHEET_NAME);
    cfgSheet.getRange(1, 1, 1, 5)
      .setValues([["UID", "Name", "Shift Hours", "Work Days / Week", "Auto Leave Hours"]])
      .setFontWeight("bold");
    cfgSheet.setFrozenRows(1);
    return;
  }

  if (cfgSheet.getLastColumn() < 5 || String(cfgSheet.getRange(1, 5).getValue()).trim() === "") {
    cfgSheet.getRange(1, 5).setValue("Auto Leave Hours").setFontWeight("bold");
  }

  var lastRow = cfgSheet.getLastRow();
  if (lastRow > 1) {
    var autoLeaveVals = cfgSheet.getRange(2, 5, lastRow - 1, 1).getValues();
    for (var i = 0; i < autoLeaveVals.length; i++) {
      var uidVal = String(cfgSheet.getRange(i + 2, 1).getValue()).trim();
      if (uidVal !== "" && (autoLeaveVals[i][0] === "" || autoLeaveVals[i][0] === null)) {
        cfgSheet.getRange(i + 2, 5).setValue(3.0);
      }
    }
  }
}

// Reads auto leave hours from Config
function readAutoLeaveMap(ss) {
  var map = {};
  var cfgSheet = ss.getSheetByName(CONFIG_SHEET_NAME);
  if (!cfgSheet || cfgSheet.getLastRow() < 2) return map;

  var numCols = Math.max(cfgSheet.getLastColumn(), 5);
  var rows = cfgSheet.getRange(2, 1, cfgSheet.getLastRow() - 1, numCols).getValues();
  for (var i = 0; i < rows.length; i++) {
    var uid = String(rows[i][0]).trim();
    if (!uid) continue;

    var hours = parseFloat(rows[i][4]);
    map[uid] = (!isNaN(hours) && hours > 0) ? hours : 3.0;
  }
  return map;
}

// Fills in yesterday's missing leaves
function autoRegisterMissingLeaves() {
  var lock = LockService.getScriptLock();
  lock.tryLock(10000);

  try {
    var ss = SpreadsheetApp.getActiveSpreadsheet();
    var sheet = ss.getSheets()[0];
    var tz = Session.getScriptTimeZone();
    var now = new Date();
    var yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1, 12);
    var targetDateStr = Utilities.formatDate(yesterday, tz, "yyyy-MM-dd");

    ensureAutoLeaveConfigColumn(ss);

    var lastRow = sheet.getLastRow();
    if (lastRow < 2) return;

    var autoLeaveMap = readAutoLeaveMap(ss);
    var attCol = 4;
    var attData = sheet.getRange(2, attCol, lastRow - 1, 5).getValues();

    for (var i = 0; i < attData.length; i++) {
      var uid = String(attData[i][0]).trim();
      var arrivalStr = formatSheetTime(attData[i][2], tz);
      var leaveStr = formatSheetTime(attData[i][3], tz);
      var rawDate = attData[i][4];
      var dateStr = (rawDate instanceof Date)
        ? Utilities.formatDate(rawDate, tz, "yyyy-MM-dd")
        : String(rawDate).trim();

      if (!uid || dateStr !== targetDateStr) continue;
      if (!arrivalStr || leaveStr !== "") continue;

      var hoursToAdd = autoLeaveMap[uid] || 3.0;
      var computedLeave = addHoursToTime12h(arrivalStr, hoursToAdd, tz);

      if (computedLeave) {
        sheet.getRange(i + 2, attCol + 3).setNumberFormat("@").setValue(computedLeave);
      }
    }
  } finally {
    lock.releaseLock();
  }
}

// Installs the daily missing leave trigger
function setupMissingLeaveTrigger() {
  ScriptApp.getProjectTriggers().forEach(function(t) {
    if (t.getHandlerFunction() === "autoRegisterMissingLeaves") ScriptApp.deleteTrigger(t);
  });

  ScriptApp.newTrigger("autoRegisterMissingLeaves")
    .timeBased().everyDays(1).atHour(MISSING_LEAVE_HOUR).create();
}

// Adds hours to a time
function addHoursToTime12h(timeStr, hoursToAdd, tz) {
  var match = timeStr.match(/(\d+):(\d+)\s*(AM|PM)/i);
  if (!match) return "";

  var h = parseInt(match[1], 10);
  var m = parseInt(match[2], 10);
  var period = match[3].toUpperCase();

  if (period === "PM" && h !== 12) h += 12;
  if (period === "AM" && h === 12) h = 0;

  var baseDate = new Date(2000, 0, 1, h, m, 0);
  var updatedDate = new Date(baseDate.getTime() + Math.round(hoursToAdd * 60) * 60000);
  return Utilities.formatDate(updatedDate, tz, "hh:mm a");
}
