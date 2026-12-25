# CLAUDE.md

## Project
Ring Connect: a standalone Android app that syncs the Brookstone Smart Ring Health Tracker (stock app "Health Ring", package `com.yucheng.healthring`).
Goal: sync stored steps, heart rate, SpO2, HRV and sleep to the phone locally (no cloud, no account, no subscription), show them, and export to Health Connect and CSV. Similar in function to Ringlo, but an original app: do not copy Ringlo's name, design or code.

The earlier plan to add the ring to Gadgetbridge is no longer being followed. `docs/PLAN.md`, `docs/driver-anatomy.md` and `docs/build-notes.md` are kept for reference only.

## Current state
- Ring BLE name: `BROOKSTONE ####` (four-digit suffix; actual value kept out of this public repo).
- Version 0.1.0 is built and passes its tests against a simulated ring. It has NOT been tried on a real ring or phone.
- The ring is probably YCBT. UNCONFIRMED until a real connection or capture shows it.
- `docs/protocol.md` lists every protocol fact, its source and its status. Record byte layouts are from recall and are the first thing to check.

## Rules
- Do not copy code from Ringlo, the vendor SDK or incompatibly licensed projects. Reference implementations may be read for protocol facts only; document the source of each fact.
- Treat all captures and logs, including the app's diagnostic log, as private health data. Never commit raw btsnoop/GATT dumps or logs with identifiers (MAC address, serials) to the repo. Redact before sharing.
- Only write these to the real ring: commands observed in captures from the stock app, and the read and measure commands already listed in `docs/protocol.md` (device info `0200`, history `0502` `0504` `0506` `0509`, block-end reply `0580`, measure `032F`). Ask before adding any other command.
- Never write to unknown BLE characteristics. No delete, reset, settings or firmware/OTA commands.
- Write to the ring only after the user taps Sync or Measure. Connecting must stay read-only.
- Label every protocol claim as CONFIRMED (seen in a capture or in a diagnostic log from the real ring) or HYPOTHESIS.
- Keep the app without the INTERNET permission.

## Code
- Kotlin, Jetpack Compose, SQLite, Health Connect client. Package `com.ringconnect.app` under `app/src/main/java`.
- `protocol/` frames, records and commands; `ble/` ring connection; `data/` storage, summaries and diagnostic log; `health/` Health Connect export; `ui/` screens.
- Build: `gradle :app:assembleDebug`. Test: `gradle :app:testDebugUnitTest` (also draws the screens into `app/build/screens`). Versions are in `README.md`.

## Inputs I will provide (put in `./captures/`, gitignored)
- The app's diagnostic log from a real sync.
- If needed, `gatt_dump.txt` (nRF Connect service/characteristic list) or `btsnoop_hci.log` (HCI snoop capture of a full sync from the stock app or Ringlo). See `docs/capture-guide.md`.

## Next steps
1. First sync with the real ring. Confirm or reject the YCBT hypothesis.
2. Fix record layouts from the diagnostic log and update `docs/protocol.md`.
3. Compare values with the stock app, then verify the Health Connect export end to end.

## Validation
- Compare every parsed value against the stock app or Ringlo for the same time range (units, off-by-one-hour timezone bugs, duplicates, missing records).
- Add unit tests for the frame parser using redacted sample frames.
- Build and test on a real Android device with the real ring.
