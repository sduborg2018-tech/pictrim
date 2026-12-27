#!/usr/bin/env bash
# Installs PicTrim on the emulator, opens it, and checks that it starts
# without crashing and shows its main screen.
set -u
APK="$1"
adb install -r "$APK" || { echo "::error::Install failed"; exit 1; }
adb logcat -c
adb shell am start -W -n com.pictrim.app/.MainActivity
sleep 10
if adb logcat -d | grep -q "FATAL EXCEPTION"; then
  adb logcat -d | grep -A 20 "FATAL EXCEPTION" | head -40
  echo "::error::PicTrim crashed on start"
  exit 1
fi
adb shell pidof com.pictrim.app >/dev/null || { echo "::error::PicTrim is not running after start"; exit 1; }
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1
TEXTS=$(grep -o 'text="[^"]*"' ui.xml | sed 's/text="//;s/"$//' | grep -v '^$' | tr '\n' '|')
echo "::notice::Screen shows: $TEXTS"
for want in "PicTrim" "Pick photos" "Longest side" "Format"; do
  echo "$TEXTS" | grep -q "$want" || { echo "::error::Missing on screen: $want"; exit 1; }
done
adb shell screencap -p /sdcard/screen.png && adb pull /sdcard/screen.png screen.png
echo "::notice::Smoke test passed on API ${API_LEVEL:-?}"
