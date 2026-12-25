# CLAUDE.md

## Project
Ring Connect: a standalone Android app that syncs the Brookstone Smart Ring Health Tracker (stock app "Health Ring", package `com.yucheng.healthring`).
Goal: sync stored steps, heart rate, SpO2, breathing rate, estimated blood pressure, HRV and sleep to the phone locally (no cloud, no account, no subscription), show them, and export to Health Connect and CSV. Similar in function to Ringlo, but an original app: do not copy Ringlo's name, design or code.

The earlier plan to add the ring to Gadgetbridge is no longer being followed. `docs/PLAN.md`, `docs/driver-anatomy.md` and `docs/build-notes.md` are kept for reference only.

## Current state
- Ring BLE name: `BROOKSTONE ####` (four-digit suffix; actual value kept out of this public repo).
- The ring uses the YCBT protocol. CONFIRMED by a diagnostic log from the real ring (version 0.1.0, 2026-12-25).
- Steps, heart rate and SpO2 synced from the real ring, and Health Connect accepted the export. Not yet compared with the stock app.
- Sleep is untested on the real ring (it had none stored). HRV values look doubtful.
- Version 0.2.0 adds hourly background sync and a ring clock check. Tested against a simulated ring only.
- Version 0.3.0 adds breathing rate and the ring's blood pressure estimate, in the app and Health Connect.
- Version 0.4.0 adds a clock test, which tries two possible formats for setting the ring's clock. On the real ring, option A (seconds) set a wildly wrong time, and opening the Health Ring app fixed it. Option B (date and time fields) is not yet tested. There is no normal way to set the clock until a format is confirmed.
- `docs/protocol.md` lists every protocol fact, its source and its status.

## Rules
- Do not copy code from Ringlo, the vendor SDK or incompatibly licensed projects. Reference implementations may be read for protocol facts only; document the source of each fact.
- Treat all captures and logs, including the app's diagnostic log, as private health data. Never commit raw btsnoop/GATT dumps or logs with identifiers (MAC address, serials) to the repo. Redact before sharing.
- Only write these to the real ring: commands observed in captures from the stock app, and the read and measure commands already listed in `docs/protocol.md` (device info `0200`, history `0502` `0504` `0506` `0509`, block-end reply `0580`, measure `032F`). Ask before adding any other command.
- Never write to unknown BLE characteristics. No delete, reset, settings or firmware/OTA commands, except the clock test below.
- Clock test: set clock (`0100`) may be sent only by the clock test, which the user starts by hand and confirms, and only in the two formats listed in `docs/protocol.md`. It must sync first, set the clock back afterwards, and keep the test's readings out of the app and Health Connect. Never send it from Sync, Measure or background sync.
- Write to the ring only after the user taps Sync or Measure, or starts or finishes the clock test, or during hourly background sync. Connecting must stay read-only.
- Background sync may only send the device info, history and block-end commands above, never measure. It starts only after the user has synced the ring by hand once, and the user can turn it off.
- Label every protocol claim as CONFIRMED (seen in a capture or in a diagnostic log from the real ring) or HYPOTHESIS.
- Keep the app without the INTERNET permission.

## Code
- Kotlin, Jetpack Compose, SQLite, Health Connect client. Package `com.ringconnect.app` under `app/src/main/java`.
- `protocol/` frames, records and commands; `ble/` ring connection; `data/` storage, summaries and diagnostic log; `health/` Health Connect export; `ui/` screens. `RingRepository` does the syncing; `SyncJob` runs it hourly.
- Build: `gradle :app:assembleDebug`. Test: `gradle :app:testDebugUnitTest` (also draws the screens into `app/build/screens`). Versions are in `README.md`.

## Inputs I will provide (put in `./captures/`, gitignored)
- The app's diagnostic log from a real sync.
- If needed, `gatt_dump.txt` (nRF Connect service/characteristic list) or `btsnoop_hci.log` (HCI snoop capture of a full sync from the stock app or Ringlo). See `docs/capture-guide.md`.

## Next steps
1. Run option B of the clock test on the real ring and record the result in `docs/protocol.md`.
2. Check hourly background sync on the real phone.
3. Sync a night of sleep and check the sleep record layout.
4. Compare steps, heart rate, SpO2, HRV and sleep with the stock app, then check the values shown in Health Connect.

## Validation
- Compare every parsed value against the stock app or Ringlo for the same time range (units, off-by-one-hour timezone bugs, duplicates, missing records).
- Add unit tests for the frame parser using redacted sample frames.
- Build and test on a real Android device with the real ring.
