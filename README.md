# GCM Reader

A personal Android app that shows live glucose readings from a CGM sensor (built for **Ottai**, works with any sensor JugglucoNG or xDrip+ can read), styled after the Ottai app: the current value with trend arrow, today's Time in Range (70–180 mg/dL), and a 3h / 8h / 12h / 24h chart. mg/dL or mmol/L.

> **Not a medical device.** For personal use only. Confirm with a finger-prick meter or the official Ottai app before making treatment decisions.

## How it gets readings

**Phase 1 (now):** [JugglucoNG](https://github.com/ctqvva/JugglucoNG) talks to the sensor over Bluetooth and passes each reading to this app in the standard xDrip+ broadcast format. That format doesn't depend on the sensor, so anything JugglucoNG supports works, including Ottai, Libre 2/3, Dexcom G7, Sibionics, Aidex and more. xDrip+ works as a sender too. A new sensor needs no change in this app.

1. Install JugglucoNG and connect it to your Ottai sensor, following its own setup.
2. In JugglucoNG, open **Settings › Broadcast › xDrip broadcast** and tick **GCM Reader**. Each new reading, about one a minute, then appears in this app.
3. Optional, to load past readings: in JugglucoNG, turn on **Settings › Web server** (port 17580), or xDrip+'s xDrip Web Service. Then tap **Import history** in this app. It only connects to `127.0.0.1` on your own phone.

**Phase 2 (planned):** the app reads the sensor over Bluetooth itself. Every reading source goes through `ReadingRepository`, so the screens stay the same.

## Install

Each push builds an APK and publishes it under **Releases** as a pre-release, for example `build-2`. On your phone, open the newest release, tap the `.apk` to download it, then open it to install. You'll need to allow installs from unknown sources.

## Windows app

A Windows version with the same screens is in `desktop/`. A PC can't pair with the sensor, so it reads from your phone over Wi-Fi:

1. On the phone, in JugglucoNG, turn on **Settings › Web server** and untick **Local only**.
2. Find the phone's Wi-Fi IP address (Android: Settings › About phone › Status, or in your Wi-Fi details).
3. Install `GCM-Reader-Windows-N.msi` (or `.exe`) from the same release as the APK. Open it and enter `http://<phone-ip>:17580`.

It updates every minute. A Nightscout site works too: enter its address, and add `?token=…` if the site needs one.

## Build locally

Android Studio (Ladybug or newer), or `./gradlew assembleRelease` with the Android SDK installed. Requires JDK 17.

## Layout

- `data/`: `Reading`, the SQLite store (90 days), `ReadingRepository`, and range maths.
- `source/`: the xDrip broadcast receiver and the JugglucoNG history importer.
- `ui/`: the Android home screen.
- `shared/src/`: code used by both the Android and Windows apps (readings, range maths, chart and cards).
- `desktop/`: the Windows app (Compose Desktop). Build installers with `./gradlew :desktop:packageMsi` on Windows.
