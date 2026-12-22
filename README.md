# Workshop Attendance

Android app that logs staff arrival and departure by scanning NFC tags. Scans are stored locally in SQLite and synced to a Google Sheet through a Google Apps Script web app.

## Features

- NFC tag scan to register a new person or log arrival/departure
- 30-minute cooldown between scans per person
- Shifts that end after midnight (before 4 AM) are closed on the day they started
- Works offline: scans are saved locally and retried automatically
- Auto-sync with the sheet every 10 seconds, plus pull-to-refresh
- Daily log view with a date picker
- Monthly report generated in the sheet and previewed in the app

## Requirements

- Android 7.0+ device with NFC
- Android Studio
- A Google Sheet

## Setup

### Google Sheet

1. In the sheet, open **Extensions → Apps Script** and add the three `.gs` files from [`google-scripts`](google-scripts).
2. Set the script's time zone in **Project Settings**.
3. Run `setupMissingLeaveTrigger` and `setupReportTriggers` once from the editor. Run them again after changing an hour or day at the top of those files.
4. Deploy as a web app with access set to "Anyone" and copy the `/exec` URL.

The first sheet holds attendance in columns `D:H` (UID, name, arrival, leave, date) with a header in row 1. The `Config` tab is created automatically and holds each person's shift hours, work days per week and auto leave hours.

### Android app

1. Clone the repo and open it in Android Studio.
2. Add these to `local.properties` (this file is gitignored):
   ```
   SERVER_URL=https://script.google.com/macros/s/XXXX/exec
   NFC_HOST=example.com
   ```
   `NFC_HOST` is optional. Set it if your tags contain an `https` link, so tapping one opens the app.
3. Sync Gradle, then run on a device with NFC enabled.

Without `SERVER_URL` the app still builds, but syncing will fail.

## API

The app sends JSON `POST` requests to the web app.

| action | purpose |
| --- | --- |
| `sync_user` | register or update a tag's name |
| `sync_attendance` | push an arrival/leave record |
| `pull_all` | fetch users and recent records |
| `get_monthly_report` | build and return the report for a month (`yyyy-MM`) |
| `bulk_import` | import up to 1000 old records at once |

Requests are not authenticated, so anyone with the script URL can read and write the sheet. Keep the URL private.

## Scheduled jobs

| job | when |
| --- | --- |
| Fill in yesterday's missing leaves | daily, 4 AM |
| Build last month's report | 1st of the month, 5 AM |
| Delete reports older than 12 months | 1st of the month, 6 AM |

## Project layout

- `MainActivity.kt`: UI, NFC handling and sync
- `AttendanceDbHelper.kt`: local SQLite storage
- `SheetApi.kt`: requests to the web app
- `ShiftTime.kt`: date, time and overnight shift rules
- `PullRefreshScrollView.kt`: pull-to-refresh list
- `google-scripts/`: Apps Script backend

## Tests

```
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
node --test google-scripts/Code.test.js
```

Run the connected tests on an emulator, because they uninstall the app afterwards.

## License

[MIT](LICENSE)
