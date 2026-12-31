#!/usr/bin/env bash
# Installs the APK on a running emulator/device, launches it and checks it did not crash.
set -euo pipefail
apk=${1:-app/build/outputs/apk/debug/app-debug.apk}
pkg=com.officecam.app
mkdir -p smoke
adb install -r "$apk"
adb logcat -c
adb shell am start -W -n "$pkg/.MainActivity"
sleep 10
adb exec-out screencap -p > smoke/launch.png
adb logcat -d > smoke/logcat.txt
adb shell pidof "$pkg" >/dev/null || { echo "App is not running"; grep -A30 "FATAL EXCEPTION" smoke/logcat.txt; exit 1; }
if grep -q "FATAL EXCEPTION" smoke/logcat.txt; then grep -A30 "FATAL EXCEPTION" smoke/logcat.txt; exit 1; fi
echo "Smoke test passed"
