# YCBT protocol notes

Nothing here is CONFIRMED on the Brookstone ring yet. Confirm each row from a diagnostic log of a real sync.

Sources:
- **SDK**: constants and documentation in the manufacturer's public Android SDK
  (`gitee.com/yucheng_3/android-sdk`, Mulan PSL v2). No SDK code is included in this app.
- **Search**: summaries of public projects in web search results.
- **Recall**: the AI assistant's general knowledge, with no source to cite. Check these first.

| Fact | Source | Status |
|---|---|---|
| Service `be940000-7333-be46-b7ae-689e71722bd5`, commands on `be940001` | Search | HYPOTHESIS |
| Frame: group, command, length (2 bytes, whole frame), payload, CRC-16/CCITT-FALSE | Search | HYPOTHESIS |
| Byte order is little-endian | Recall | HYPOTHESIS |
| Commands: device info `0200`, steps `0502`, sleep `0504`, heart `0506`, combined `0509`, block end `0580`, measure `032F` | SDK | HYPOTHESIS |
| Live values arrive as `0601` (heart) and `0602` (blood oxygen) | SDK | HYPOTHESIS |
| Measure payload is on/off, then type (0 heart, 2 blood oxygen) | SDK | HYPOTHESIS |
| Sleep stages: `F1` deep, `F2` light, `F3` REM, `F4` awake | SDK | HYPOTHESIS |
| Reading history doesn't delete it from the ring | SDK | HYPOTHESIS |
| Take steps, heart rate and sleep from their own records, not the combined one | SDK | HYPOTHESIS |
| Times are seconds since 2000-01-01 in local time | SDK constant names, Recall | HYPOTHESIS |
| Device info request payload `47 43`, and the positions of firmware and battery in the reply | Recall | HYPOTHESIS |
| Byte positions inside step (14), heart (6), combined (20) and sleep (20 + 8 per stage) records | Recall | HYPOTHESIS |
| History reply starts with a record count; block end holds packet count, byte count, checksum; it is answered with `0580 00` | Recall | HYPOTHESIS |

If a layout is wrong, the app rejects implausible values and says the data "couldn't be understood". A subtly wrong
layout could still give believable numbers, so compare the first sync with the Health Ring app.
