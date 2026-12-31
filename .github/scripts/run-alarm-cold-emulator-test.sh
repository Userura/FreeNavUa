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

adb logcat -c
timeout -k 15 900 adb shell am instrument -w \
  -e class ua.freenav.app.releasetest.BackgroundAlarmColdStartTest \
  ua.freenav.app.releasetest.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee instrument.txt
status=${PIPESTATUS[0]}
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
