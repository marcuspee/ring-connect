# CLAUDE.md

## Project
Add Gadgetbridge support for the Brookstone Smart Ring Health Tracker (stock app "Health Ring", package `com.yucheng.healthring`).
Goal: sync stored steps, heart rate, SpO2 and sleep into Gadgetbridge locally (no cloud, no subscription), then export to Health Connect via Gadgetbridge's existing exporter.

## Current state
- Ring BLE name: `BROOKSTONE ####` (four-digit suffix; actual value kept out of this public repo).
- Gadgetbridge connects but battery shows "?" and refresh says "this device does not support sync". Only a generic BLE/heart-rate handler is in effect.
- Ringlo (paid app) reads the ring. Ringlo lists YCBT-protocol rings (SmartHealth, YCBT Life) as supported, so this ring is probably YCBT. UNCONFIRMED until the GATT dump and capture are analysed.
- Gadgetbridge has no YCBT driver. Its ring support covers Yawell/Colmi (QRing), Amazfit and Ultrahuman.

## Rules
- Gadgetbridge is AGPLv3. Do not copy code from incompatibly licensed projects. Reference implementations may be read for protocol facts only; document the source of each fact.
- Treat all captures and logs as private health data. Never commit raw btsnoop/GATT dumps or logs with identifiers (MAC address, serials) to the repo. Redact before sharing.
- Never write to unknown BLE characteristics on the real ring except commands observed in captures from the stock app. No firmware/OTA operations.
- Label every protocol claim as CONFIRMED (seen in capture) or HYPOTHESIS.
- Follow the existing Gadgetbridge code style; use an existing ring implementation (Colmi/Yawell) as the structural template.

## Repo and docs
- Source: Codeberg `Freeyourgadget/Gadgetbridge` (GitHub is an archived mirror).
- New gadget tutorial: https://gadgetbridge.org/internals/development/new-gadget/
- Inspect Bluetooth packets: https://gadgetbridge.org/internals/development/bluetooth/
- Obtaining logs: https://gadgetbridge.org/internals/topics/logs/
- Generic gadget support: https://gadgetbridge.org/gadgets/generic-support/
- Health Connect export: https://gadgetbridge.org/basics/integrations/health-connect/

## Inputs I will provide (put in `./captures/`, gitignored)
- `gatt_dump.txt`: nRF Connect service/characteristic UUID list (read-only scan).
- `gadgetbridge.log`: log with developer logging enabled during connect and a failed refresh.
- `btsnoop_hci.log`: Android HCI snoop capture of a full sync from the stock app or Ringlo.

## Milestones
1. Analyse GATT dump and logs. Identify command-write and notify characteristics. Confirm or reject the YCBT hypothesis. Write `docs/protocol.md`.
2. Coordinator: name-pattern match for `BROOKSTONE ####`, device type, icon, capabilities.
3. Device support class: connect, init, time sync, battery, firmware/device info.
4. Live heart rate (and SpO2 if exposed).
5. Historical steps and heart rate download, parsed into Gadgetbridge samples with correct timestamps and timezone.
6. SpO2 history, then sleep (verify stage codes against the stock app).
7. Verify Health Connect export end to end.
8. Write the Codeberg issue and PR (device name, app package, GATT dump summary, logs summary, test results).

## Validation
- Compare every parsed value against the stock app or Ringlo for the same time range (units, off-by-one-hour timezone bugs, duplicates, missing records).
- Add unit tests for the frame parser using redacted sample frames.
- Build and test on a real Android device with the real ring.

## First task
Read the new-gadget tutorial and the Colmi/Yawell implementation, summarise the files and classes a new ring driver needs, then wait for my captures before writing protocol code.
