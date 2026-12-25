# Ring Connect

An Android app that syncs a Brookstone Smart Ring straight to your phone, with no account, subscription or internet access.

**[Download the latest APK](https://github.com/marcuspee/ring-connect/releases/latest)** · Android 9 or later

<p>
  <img src="docs/screenshots/day-light.png" width="200" alt="Day tab in light mode">
  <img src="docs/screenshots/day-dark.png" width="200" alt="Day tab in dark mode">
  <img src="docs/screenshots/trends.png" width="200" alt="Trends tab with a week of charts">
  <img src="docs/screenshots/ring-settings.png" width="200" alt="Ring settings pop-up">
</p>

The screenshots use made-up data.

## Why This Exists

This exists because I got this nice, affordable Brookstone Smart Ring for Christmas and I didn't want to pay for a subscription to get basic health data out of it, and the included app was out of date and does not share data with "Health Connect" on my Samsung device. Hence with the help of Claude Code, this project was born, primarily to serve me - but I am not closing this off from the public!

## Features

**Your data**
- Steps, distance and active calories
- Heart rate through the day, and resting heart rate
- Blood oxygen, breathing rate and heart rate variability (HRV)
- Blood pressure, as estimated by the ring
- Sleep, with deep, light, REM and awake stages
- A view for each day, and trends over 7 or 30 days
- Live heart rate and blood oxygen measurements

**Syncing**
- Sync by hand, or about once an hour in the background
- Checks whether the ring's clock looks right, and can set it to your phone's time

**Sharing, if you want it**
- Health Connect, with a switch for each kind of data
- CSV export

**Privacy**
- Everything stays on your phone unless you share it. The app doesn't have permission to use the internet.
- The app's data is left out of Android's backups and phone-to-phone transfers, so it won't follow you to a new phone. Export a CSV or use Health Connect to keep it.
- **Delete data from this phone** removes the readings, exports and log saved in the app. Data already in Health Connect stays there.
- The app never sends delete, reset or firmware commands to the ring. The only setting it changes is the clock, and only when you ask it to.

### What to know about accuracy

This app is for general wellness. It isn't a medical device.

- HRV values can jump around and look doubtful.
- Blood pressure is only an estimate. Don't use it for health decisions.
- Sleep stages, distance and calories haven't been compared with the original app yet.

## Supported ring

Ring Connect is made for Brookstone smart rings. It has been tested on the Brookstone Smart Ring Health Tracker,
which shows up in Bluetooth as `BROOKSTONE` and four digits.

When you add a ring, the app first checks that it uses the Bluetooth protocol it understands, called YCBT, and tells you if it doesn't.
This check only reads from the ring. Other brands aren't supported.

## Install

1. On your phone, open the [latest release](https://github.com/marcuspee/ring-connect/releases/latest) and download the `.apk` file.
2. Open the file. If Android asks, allow your browser or file manager to install unknown apps. On a Samsung phone, you may need to turn off Auto Blocker first.
3. Close any other app that uses the ring, including the one it came with. A ring talks to one app at a time.
4. Open Ring Connect, go to the **Ring** tab and tap **Search**. Allow the permission it asks for, then choose your ring.
5. Tap **Sync**. Background sync starts after this first sync.
6. To use Health Connect, turn it on in the **Ring** tab and allow the data you want to send. Tap **Review data sent** to change it later.

To update, install the newer APK over the old one. Your data is kept.

Every release is signed with the same key. Its certificate's SHA-256 fingerprint is
`27811135c794d656753a89a0085a632146c5e82178152c807fe85a4eaac16d08`, which you can check with `apksigner verify --print-certs`.

## Build it yourself

You need:
- JDK 21
- Gradle 9.8.2 (the repo has no Gradle wrapper)
- Android SDK with platform 37.1, and `ANDROID_HOME` set to its folder

```sh
git clone https://github.com/marcuspee/ring-connect.git
cd ring-connect
gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To run the tests, which also draw every screen into `app/build/screens`:

```sh
gradle :app:testDebugUnitTest
```

Gradle checks every library it downloads against `gradle/verification-metadata.xml`. After changing a version, update the list and
review what changed. Gradle can miss a few parent files, so finish with a normal build from another empty cache (`-g`) and add any it reports:

```sh
gradle -g /tmp/empty-gradle-cache --write-verification-metadata sha256 :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintRelease
```

`gradle :app:assembleRelease` makes an unsigned APK unless you add your own key in `signing/`, which is never committed.

Your own build is signed with your own key, so Android won't install it over the released APK. Export your data as CSV, then uninstall
the released app first. Uninstalling deletes the data the app has saved on your phone.

## Limits

- Android may delay background sync to save battery, and the ring has to be nearby.
- The app recognizes your ring by its Bluetooth address. The ring's protocol has no known password or key, so someone nearby with the right equipment could imitate the ring and send false readings, or possibly read the ring itself.
- The app can't read the ring's clock directly. It compares the newest reading with your phone's time, so it's only accurate to about 30 minutes.
- Set the ring's clock after travel, a daylight saving change or a flat battery.

## Report a problem

In the app, open **Ring > Diagnostics**, tap **Share log without readings**, and attach the file to a [new issue](https://github.com/marcuspee/ring-connect/issues).

Issues are public. Don't attach the full log, because it contains your health readings. Never commit logs or Bluetooth captures to this repo.

## More

- [Protocol notes](docs/protocol.md): what is confirmed on a real ring and what isn't
- [Capture guide](docs/capture-guide.md): how to record a ring's Bluetooth traffic
- [Gadgetbridge plan](docs/PLAN.md): an earlier idea, no longer being followed

Ring Connect is an independent project. It isn't connected to Brookstone.
Released under the [GPL-3.0 license](LICENSE).
