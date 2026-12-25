# Ring Connect

An Android app that syncs steps, heart rate, blood oxygen, breathing rate, estimated blood pressure, HRV and sleep from a Brookstone Smart Ring
(or another ring using the YCBT protocol) straight to your phone. No account, subscription or internet access.

**Status:** steps, heart rate and blood oxygen have synced from a real Brookstone ring. Sleep hasn't been tested on one yet,
and HRV values look doubtful. See [the protocol notes](docs/protocol.md) for what is confirmed and what isn't.

- Day view, 7 and 30 day trends, live heart rate and blood oxygen
- Hourly background sync, which starts after your first sync and can be turned off
- A check on whether the ring's clock looks right
- Optional Health Connect export, and CSV export
- Never sends delete, reset or firmware commands to the ring. The only setting it can change is the clock, in a test you start yourself

## Install

Needs Android 9 or later. Build the APK, or use one you've been given, and open it on your phone.

    gradle :app:assembleDebug        # Gradle 9.8.2, JDK 21, Android SDK platform 37.1
    gradle :app:testDebugUnitTest    # also draws every screen into app/build/screens

Close Ringlo, Gadgetbridge and the Health Ring app before connecting: a ring talks to one app at a time.

## Limits

- Background sync runs about once an hour, but Android may delay it to save battery, and the ring has to be nearby.
- Has a test for setting the ring's clock, but no normal way to set it until the test shows which format works. If times are wrong (after travel, a clock change or a flat battery), open the
  Health Ring app once to set it.

This repository is public. Never commit diagnostic logs or Bluetooth captures: they contain health data.

The earlier plan to add the ring to Gadgetbridge is kept in [docs/PLAN.md](docs/PLAN.md) but is no longer being followed.
