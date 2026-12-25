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
# Presses a control by its spoken label or its text, the way a screen reader would find it.
press() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local at; at=$(adb shell cat /sdcard/ui.xml | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if any(f"{k}=\"{sys.argv[1]}" in n for k in ("content-desc", "text")):
        a,b,c,d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n).groups()); print((a+c)//2, (b+d)//2); break
' "$1")
  if [ -n "$at" ]; then adb shell input tap $at; echo "PRESS ok $1"; else echo "PRESS missing $1"; MISSING=1; fi
  sleep 3
}
# Slides the open dial to the left, toward higher values.
slide() { adb shell input swipe 700 "$DIAL_Y" 330 "$DIAL_Y" 600; sleep 2; }
MISSING=0
adb shell input tap 540 1000; sleep 1; adb exec-out screencap -p >"$OUT/3-focus.png"
press "Zoom to 2x"; press "Timer off"; press "Take photo"; sleep 5
press "Switch between"; sleep 3; press "Take photo"; sleep 6; adb exec-out screencap -p >"$OUT/4-front.png"
press "Switch between"; sleep 3

press "Pro"; sleep 3; adb exec-out screencap -p >"$OUT/5-pro.png"
press "ISO"
DIAL_Y=$(adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | python3 -c '
import re,sys
m = re.search(r"content-desc=\"ISO dial\"[^>]*bounds=\"\[\d+,(\d+)\]\[\d+,(\d+)\]", sys.stdin.read()); print((int(m[1]) + int(m[2])) // 2 if m else 0)')
echo "DIAL at $DIAL_Y"
slide; adb exec-out screencap -p >"$OUT/6-pro-iso.png"
press "Shutter"; slide
press "Focus,"; slide; adb exec-out screencap -p >"$OUT/7-pro-focus.png"
press "WB"; slide
press "Zebra"; press "Take photo"; sleep 6; adb exec-out screencap -p >"$OUT/8-pro-all.png"
press "Auto"; press "Lock"; adb exec-out screencap -p >"$OUT/9-pro-lock.png"
press "Photo"
press "Settings"; adb exec-out screencap -p >"$OUT/a-settings.png"
adb shell input swipe 540 1700 540 500; sleep 2
press "Camera capabilities"; adb exec-out screencap -p >"$OUT/b-capabilities.png"
adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 4
adb shell input keyevent KEYCODE_VOLUME_DOWN; sleep 6; adb exec-out screencap -p >"$OUT/c-back-again.png"
adb shell content query --uri content://media/external/images/media --projection _display_name:_size:width:height
adb logcat -d >"$OUT/logcat.txt"
grep -E "FATAL EXCEPTION|E AndroidRuntime|ANR in app.prosensor|CameraEngine|DeviceProber" "$OUT/logcat.txt" | head -60
RUNNING=$(adb shell pidof app.prosensor.camera)
PHOTOS=$(adb shell content query --uri content://media/external/images/media --projection _display_name | grep -c PRO_)
echo "SUMMARY api=$API tests=$TESTS running=${RUNNING:-no} photos=$PHOTOS of 5 missing=$MISSING"
adb emu kill >/dev/null 2>&1
[ "$TESTS" = 0 ] && [ -n "$RUNNING" ] && [ "$PHOTOS" -ge 5 ] && [ "$MISSING" = 0 ]
