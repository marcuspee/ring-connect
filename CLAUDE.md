# CLAUDE.md

## Project
Ring Connect: a standalone Android app for Brookstone rings, built for and tested on the Brookstone Smart Ring Health Tracker. Other rings are out of scope.
Goal: sync stored steps, heart rate, SpO2, breathing rate, estimated blood pressure, HRV and sleep to the phone locally (no cloud, no account, no subscription), show them, and export to Health Connect and CSV. It is an original app: do not copy another app's name, design or code.

The earlier plan to add the ring to Gadgetbridge is no longer being followed. `docs/PLAN.md`, `docs/driver-anatomy.md` and `docs/build-notes.md` are kept for reference only.

## Status
0.6.0 is the first public release. 0.6.1 adds the fixes from a security audit of 0.6.0, and names only Brookstone rings. The user reported (2026-12-25) that the app works great with their real ring on a Samsung Fold 5, and is still testing sleep. The work now is mostly UI and default settings, not new ring features.

- Ring BLE name: `BROOKSTONE ####` (four-digit suffix; actual value kept out of this public repo).
- The ring uses the YCBT protocol, CONFIRMED on the real ring. `docs/protocol.md` lists every protocol fact, its source and its status.
- Not specifically confirmed yet: the sleep record layout against a real night, and HRV values, which look doubtful. Blood pressure is only the ring's estimate.
- The repo stays public for now.

## Achievements
- Syncs steps, distance, active calories, heart rate, SpO2, breathing rate, estimated blood pressure, HRV and sleep, by hand and hourly in the background.
- Day view, 7 and 30 day trends, live heart rate and SpO2.
- Sends all of the data shown in the app to Health Connect, with a switch for each kind. CSV export.
- Checks and sets the ring's clock. The format was CONFIRMED by a clock test on the real ring.
- Ring picture in a chosen color, own tab icons, light and dark themes.
- Diagnostic log that can be shared with the health readings hidden.
- First public release, signed with a permanent key. Security audit done, and its fixes made in 0.6.1.

## Goals
1. Refine the UI: clear, uncluttered screens, with less-used settings nested behind a tile.
2. Good defaults, so the app works without visiting settings.
3. Keep syncing reliable and private while doing so.
4. Confirm sleep with real nights.

## Defaults
| Setting | Default |
|---|---|
| Background sync | On. Starts after the first sync by hand |
| Health Connect | Off until the user allows it, then every kind of data on |
| Ring color | Silver |
| Trends | 7 days |
| Theme | Follows the phone |

## UI
- Get approval before finishing UI changes: show the user screenshots first, and only build and send the APK after they approve.
- Extra options open in a pop-up tile, never a dropdown: the user finds expanding tiles cluttered.
- Ring tab: tapping the top tile opens the Ring settings pop-up (color, clock, background sync, remove). Health Connect has a Review data sent pop-up that must always stay reachable.
- Light: white tiles on a blue-gray background. Dark: near black with a deep purple tint and cyan accents. The bottom bar has its own tint so it stands apart from the tiles.
- Colors are in `ui/App.kt`, and chart colors in `ui/Charts.kt`. Check every UI change in the pictures the tests draw, in light and dark.
- App icon: a white ring, the Ring tab shape, on a cyan to purple gradient (`ic_launcher_ring.xml`, `ic_launcher_background.xml`). The user chose it.
- The ring photos are in `app/src/main/res/drawable-nodpi/`. They are product photos supplied by the user, not original artwork.
- New data shown in the app should also be added to `HealthPoint` in `health/HealthConnect.kt` and to the manifest, if Health Connect has a type for it.

