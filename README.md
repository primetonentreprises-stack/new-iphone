# ProSensor Camera

A native Android camera app in Kotlin. This version covers phase 1 (hardware assessment) and phase 2 (preview and photos) of a ten-phase plan.

## Install on a phone

You need Android 10 or newer.

1. On the phone, open this repository's Releases page and download `ProSensor.apk`.
2. Open the file. Android asks once for permission to install apps from your browser.

Every change pushed to `main` is built, checked on emulated phones and published there. This is a test build. A Google Play release needs its own signing key.

## Work on the code

Open this folder in the current stable Android Studio and press Run. The first sync downloads the SDK and libraries.

## Test

| Command | What it checks | Needs |
|---|---|---|
| `./gradlew :core:test` | Capability verdicts, zoom, tap mapping, capture timing, recovery | A computer |
| `./gradlew :camera:connectedDebugAndroidTest` | Photos, RAW, flash, every camera in turn, fast start and stop | A phone or emulator |
| `scripts/emulator-check.sh 34` | The tests above, then the app itself: focus, zoom, timer, front camera, settings | Linux with KVM |

## Status

All checks pass on emulated Android 10 and Android 14 phones. On Android 10 the RAW and flash tests are skipped, because that emulator has neither. **The app has not run on a real phone yet**, so real lenses, focus, color and photo quality are untested.

## What works in this version

Photos in 4:3, 16:9 and 1:1 where the camera has those shapes. JPEG, HEIF and RAW + JPEG. Tap to focus with exposure adjustment, pinch and drag zoom, lens switching with an optical, sensor crop or digital label. Flash, steady light, timer, front camera, volume-key shutter, grid, level, optional location. Camera capabilities dashboard with a report you can share.

There is no HDR button and no mode selector yet. They arrive together with the features behind them.

## Device restrictions

| Android version | Adds |
|---|---|
| 10 (API 29) | Minimum version. Zoom starts at 1x on phones with a combined multi-camera |
| 11 (API 30) | Ultrawide and telephoto through one smooth zoom |
| 12 (API 31) | Detects the phone maker's night, HDR and portrait modes, and full-resolution output |
| 13 (API 33) | Detects 10-bit video |
| 14 (API 34) | Detects Ultra HDR photos and sensor-crop zoom |

RAW, manual control and extra lenses also depend on what the phone maker shares.

## Layout

| Module | Contents |
|---|---|
| `core` | All decisions, in plain Kotlin with no Android code |
| `camera` | Camera2 session, capture, saving |
| `app` | Compose interface, settings, sensors |
