# Albion OS 10.0 - Android Launcher

Your `Albion_OS_PE_10_0.html` running as a real Android app: a thin
native shell (WebView + a JS bridge) hosting your unmodified UI, with
real WiFi status/controls and real device file access wired in. It can
be set as your device's Home app, same as Nova Launcher or any other
launcher.

## What's real here

- **WiFi/network status** - `sys-net`/`sys-wifi` icons in the status bar
  reflect the actual device state (`ConnectivityManager` +
  `WifiManager`), updated live via Android's own network callbacks, not
  a timer guessing.
- **WiFi control** - tapping the WiFi quick-toggle opens the real system
  WiFi panel (`Settings.Panel.ACTION_WIFI`) or full WiFi settings on
  older Android. This is a deliberate, honest choice: since Android 10,
  no normal app - including this one - can silently turn WiFi on/off or
  join a network without the user going through Android's own UI. A
  "fake" toggle that just changed a CSS class would be exactly the kind
  of simulated behavior you didn't want.
- **File Manager** - real files on your real device, browsed through
  Android's Storage Access Framework. You pick a folder once (system
  picker), and the app remembers that permission across restarts. No
  virtual/simulated file list anymore.

## What I could NOT verify

I don't have a way to run an Android build or emulator in this
environment - Google's Android SDK/Maven repositories are blocked from
here (confirmed: `dl.google.com`, `maven.google.com`, and even plain
Maven Central all return 403). I could not compile or install this
APK. Everything below is written carefully against real, current
Android APIs and cross-checked by hand, but **you are the first one
to actually build and run it** - please tell me what happens.

## Project layout

```
app/src/main/assets/index.html   - your UI, patched only where it called
                                    undefined functions or simulated things
app/src/main/java/com/albion/os/MainActivity.kt - the native shell + JS bridge
app/src/main/AndroidManifest.xml - permissions + Home-app registration
app/build.gradle, build.gradle, settings.gradle - standard Gradle project files
```

## Building it

You need [Android Studio](https://developer.android.com/studio) (free) -
it bundles the SDK, so there's nothing else to install manually. The
Gradle wrapper is already included (Gradle 8.7, matching Android Gradle
Plugin 8.5.2), so you don't need Gradle installed separately either.

1. `File > Open`, select this project's root folder (the one with
   `settings.gradle` and `gradlew` in it).
2. Let Gradle sync (first sync downloads the Gradle 8.7 distribution and
   the Android SDK components it needs - needs real internet access,
   unlike the sandbox I built this in).
3. Plug in an Android phone (USB debugging enabled) or start an
   emulator, then click Run.

Or from a terminal, once Android Studio has installed an SDK once:
```
./gradlew assembleDebug
```
produces `app/build/outputs/apk/debug/app-debug.apk`.

## Setting it as your Home app

Install the APK, then either:
- Press the Home button - Android will ask which launcher to use, pick
  Albion OS (optionally "Always").
- Or go to **Settings > Apps > Default apps > Home app** and pick it
  manually.

To switch back to your original launcher later, do the same from
Settings - installing this never removes your original launcher.

## Known limitations (real Android restrictions, not bugs)

- **Reading the connected WiFi network's name (SSID)** requires location
  permission on Android 8+ (an OS-level privacy rule, not something this
  app is choosing) - you'll get a one-time permission prompt on first
  launch. If you deny it, the status bar still shows online/offline and
  WiFi on/off correctly, just without the network name.
- **Programmatic WiFi connect/disconnect** isn't possible for a normal
  app on Android 10+; the WiFi toggle opens the real system panel
  instead. A "Device Owner" (kiosk/enterprise-provisioned) version of
  this app *could* get that capability back, at the cost of needing
  special provisioning via `adb` - a real option if you want it later,
  just a separate, bigger step.
- **File preview** currently supports text and image files; other types
  show an honest "can't preview this yet" message rather than a blank
  screen or a fake result.
- I have not been able to click through the actual running app (no
  device/emulator here), so please check the WiFi panel, file picker,
  and folder browsing all feel right in practice.

## Next steps worth considering

- Wire the Paint app's "Export" (currently still saves to the old
  virtual store) to also write into a real picked folder.
- A Device Owner build for full kiosk mode + real programmatic WiFi
  control, if you want to lock a device entirely to this OS.
