const REPORT_DAY_OF_MONTH = 1;
const REPORT_HOUR = 5;

const CLEANUP_DAY_OF_MONTH = 1;
const CLEANUP_HOUR = 6;

const REPORT_RETENTION_MONTHS = 12;

const REPORT_GRACE_HOURS = 24;

// Installs the monthly report triggers
function setupReportTriggers() {
  var handlers = ["scheduledMonthlyMaintenance", "scheduledReportCleanup"];
  ScriptApp.getProjectTriggers().forEach(function(t) {
    if (handlers.indexOf(t.getHandlerFunction()) !== -1) ScriptApp.deleteTrigger(t);
  });

  ScriptApp.newTrigger("scheduledMonthlyMaintenance")
    .timeBased().onMonthDay(REPORT_DAY_OF_MONTH).atHour(REPORT_HOUR).create();

  ScriptApp.newTrigger("scheduledReportCleanup")
    .timeBased().onMonthDay(CLEANUP_DAY_OF_MONTH).atHour(CLEANUP_HOUR).create();
}

// Builds last month's report
function scheduledMonthlyMaintenance() {
  var tz = Session.getScriptTimeZone();
  var now = new Date();
  var prevMonthDate = new Date(now.getFullYear(), now.getMonth() - 1, 1);
  var prevMonthPrefix = Utilities.formatDate(prevMonthDate, tz, "yyyy-MM");

  buildAndSaveMonthlyReport(prevMonthPrefix);
}

// Runs the report cleanup
function scheduledReportCleanup() {
  deleteOldReports(REPORT_RETENTION_MONTHS);
}

// Deletes expired report tabs
function deleteOldReports(retentionMonths) {
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  var props = PropertiesService.getScriptProperties();
  var sheets = ss.getSheets();
  var now = new Date();
  var cutoffYear = now.getFullYear();
  var cutoffMonth = (now.getMonth() + 1) - retentionMonths;
  var graceMs = REPORT_GRACE_HOURS * 3600 * 1000;

  while (cutoffMonth <= 0) {
    cutoffMonth += 12;
    cutoffYear -= 1;
  }
  var cutoffStr = cutoffYear + "-" + (cutoffMonth < 10 ? "0" + cutoffMonth : cutoffMonth);

  for (var i = 0; i < sheets.length; i++) {
    var name = sheets[i].getName();
    var match = name.match(/^Report (\d{4}-\d{2})$/);
    if (match) {
      var sheetMonth = match[1];
      if (sheetMonth < cutoffStr) {
        var builtAt = parseInt(props.getProperty("built:" + name), 10);
        if (!isNaN(builtAt) && (Date.now() - builtAt) < graceMs) continue;

        ss.deleteSheet(sheets[i]);
        props.deleteProperty("built:" + name);
      }
    }
  }
}
