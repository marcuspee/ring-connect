# Ring Connect

An Android app that syncs steps, heart rate, blood oxygen, HRV and sleep from a Brookstone Smart Ring
(or another ring using the YCBT protocol) straight to your phone. No account, subscription or internet access.

**Status: not yet tried on a real ring.** It is tested against a simulated one. See [the protocol notes](docs/protocol.md)
for what is confirmed and what isn't.

- Day view, 7 and 30 day trends, live heart rate and blood oxygen
- Optional Health Connect export, and CSV export
- Never sends delete, reset, settings or firmware commands to the ring

## Install

Needs Android 9 or later. Build the APK, or use one you've been given, and open it on your phone.

    gradle :app:assembleDebug        # Gradle 9.8.2, JDK 21, Android SDK platform 37.1
    gradle :app:testDebugUnitTest    # also draws every screen into app/build/screens

Close Ringlo, Gadgetbridge and the Health Ring app before connecting: a ring talks to one app at a time.

## Limits

- Syncs when you press Sync, not in the background.
- Doesn't set the ring's clock. If times are wrong (after travel, a clock change or a flat battery), open the
  Health Ring app once to set it.

This repository is public. Never commit diagnostic logs or Bluetooth captures: they contain health data.

The earlier plan to add the ring to Gadgetbridge is kept in [docs/PLAN.md](docs/PLAN.md) but is no longer being followed.
