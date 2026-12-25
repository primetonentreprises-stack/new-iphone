#!/usr/bin/env bash
# Starts an emulator, runs the camera tests on it, then opens the app and takes a photo.
# Usage: scripts/emulator-check.sh <api level>
set -uo pipefail
API=$1
SDK=${ANDROID_HOME:?}
IMAGE="system-images;android-$API;google_apis;x86_64"
OUT=emulator-output; mkdir -p "$OUT"
PATH="$SDK/cmdline-tools/latest/bin:$SDK/platform-tools:$SDK/emulator:$PATH"

yes | sdkmanager --licenses >/dev/null 2>&1
sdkmanager --install emulator platform-tools "$IMAGE" >/dev/null || exit 1
echo no | avdmanager create avd -n check -k "$IMAGE" -d pixel_6 --force || exit 1
emulator -avd check -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect \
  -camera-back emulated -camera-front emulated -memory 3072 >"$OUT/emulator.log" 2>&1 &
timeout 300 adb wait-for-device || { tail -20 "$OUT/emulator.log"; exit 1; }
for _ in $(seq 100); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 3; done
adb shell settings put global window_animation_scale 0
adb logcat -G 8M

echo "== Camera tests"
./gradlew :camera:connectedDebugAndroidTest --continue; TESTS=$?
python3 - <<'P'
import glob, xml.etree.ElementTree as E
for f in glob.glob('camera/build/outputs/androidTest-results/**/*.xml', recursive=True):
    for c in E.parse(f).getroot().iter('testcase'):
        bad = c.find('failure') if c.find('failure') is not None else c.find('error')
        state = 'FAIL' if bad is not None else 'SKIP' if c.find('skipped') is not None else 'PASS'
        print('RESULT', state, c.get('name'), (bad.text or '')[:1500] if bad is not None else '')
P

echo "== App start"
adb install -r -g app/build/outputs/apk/debug/app-debug.apk || exit 1
adb logcat -c
adb shell am start -W -n app.prosensor.camera/app.prosensor.MainActivity
sleep 12; adb exec-out screencap -p >"$OUT/1-camera.png"
adb shell input keyevent KEYCODE_VOLUME_DOWN
sleep 6; adb exec-out screencap -p >"$OUT/2-after-photo.png"
adb shell content query --uri content://media/external/images/media --projection _display_name:_size:width:height
adb logcat -d >"$OUT/logcat.txt"
grep -E "FATAL EXCEPTION|AndroidRuntime: |ANR in app.prosensor|CameraEngine|DeviceProber" "$OUT/logcat.txt" | head -60
RUNNING=$(adb shell pidof app.prosensor.camera)
PHOTOS=$(adb shell content query --uri content://media/external/images/media --projection _display_name | grep -c PRO_)
echo "SUMMARY api=$API tests=$TESTS running=${RUNNING:-no} photos=$PHOTOS"
adb emu kill >/dev/null 2>&1
[ "$TESTS" = 0 ] && [ -n "$RUNNING" ] && [ "$PHOTOS" -gt 0 ]
