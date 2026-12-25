# Building Gadgetbridge in a cloud session

Tested on 2026-12-25 against the unmodified 2026.11.1 F-Droid source tarball.
The debug APK builds (about 6 minutes cold), and `DeviceTypeTest` and `SleepSessionIdentityTest` pass
(12 tests; about 20 seconds once built). The full test suite and lint have not been run yet, and the APK has not
been installed on a phone.

## Requirements

- JDK 21 (already in the cloud image)
- Android SDK in `/opt/android-sdk` with `platforms;android-37.0` and `platform-tools`.
  Gradle installs build-tools itself once licences are accepted
- Gradle 9.8.2. The tarball has no `gradlew`, so download it from `services.gradle.org` and check it
  against `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`
- The tarball has no git history; run `git init` and commit once, because the build reads the git hash

## Maven Central rate limiting

Maven Central returned HTTP 429 to the cloud session's shared address. Google's public mirror works.
Save this outside the source tree as `mirror.gradle` and pass it with `-I`. Do not commit it upstream.

```groovy
def M = 'https://maven-central.storage-download.googleapis.com/maven2/'
beforeSettings { s ->
  s.pluginManagement.repositories { maven { url = M } }
  s.dependencyResolutionManagement.repositories { maven { url = M } }
}
```

If a build failed with 429 earlier, use a fresh `GRADLE_USER_HOME`: Gradle remembers the misses.

Some tests use Robolectric, which downloads an Android image from Maven Central while running and ignores
the setting above. If that hits 429, put the `.jar`, `.pom` and their `.sha512` files from the same mirror in
`~/.m2/repository/org/robolectric/android-all-instrumented/6.0.1_r3-robolectric-r1-i7/`.

## Commands

```sh
gradle -I ../mirror.gradle --parallel --build-cache :app:assembleMainlineDebug
gradle -I ../mirror.gradle --build-cache :app:testMainlineDebugUnitTest --tests '*DeviceTypeTest'
gradle -I ../mirror.gradle lint     # upstream CI also runs this
```

The APK is written to `app/build/outputs/apk/mainline/debug/`. It has the same application id as the
released app but a different signature, so it **cannot be installed over** a Gadgetbridge from
F-Droid. Export your data first (Gadgetbridge's data management screen), then uninstall the released
version, or test on a spare phone.