## Rules
- Do not name the ring's original app or other ring apps in this app, its README or this file. Say "the original app" where it matters.
- Do not copy code from other ring apps, the vendor SDK or incompatibly licensed projects. Reference implementations may be read for protocol facts only; document the source of each fact.
- Treat all captures and logs, including the app's diagnostic log, as private health data. Never commit raw btsnoop/GATT dumps or logs with identifiers (MAC address, serials) to the repo. Redact before sharing.
- The app sends people to GitHub issues, which are public. Keep "Share log without readings" free of health readings and identifiers.
- Only write these to the real ring: commands observed in captures from the original app, and the read and measure commands already listed in `docs/protocol.md` (device info `0200`, history `0502` `0504` `0506` `0509`, block-end reply `0580`, measure `032F`). Ask before adding any other command.
- Never write to unknown BLE characteristics. No delete, reset, settings or firmware/OTA commands, except setting the clock as below.
- Set clock (`0100`) may be sent only when the user taps Set ring clock, only with this phone's local time, and only in the confirmed format in `docs/protocol.md`. Never send it from Sync, Measure or background sync.
- Write to the ring only after the user taps Sync, Measure or Set ring clock, or during hourly background sync. Connecting must stay read-only.
- Background sync may only send the device info, history and block-end commands above, never measure. It starts only after the user has synced the ring by hand once, and the user can turn it off.
- Label every protocol claim as CONFIRMED (seen in a capture or in a diagnostic log from the real ring) or HYPOTHESIS.
- Keep the app without the INTERNET permission.
- Never put a device's name or address in the diagnostic log. If an error names a device, give `RingException` a `logged` text without it.
- Anything new that stores readings must also be removed by `RingRepository.deleteData()`. Share files only through `fileToShare()`.
- Keep app data out of backups and phone-to-phone transfers (`data_extraction_rules.xml`).

## Code
- Kotlin, Jetpack Compose, SQLite, Health Connect client. Package `com.ringconnect.app` under `app/src/main/java`.
- `protocol/` frames, records and commands; `ble/` ring connection; `data/` storage, summaries and diagnostic log; `health/` Health Connect export; `ui/` screens. `RingRepository` does the syncing; `SyncJob` runs it hourly.
- Build: `gradle :app:assembleDebug`. Test: `gradle :app:testDebugUnitTest` (also draws the screens into `app/build/screens`). Versions are in `README.md`.

## Releases
- Releases are built with `gradle :app:assembleRelease` and signed with the permanent key. The user keeps the key. To build a release, ask them for the `signing` folder (`ring-connect-release.p12` and `signing.properties`) and put it in the repo root, where it is gitignored.
- Never commit, print or upload the key or its password. Never replace the key: updates signed with another one won't install.
- Before sending an APK, check that its certificate SHA-256 is `27811135c794d656753a89a0085a632146c5e82178152c807fe85a4eaac16d08`.
- 0.6.0 was also signed with a key handover (APK Signature Scheme v3 lineage), so it installs over the user's earlier debug builds. Later releases don't need that.
- After changing a library or plugin version, update `gradle/verification-metadata.xml` (command in `README.md`). The macOS and Windows `aapt2` jars, and some parent files Gradle misses, have to be added by hand. Prove it with a build from an empty cache (`gradle -g <new folder>`).
- Raise `versionCode` and `versionName` for every release after 0.6.0.
- Claude can't create GitHub releases from a cloud session. Give the user the APK, the notes and a pre-filled release link.

## Inputs I will provide (put in `./captures/`, gitignored)
- The app's diagnostic log from a real sync.
- If needed, `gatt_dump.txt` (nRF Connect service/characteristic list) or `btsnoop_hci.log` (HCI snoop capture of a full sync from the original app). See `docs/capture-guide.md`.

## Still to check
1. Sleep stages for a real night against the original app.
2. HRV against the original app.
3. The values shown in Health Connect, including distance, active calories, resting heart rate and HRV, which 0.6.0 added.

## Validation
- Compare every parsed value against the original app for the same time range (units, off-by-one-hour timezone bugs, duplicates, missing records).
- Add unit tests for the frame parser using redacted sample frames.
- Build and test on a real Android device with the real ring.
