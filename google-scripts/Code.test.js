const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

// Creates an in-memory sheet
function fakeSheet(name, rows) {
  const grid = rows.map((r) => r.slice());
  return {
    grid,
    getName: () => name,
    getSheetId: () => 1,
    getMaxRows: () => 50,
    getLastRow: () => grid.length,
    getRange(r, c, nr = 1, nc = 1) {
      const range = {
        getValues: () => Array.from({ length: nr }, (_, i) =>
          Array.from({ length: nc }, (_, j) => grid[r - 1 + i]?.[c - 1 + j] ?? "")),
        setNumberFormat: () => range,
        setValue(v) {
          while (grid.length < r) grid.push([]);
          grid[r - 1][c - 1] = v;
          return range;
        },
      };
      return range;
    },
  };
}

// Loads the scripts with fake services
function load(attendance = []) {
  const main = fakeSheet("Main", [[], ...attendance.map((r) => ["", "", "", ...r])]);
  const config = fakeSheet("Config", [["UID"], ["U1", "Test", 5, 5]]);
  const sheets = [main, config];
  const ss = {
    getSheets: () => sheets,
    getNumSheets: () => sheets.length,
    getSheetByName: (n) => sheets.find((s) => s.getName() === n) || null,
    insertSheet: (n) => { const s = fakeSheet(n, []); sheets.push(s); return s; },
    deleteSheet: (s) => sheets.splice(sheets.indexOf(s), 1),
    getUrl: () => "",
  };
  const triggers = [];
  const ctx = vm.createContext({
    SpreadsheetApp: { getActiveSpreadsheet: () => ss },
    LockService: { getScriptLock: () => ({ tryLock: () => true, releaseLock() {} }) },
    Session: { getScriptTimeZone: () => "UTC" },
    PropertiesService: { getScriptProperties: () => ({ setProperty() {} }) },
    ContentService: { MimeType: {}, createTextOutput: (t) => ({ setMimeType: () => t }) },
    ScriptApp: {
      getProjectTriggers: () => [],
      newTrigger: (handler) => {
        const t = { handler };
        const b = {
          timeBased: () => b,
          onMonthDay: (d) => { t.monthDay = d; return b; },
          everyDays: () => b,
          atHour: (h) => { t.hour = h; return b; },
          create: () => triggers.push(t),
        };
        return b;
      },
    },
    Logger: { log() {} },
  });
  for (const file of ["Code.gs", "missing_leave_check.gs", "report_maintenance.gs"]) {
    vm.runInContext(fs.readFileSync(path.join(__dirname, file), "utf8"), ctx);
  }
  return {
    triggers: () => { ctx.setupReportTriggers(); ctx.setupMissingLeaveTrigger(); return triggers; },
    minutes: ctx.calculateMinutesBetween,
    attendance: () => main.grid.slice(1).map((r) => r.slice(3)),
    post: (body) => JSON.parse(ctx.doPost({ postData: { contents: JSON.stringify(body) } })),
  };
}

test("4:00 PM to 12:30 AM is one row on the arrival day and 8.5 hours in the report", () => {
  const app = load();
  const scan = { action: "sync_attendance", uid: "U1", name: "Test", date: "2026-12-21", arrival: "04:00 PM" };
  app.post({ ...scan, leave: "" });
  app.post({ ...scan, leave: "12:30 AM" });
  assert.deepEqual(app.attendance(), [["U1", "Test", "04:00 PM", "12:30 AM", "2026-12-21"]]);

  const [row] = app.post({ action: "get_monthly_report", month: "2026-12" }).rows;
  assert.equal(row.totalHours, 8.5);
  assert.equal(row.daysAttended, 1);
});

test("a shift on the last day of the month counts in that month", () => {
  const app = load([["U1", "Test", "04:00 PM", "12:30 AM", "2026-11-30"]]);
  assert.equal(app.post({ action: "get_monthly_report", month: "2026-11" }).rows[0].totalHours, 8.5);
  assert.equal(app.post({ action: "get_monthly_report", month: "2026-12" }).rows[0].totalHours, 0);
});

test("same-day shifts are unchanged", () => {
  const { minutes } = load();
  assert.equal(minutes("10:00 AM", "04:00 PM"), 360);
  assert.equal(minutes("12:00 PM", "9:30PM"), 570);
  assert.equal(minutes("12:30 AM", "09:30 PM"), 1260);
});

test("overnight shifts are counted up to 16 hours", () => {
  const { minutes } = load();
  assert.equal(minutes("11:59 PM", "12:00 AM"), 1);
  assert.equal(minutes("12:00 PM", "04:00 AM"), 960);
  assert.equal(minutes("12:00 PM", "04:01 AM"), 0);
});

test("same time, missing and unreadable times count as 0", () => {
  const { minutes } = load();
  assert.equal(minutes("04:00 PM", "04:00 PM"), 0);
  assert.equal(minutes("04:00 PM", ""), 0);
  assert.equal(minutes("10:00AM", "4:30MP"), 0);
});

test("AM/PM typos from the imported sheet do not become long shifts", () => {
  const { minutes } = load();
  assert.equal(minutes("12:00 PM", "4:30AM"), 0);
  assert.equal(minutes("10:00PM", "3:15PM"), 0);
  assert.equal(minutes("11:30PM", "5:00PM"), 0);
});

test("the monthly report runs on the 1st, after the 4-5 AM missing-leave fill", () => {
  const triggers = load().triggers();
  const monthly = triggers.find((t) => t.handler === "scheduledMonthlyMaintenance");
  const fill = triggers.find((t) => t.handler === "autoRegisterMissingLeaves");
  assert.equal(monthly.monthDay, 1);
  assert.ok(monthly.hour > fill.hour, `report at ${monthly.hour}, fill at ${fill.hour}`);
});
