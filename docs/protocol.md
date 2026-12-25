# YCBT protocol notes

CONFIRMED means seen in a diagnostic log from the real Brookstone ring (app version 0.1.0, 2026-12-25). Values have
not yet been compared with the Health Ring app.

Sources:
- **SDK**: constants and documentation in the manufacturer's public Android SDK
  (`gitee.com/yucheng_3/android-sdk`, Mulan PSL v2). No SDK code is included in this app.
- **Search**: summaries of public projects in web search results.
- **Recall**: the AI assistant's general knowledge, with no source to cite. Check these first.

| Fact | Source | Status |
|---|---|---|
| Service `be940000-7333-be46-b7ae-689e71722bd5`, commands and replies on `be940001`, history data on `be940003` (both by indication) | Search | CONFIRMED |
| Frame: group, command, length (2 bytes, whole frame), payload, CRC-16/CCITT-FALSE, all little-endian | Search, Recall | CONFIRMED |
| Commands: device info `0200`, steps `0502`, heart `0506`, combined `0509`, block end `0580` | SDK | CONFIRMED |
| Data frames answer with `0511` (steps), `0515` (heart), `0518` (combined) | Log | CONFIRMED |
| History reply starts with a record count; block end holds packet count, byte count, checksum; `0580 00` is accepted as the answer | Recall | CONFIRMED |
| Times are seconds since 2000-01-01 in local time | SDK constant names, Recall | CONFIRMED |
| Step record (14): start, end, steps, metres, kcal | Recall | CONFIRMED for times and steps, which add up to the running total in the combined record. Metres and kcal are plausible |
| Heart record (6): time, a zero byte, bpm | Recall | CONFIRMED: matches the combined record |
| Combined record (20): time, running steps, heart rate, systolic, diastolic, SpO2, breathing rate | Recall | CONFIRMED for steps and heart rate. HYPOTHESIS for the rest, which are plausible |
| Combined record byte 11 is HRV, byte 12 is CVRR | Recall | HYPOTHESIS: byte 11 varies more than HRV should |
| Combined record bytes 13 and 14 are temperature. This ring always sends `00 0F`, which appears to mean no reading | SDK field list, Recall | HYPOTHESIS |
| Combined record byte 17 is blood sugar times 10 | SDK field list, Recall | HYPOTHESIS |
| Device info: request payload `47 43`; firmware in bytes 2 and 3, battery in byte 5 of the reply | Recall | Request CONFIRMED. Positions plausible |
| Sleep `0504`, which returned a zero count, and its record layout (20 + 8 per stage) | SDK, Recall | Command CONFIRMED, layout HYPOTHESIS |
| Sleep stages: `F1` deep, `F2` light, `F3` REM, `F4` awake | SDK | HYPOTHESIS |
| Measure `032F`: payload is on/off, then type (0 heart, 2 blood oxygen). Live values arrive as `0601` and `0602` | SDK | HYPOTHESIS |
| Reading history doesn't delete it from the ring | SDK | HYPOTHESIS |
| Take steps, heart rate, blood pressure and sleep from their own records, not the combined one. The app still takes blood pressure from the combined record, because its own command (`0508`) isn't on the allowed list | SDK | HYPOTHESIS |

## Not used by the app

- Setting the ring's time is `0100` (SDK constant). CONFIRMED that it changes the clock; the right payload is still a
  HYPOTHESIS. Only the app's clock test sends it:
  - Option A: a public project that analysed the SDK for a different watch
    (`github.com/yucheng-watch-s26/yucheng-watch-s26.github.io`) sends seconds since 2000-01-01 as 4 bytes.
    REJECTED by the clock test on the real ring: the clock moved about 16,615 days ahead instead of an hour. Don't send
    it again. Opening the Health Ring app put the clock right.
  - Option B, from recall: year (2 bytes), month, day, hour, minute, second, weekday (Monday is 0). Not yet tested.
  - Neither has been seen in a capture.
  - Time zone: that project sends UTC. PulseLoop's hardware notes for similar rings, and this ring's own records, use
    local time. The test sends local time.
  - The test moves the clock an hour ahead, checks the time on a new reading, then sets the clock back. A capture of
    the Health Ring app would also settle it.
- No command to read the ring's time was found in the SDK or in public projects. The app compares the newest heart
  reading with the phone's time instead.
- The SDK has a read command listing the features a device supports (`0201`). Its reply layout is unknown.
- The ring also has the standard Bluetooth heart rate service (`180D`).
- Services `6e400001`, `fee7` and `ae00` are present. Their purpose is unknown, so nothing is written to them.

If a layout is wrong, the app rejects implausible values and says the data "couldn't be understood". A subtly wrong
layout could still give believable numbers.
