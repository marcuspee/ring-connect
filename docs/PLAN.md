# Plan: Brookstone Smart Ring support in Gadgetbridge

> **No longer being followed.** The project is now a standalone app: see the [README](../README.md).

**Goal:** steps, heart rate, SpO2 and sleep sync from the ring into Gadgetbridge with no cloud, reach
Health Connect through the existing exporter, and get merged upstream.

**Status:** planning done; blocked on captures. No protocol code exists yet, by design.

Companion documents: [capture guide](capture-guide.md), [driver anatomy](driver-anatomy.md).

## What we know

| Claim | Label | Source |
|---|---|---|
| Gadgetbridge 2026.11.1 has no YCBT, Yucheng or Brookstone code | CONFIRMED | Search of the release source |
| Its generic heart-rate handler does not offer data fetching | CONFIRMED | Same source; matches the "does not support sync" message |
| The ring exposes the standard Heart Rate service | HYPOTHESIS | That handler only claims devices advertising it. Check in GATT dump |
| The ring speaks YCBT | HYPOTHESIS | The manufacturer's name in the original app's package name; another app's list of supported rings |
| YCBT uses service `be940000-…`, commands and replies on `be940001-…`, data stream on `be940003-…` | HYPOTHESIS | Web search summaries of public projects; not checked on this ring |
| Frames use CRC-16/CCITT-FALSE, and the length field covers header and CRC | HYPOTHESIS | Same |

Nothing becomes CONFIRMED until it is seen in our own capture.

## Ground rules

**Clean room.** Gadgetbridge's `CONTRIBUTING.md` requires clean-room work "based solely on public
information or personal observations", and rejects contributions derived from "leaked, proprietary,
decompiled, or confidential sources". This is stricter than our own rule of reading other projects
for facts. So:

- The protocol is derived from **our own captures**. `docs/protocol.md` cites a capture for each fact.
- Do not decompile the stock app or other ring apps, and do not read YCBT SDK code.
- Do not read other YCBT projects' code unless their origin is known to be clean. At least one
  found in search links to a decompiled SDK. None have been opened for this plan.

**AI disclosure.** Upstream allows AI help but requires disclosing it, a human author, and that the
author understands every change. Each milestone therefore ends with a walkthrough you can follow.

**Maintenance.** Upstream expects whoever adds a device to stay on as its maintainer. Decide whether
you are happy with that before milestone 8.

**Safety on the real ring.** Send only commands seen in a stock-app capture. Never send firmware,
reset, or history-delete commands, even if they appear in a capture.

**Privacy.** This repository is public. Raw captures stay out of it. Test frames are redacted: device
address and serial removed, dates shifted, checksums recalculated.

**Licence.** This repository is GPLv3; Gadgetbridge is AGPLv3. Driver code lives in a Gadgetbridge
branch, not here. This repository holds documents and redacted samples.

## Decision gate after the GATT dump

| Finding | Path |
|---|---|
| `be940000` service present | YCBT likely. Continue as planned, name the package `ycbt` |
| Yawell/Colmi services present | Much smaller job: add a coordinator to the existing Yawell driver |
| Services match another Gadgetbridge driver | Same: add a coordinator to that driver |
| Unknown services | Continue from captures; add 1 to 2 rounds of capture for milestone 1 |
| Commands look encrypted or need a key | Stop and reassess. Work out whether pairing yields the key before writing code |

## Milestones

Each milestone is one reviewable commit series, and is done only when its exit check passes.

### 0. Captures (you)
Follow the [capture guide](capture-guide.md).
**Exit:** GATT dump, one full sync capture with timed notes, and matching screenshots.

### 1. Protocol analysis
Identify write and notify characteristics, frame layout, checksum, fragmentation, and the command
list. Match every history record to the screenshots. Write `docs/protocol.md`.
**Exit:** every frame in the capture passes the checksum and has a known type or is listed as unknown;
at least three heart rate values and one hourly step count match the screenshots exactly.

### 2. Discovery
Coordinator, `DeviceType`, name string, icon.
**Exit:** `DeviceTypeTest` passes, and the ring is found under its own name rather than as a generic sensor.

