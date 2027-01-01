#!/usr/bin/env bash
# Installs the published release APK from GitHub as is, plus a small driver app
# with its UiAutomator test, and runs the same smoke flow against the release APK:
# launch, maps dialog, downloads, search.
set +e

adb emu geo fix 30.5234 50.4501

echo "== emulator =="
adb shell getprop ro.product.cpu.abilist
adb shell getprop ro.dalvik.vm.native.bridge
adb shell getprop ro.build.version.release

if [ -f old-apk/FreeNavUa-old.apk ]; then
  adb install -r -t old-apk/FreeNavUa-old.apk
  echo "old release install exit=$?"
else
  adb install -r -t release-apk/FreeNavUa-release.apk
  echo "release install exit=$?"
fi
adb install -r -t release-test/build/outputs/apk/debug/release-test-debug.apk
echo "driver install exit=$?"
adb install -r -t release-test/build/outputs/apk/androidTest/debug/release-test-debug-androidTest.apk
echo "test install exit=$?"
adb shell dumpsys package ua.freenav.app | grep -E "versionName|versionCode|debuggable" | head -4
adb shell pm grant ua.freenav.app android.permission.ACCESS_FINE_LOCATION
adb shell pm grant ua.freenav.app android.permission.ACCESS_COARSE_LOCATION

# The app does not use Google Play services. On this software-GPU emulator its
# background sync starts during the tests, loads the CPU and stalls UI frames
# for minutes, so disable it for a stable run.
adb shell pm disable-user --user 0 com.google.android.gms || true
adb shell am force-stop com.google.android.gms || true
# Without Play services the "Settings Services" app posts an "Enable Google Play
# services" popup over the app; turn it off and block heads-up notifications.
adb shell pm disable-user --user 0 com.google.android.settings.intelligence || true
adb shell settings put global heads_up_notifications_enabled 0
# Precompile the app so the test run does not spend frames on JIT work.
timeout 300 adb shell cmd package compile -m speed -f ua.freenav.app || true

echo "== plain launch of the release app =="
adb logcat -c
timeout 180 adb shell am start -W -n ua.freenav.app/.MainActivity
echo "launch exit=$?"
sleep 45
timeout 60 adb exec-out screencap -p > screen-release-launch.png
adb logcat -d > logcat-launch.txt
grep -E "FATAL|UnsatisfiedLink|libndk|ndk_translation|maplibre|MapLibre|Abort message|DEBUG   :" logcat-launch.txt | head -30
adb shell pidof ua.freenav.app; echo "app pid exit=$?"
adb shell am force-stop ua.freenav.app

echo "== instrumented smoke test =="
# Keep the output on the console and cap the run so a hung test cannot block the job.
timeout -k 15 2100 adb shell am instrument -w -e class "${TEST_CLASS:-ua.freenav.app.releasetest.ReleaseSmokeTest}" \
  ua.freenav.app.releasetest.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee instrument.txt
status=${PIPESTATUS[0]}
echo "instrument exit=$status"
if grep -q "FAILURES" instrument.txt || ! grep -Eq "OK \([0-9]+ tests?\)" instrument.txt; then
  status=1
else
  status=0
fi

for f in $(adb shell ls /data/local/tmp/screen-*.png 2>/dev/null | tr -d '\r'); do
  adb pull "$f" .
done

# Fallback screenshot of the release app after the test.
adb shell am force-stop ua.freenav.app
timeout 180 adb shell am start -W -n ua.freenav.app/.MainActivity
sleep 30
adb exec-out screencap -p > screen-after-test.png
adb logcat -d > logcat.txt

exit $status
