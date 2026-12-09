# Workshop Attendance

Android app that logs staff arrival and departure by scanning NFC tags. Scans are stored locally in SQLite and synced to a Google Sheet through a Google Apps Script web app.

## Features

- NFC tag scan to register a new person or log arrival/departure
- 30-minute cooldown between scans per person
- Works offline: scans are saved locally and retried automatically
- Auto-sync with the sheet every 10 seconds, plus pull-to-refresh
- Daily log view with a date picker
- Monthly report generated in the sheet and previewed in the app

## Requirements

- Android device with NFC
- Android Studio
- A Google Sheet with an Apps Script web app attached (see below)

## Setup

1. Clone the repo and open it in Android Studio.
2. Add your deployed Apps Script URL to `local.properties` (this file is gitignored):
   ```
   SERVER_URL=https://script.google.com/macros/s/XXXX/exec
   ```
3. Sync Gradle, then run on a device with NFC enabled.

Without `SERVER_URL` the app still builds, but syncing will fail.

## Backend

The app sends JSON `POST` requests to the Apps Script web app. Deploy it as a web app with access set to "Anyone", and use the `/exec` URL.

| action | purpose |
| --- | --- |
| `sync_user` | register or update a tag's name |
| `sync_attendance` | push an arrival/leave record |
| `pull_all` | fetch all users and records |
| `get_monthly_report` | build and return the report for a month (`yyyy-MM`) |

Shift hours and work days are configured in the sheet's `Config` tab, not in the app.

The app sends no authentication, so anyone with the script URL can read and write the sheet. Keep the URL private.

## Project layout

- `MainActivity.kt`: UI, NFC handling, sync, local SQLite helper, pull-to-refresh view