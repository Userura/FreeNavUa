#!/usr/bin/env bash
# Installs the published release APK (re-signed for the CI key) and runs the
# same UiAutomator smoke test against it: launch, maps dialog, downloads, search.
set +e

adb emu geo fix 30.5234 50.4501

echo "== emulator =="
adb shell getprop ro.product.cpu.abilist
adb shell getprop ro.dalvik.vm.native.bridge
adb shell getprop ro.build.version.release

adb install -r -t release-test/FreeNavUa-test.apk
echo "release install exit=$?"
adb install -r -t release-test/app-debug-androidTest.apk
echo "test install exit=$?"
adb shell dumpsys package ua.freenav.app | grep -E "versionName|versionCode|debuggable" | head -4

adb shell am instrument -w -e class ua.freenav.app.EmulatorSmokeTest \
  ua.freenav.app.test/androidx.test.runner.AndroidJUnitRunner > instrument.txt 2>&1
tail -40 instrument.txt
if grep -q "FAILURES" instrument.txt || ! grep -q "OK (1 test)" instrument.txt; then
  status=1
else
  status=0
fi

for f in $(adb shell ls /data/local/tmp/screen-*.png 2>/dev/null | tr -d '\r'); do
  adb pull "$f" .
done

# Fallback screenshot of the release app after the test.
adb shell am force-stop ua.freenav.app
adb shell am start -W -n ua.freenav.app/.MainActivity
sleep 30
adb exec-out screencap -p > screen-after-test.png
adb logcat -d > logcat.txt

exit $status
