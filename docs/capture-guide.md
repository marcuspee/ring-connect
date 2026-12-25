# Capture guide

What to record so the protocol can be worked out. Allow about an hour, plus one night of wearing
the ring before session C.

> **This GitHub repository is public.** Captures contain your health data and your ring's address.
> `captures/` is gitignored; never force-add it. Hand files over by uploading them to the
> Claude session, not by committing them.

## Before you start

- A ring accepts one connection at a time. Disconnect it in Gadgetbridge and force-stop other ring apps
  before opening the stock app, and the reverse.
- Until captures are finished, sync as little as possible. Some trackers erase history once an
  app has read it. We don't yet know whether this one does.
- Charge the ring above 50%.
- Do **not** accept a firmware update in the stock app.

## A. GATT dump: `captures/gatt_dump.txt`

1. Install **nRF Connect for Mobile** and disconnect the ring from every other app.
2. Scan and find the `BROOKSTONE` entry. Before connecting, copy the raw advertising data.
3. Connect, then open the menu and choose to show or export the log. Record every service and
   characteristic UUID with its properties (READ, WRITE, WRITE NO RESPONSE, NOTIFY, INDICATE).
4. Reading Battery Level (`2A19`) and Device Information (`180A`) is fine. **Write nothing.**

This alone is enough to test the YCBT hypothesis.

## B. Gadgetbridge log: `captures/gadgetbridge.log`

1. Turn on log file writing in Gadgetbridge's developer settings
   ([instructions](https://gadgetbridge.org/internals/topics/logs/)).
2. Connect the ring, wait 30 seconds, tap refresh, wait for the error, disconnect.
3. Export the log.

## C. Stock app Bluetooth capture: `captures/btsnoop_hci.log`

Best done in the morning after wearing the ring overnight, before opening any ring app.

1. Enable Developer options, then set **Enable Bluetooth HCI snoop log** to **Enabled**.
   Do not choose *Enabled Filtered*: it cuts out the packet contents we need.
2. Turn Bluetooth off and on.
3. Follow the script below in the stock app, leaving 20 seconds between steps. Write down the
   **exact time (to the second)** of each step in `captures/notes.txt`, and what the screen showed.

| # | Action | Write down |
|---|---|---|
| 1 | Open the app and let it connect and sync fully | Battery %, firmware version |
| 2 | Do nothing for 60 seconds | |
| 3 | Pull to refresh | Total steps today |
| 4 | Measure heart rate | Result in bpm |
| 5 | Measure heart rate again | Result in bpm |
| 6 | Measure SpO2, if offered | Result in % |
| 7 | Walk exactly 100 counted steps, then refresh | New step total |
| 8 | Change one setting, such as the heart rate interval, then change it back | Old and new value |
| 9 | Close and reopen the app and let it reconnect | |

4. Screenshot today's and last night's screens: steps by hour, every heart rate reading, every
   SpO2 reading, and the sleep chart with start, end and stage durations. These are the answers
   we check the parser against.
5. Turn Bluetooth off, then get the log. Without root: `adb bugreport dump.zip`, then look inside
   the zip under `FS/data/misc/bluetooth/logs/`. More options are in the
   [Bluetooth guide](https://gadgetbridge.org/internals/development/bluetooth/).
6. Set the snoop log back to disabled.

**Avoid during the capture:** calls, messages, and other Bluetooth devices. The snoop log records
all Bluetooth traffic on the phone, including other devices.

## D. Second capture, a day or more later

Repeat C, steps 1 to 3 only. Comparing two days shows which bytes are timestamps, whether the app
downloads everything or only new data, and whether it deletes history after syncing.

## Minimum useful set

If time is short, do **A**, then **C** steps 1 to 5 with the times written down.
