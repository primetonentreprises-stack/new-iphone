# ProSensor Camera

A native Android camera app in Kotlin. This version covers phase 1 (hardware assessment) and phase 2 (preview and photos) of a ten-phase plan.

## Build and install

**With Android Studio**

1. Install the current stable Android Studio.
2. Choose Open and pick this folder. The first sync downloads the SDK and libraries, and needs internet.
3. On the phone, turn on Developer options, then USB debugging, and connect it.
4. Press Run.

**Without Android Studio**

1. Put this folder in a GitHub repository. The hidden `.github` folder must be included.
2. Open the Actions tab and wait for the Build run to finish.
3. Download `prosensor-debug-apk`, unzip it, and open the APK on the phone.

## Test

| Command | What it checks | Needs a phone |
|---|---|---|
| `./gradlew :core:test` | Capability verdicts, zoom, tap mapping, capture timing, recovery | No |
| `./gradlew :camera:connectedDebugAndroidTest` | Real photos, RAW, flash, every camera in turn, fast start and stop | Yes |

## Status

- The 39 unit tests in `core` pass.
- `camera` and `app` have been type-checked against Android's framework classes from API 23, plus hand-written signatures for newer Android, AndroidX and Compose calls. **They have not been built with Gradle or run on a phone yet.** Expect a few fixes on the first build.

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