### 3. Connect
Protocol class with tests first, then connection, notifications, time set, battery, firmware version.
**Exit:** battery matches the stock app; the ring reconnects after Bluetooth is toggled; clock is
right after the stock app is reopened.

### 4. Live readings
One-off heart rate, then real-time heart rate, then SpO2 if the ring offers it.
**Exit:** readings appear within a minute, and measuring always stops, including on disconnect.

### 5. Steps and heart rate history
One steps table plus the generic heart rate table, merged in the activity provider. Request chain
with a timeout so a silent ring cannot leave the device busy.
**Exit:** validation table below passes for two full days; a second sync adds no duplicates.

### 6. SpO2 history, then sleep
Generic SpO2 and sleep stage tables. Stage codes are mapped only from nights compared with the app.
**Exit:** two nights match on start, end and per-stage totals, one of which includes a night-time waking.

### 7. Health Connect
**Exit:** all four types arrive; daily step totals match; a second export adds nothing.

### 8. Upstream
1. Search Codeberg issues for the ring and for YCBT, then open a **device request early, right after
   milestone 1**, so maintainers can object to the design before it is built.
2. Rebase on `master` (no merge commits), renumber the database schema version, run tests and lint.
3. Open the pull request with the AI disclosure, test results, phone and Android version.
4. Send the gadget page to the separate documentation repository.

**Exit:** merged, or in review with all comments answered.

## Design decisions

| Decision | Choice | Reason |
|---|---|---|
| Naming | Protocol family for the driver, Brookstone only for the coordinator | Other rings of the family can then be added with one small class each |
| Language | Kotlin | Recent drivers in the source, such as GloryFit, use it |
| Storage | Shared generic tables, plus one steps table | Fewer schema changes, easier review |
| Parser | Plain class with no Android dependency | Fast tests that replay redacted frames |
| History deletion | Never | Keeps the stock app usable for comparison and avoids data loss |
| Repeat syncs | Rewrite the same timestamps | Re-reading is safe and creates no duplicates |

## Validation

Compare the same time range against the stock app after milestones 5, 6 and 7.

| Check | Pass |
|---|---|
| Steps per interval and per day | Exact |
| Each heart rate and SpO2 reading | Same value, same minute |
| Sleep start and end; stage totals | Within 1 minute |
| Time zone | No whole-hour offset; repeated after changing the phone's time zone |
| Daylight saving change | Unit test for both changeover days |
| Midnight | Records on both sides land on the right day |
| Second sync | Row counts unchanged |
| Interrupted sync | Disconnect midway, then sync again: no gaps |
| Bad data | Truncated, corrupt and out-of-order frames are rejected without a crash |

## Risks

| Risk | Likelihood | Response |
|---|---|---|
| The ring erases history after the app reads it | Unknown | Capture D shows it. Until then, sync sparingly |
| The clock is stored as local time without a zone | Likely | Convert in one place; test daylight saving explicitly |
| History uses running totals, not intervals | Possible | Subtract consecutive records; otherwise Health Connect steps are inflated |
| The capture lacks packet contents | Possible | Use the unfiltered snoop setting |
| Sleep stage codes are ambiguous | Likely | Map only codes confirmed by two nights; the rest stay unknown |
| Other rings share the `BROOKSTONE` name but not the protocol | Possible | Also check the service UUID when matching, if it is advertised |
| Upstream wants a different design | Possible | Early device request, before milestone 2 |

## Working setup

| Task | Where |
|---|---|
| Analysis, driver code, unit tests, test APK | Claude cloud session |
| Install APK, test with the ring | Your Android phone |
| Fork, push and pull request on Codeberg | Your own computer: Codeberg refuses connections from the cloud session |

**Source.** The GitHub mirror stops at December 2024, so do not build on it. Until the branch reaches
Codeberg, work from the F-Droid source tarball of the current release (2026.11.1,
`nodomain.freeyourgadget.gadgetbridge_257_src.tar.gz`). Finished milestones are handed over as patch
files, which you apply to your Codeberg fork and rebase on `master`. The patches are AGPLv3.

**Build.** See [build notes](build-notes.md).

## Next action

**You:** record capture A (the GATT dump) and upload it. It takes about ten minutes and settles the
decision gate. Then record B and C.
