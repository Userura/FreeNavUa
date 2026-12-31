#!/usr/bin/env bash
# Runs the instrumented test on the emulator and saves screenshots and logs.
# Keeps the test result as the exit code, but always collects the artifacts.
set +e

# Put the emulator GPS in Kyiv (longitude latitude).
adb emu geo fix 30.5234 50.4501

# Only the app module: ":release-test" has its own emulator workflow.
# With TEST_CLASS set (workflow_dispatch input), run only that test class.
if [ -n "${TEST_CLASS:-}" ]; then
  ./gradlew --no-daemon :app:connectedDebugAndroidTest "-PdataUrl=${DATA_URL}" "-Pabi=${ABI}" \
    "-Pandroid.testInstrumentationRunnerArguments.class=${TEST_CLASS}"
  status=$?
else
  # The smoke flow runs first, in its own instrumentation. The alert tests leave a
  # mock test location in the system, and the alert tests also need a fresh process.
  ./gradlew --no-daemon :app:connectedDebugAndroidTest "-PdataUrl=${DATA_URL}" "-Pabi=${ABI}" \
    "-Pandroid.testInstrumentationRunnerArguments.class=ua.freenav.app.EmulatorSmokeTest"
  status=$?
  ./gradlew --no-daemon :app:connectedDebugAndroidTest "-PdataUrl=${DATA_URL}" "-Pabi=${ABI}" \
    "-Pandroid.testInstrumentationRunnerArguments.class=ua.freenav.app.BackgroundAlertEmulatorTest"
  alert_status=$?
  if [ "$status" -eq 0 ]; then status=$alert_status; fi
fi

# Screenshots saved by the test inside the emulator.
for f in $(adb shell ls /data/local/tmp/screen-*.png 2>/dev/null | tr -d '\r'); do
  adb pull "$f" .
done

# Fallback screenshot of the app after the test.
adb shell am start -W -n ua.freenav.app/.MainActivity
sleep 25
adb exec-out screencap -p > screen-after-test.png
adb logcat -d > logcat.txt

exit $status
