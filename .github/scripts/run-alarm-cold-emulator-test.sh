#!/usr/bin/env bash
# Installs the debug app plus a separate driver test app, then runs the cold-start
# alarm test: the alarm must start the killed app process and post the notification.
set +e

adb emu geo fix 30.5234 50.4501

adb install -r -t app/build/outputs/apk/debug/app-debug.apk
echo "app install exit=$?"
adb install -r -t release-test/build/outputs/apk/debug/release-test-debug.apk
echo "driver install exit=$?"
adb install -r -t release-test/build/outputs/apk/androidTest/debug/release-test-debug-androidTest.apk
echo "test install exit=$?"

# Prepare the debug app prefs while its process is not running: a fixed alert report
# (Kyiv) and a 90 s delay before the first check, so the test can kill the app first
# even on a slow emulator.
adb shell pm clear ua.freenav.app
adb shell "run-as ua.freenav.app mkdir -p /data/user/0/ua.freenav.app/shared_prefs"
PREFS_XML='<?xml version="1.0" encoding="utf-8" standalone="yes" ?>
<map>
    <boolean name="background_alerts_enabled" value="false" />
    <long name="background_alerts_test_delay_ms" value="90000" />
    <string name="background_alerts_test_report">## 3. CURRENT WARNING STATUS

**Kyiv (Київ)** — air raid alert in effect since 12:35. Alert level: yellow (drone level).</string>
</map>'
PREFS_B64=$(printf '%s' "$PREFS_XML" | base64 -w0)
adb shell "run-as ua.freenav.app sh -c 'echo $PREFS_B64 | base64 -d > /data/user/0/ua.freenav.app/shared_prefs/freenav.xml'"
echo "== prepared prefs =="
adb shell "run-as ua.freenav.app cat /data/user/0/ua.freenav.app/shared_prefs/freenav.xml"
echo "== prefs exit=$? =="

echo "== android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r')) =="

# Android 10 blocks mock location for the driver app, so feed the emulator GPS
# from here while the test runs. The test keeps only the GPS provider on API 29.
GEO_PID=""
if [ "${API_LEVEL:-}" = "29" ]; then
  ( while true; do adb emu geo fix 30.5234 50.4501 >/dev/null 2>&1; sleep 0.3; done ) &
  GEO_PID=$!
fi

adb logcat -c
timeout -k 15 900 adb shell am instrument -w \
  -e class ua.freenav.app.releasetest.BackgroundAlarmColdStartTest \
  ua.freenav.app.releasetest.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee instrument.txt
status=${PIPESTATUS[0]}
if [ -n "$GEO_PID" ]; then
  kill "$GEO_PID" 2>/dev/null
  wait "$GEO_PID" 2>/dev/null
fi
echo "instrument exit=$status"
if grep -q "FAILURES" instrument.txt || ! grep -Eq "OK \([0-9]+ tests?\)" instrument.txt; then
  status=1
else
  status=0
fi

# Screenshots saved by the test inside the emulator.
for f in $(adb shell ls /data/local/tmp/screen-*.png 2>/dev/null | tr -d '\r'); do
  adb pull "$f" . 2>/dev/null
done

adb shell am force-stop ua.freenav.app
adb logcat -d > logcat.txt

exit $status
