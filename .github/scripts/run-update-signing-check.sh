#!/usr/bin/env bash
# Checks the app update path on the emulator with the real published APKs:
#   1. 0.23.28 / 0.23.29 (old, signed with the random CI debug key) -> 0.23.30 is refused.
#   2. One manual reinstall: remove the old app, install published 0.23.30.
#   3. The next update (0.23.31, same stable key) installs over 0.23.30 with no manual step.
set +e

fail=0

version_code() {
  adb shell dumpsys package ua.freenav.app | tr -d '\r' | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -1
}

expect_code() {
  actual=$(version_code)
  if [ "$actual" = "$1" ]; then
    echo "OK: installed versionCode is $1"
  else
    echo "FAIL: expected versionCode $1, got '$actual'"
    fail=1
  fi
}

app_starts() {
  png="$1"
  adb shell pm grant ua.freenav.app android.permission.ACCESS_FINE_LOCATION
  adb shell pm grant ua.freenav.app android.permission.ACCESS_COARSE_LOCATION
  adb shell am force-stop ua.freenav.app
  adb logcat -c
  adb shell am start -W -n ua.freenav.app/.MainActivity
  sleep 30
  adb exec-out screencap -p > "$png"
  pid=$(adb shell pidof ua.freenav.app | tr -d '\r')
  resumed=$(adb shell dumpsys activity activities | tr -d '\r' | grep -m1 "ResumedActivity")
  adb logcat -d > "${png%.png}.log"
  adb shell am force-stop ua.freenav.app
  echo "app pid: $pid"
  echo "resumed: $resumed"
  if [ -n "$pid" ] && echo "$resumed" | grep -q "ua.freenav.app"; then
    echo "OK: app started ($png)"
  else
    echo "FAIL: app did not start ($png)"
    fail=1
  fi
}

run_case() {
  old="$1"
  name="$2"
  oldcode="$3"
  echo "===== case $name -> 0.23.30 -> 0.23.31 ====="

  adb uninstall ua.freenav.app >/dev/null 2>&1
  adb install -t "$old"
  echo "install $name exit=$?"
  expect_code "$oldcode"

  echo "-- direct update $name -> 0.23.30 must be refused (different signing key)"
  out=$(adb install -r -t release-apk/FreeNavUa-0.23.30.apk 2>&1)
  rc=$?
  echo "$out"
  if [ $rc -eq 0 ]; then
    echo "FAIL: 0.23.30 installed over $name without manual reinstall"
    fail=1
  elif echo "$out" | grep -Eq "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match"; then
    echo "OK: 0.23.30 refused over $name (signature mismatch)"
  else
    echo "FAIL: unexpected install error over $name"
    fail=1
  fi
  expect_code "$oldcode"

  echo "-- one manual reinstall: remove $name, install published 0.23.30"
  adb uninstall ua.freenav.app
  echo "manual uninstall exit=$?"
  adb install -t release-apk/FreeNavUa-0.23.30.apk
  echo "manual install exit=$?"
  expect_code 66
  app_starts "screen-after-reinstall-$name.png"

  echo "-- next update 0.23.30 -> 0.23.31 must install with no manual step"
  adb install -r -t next-apk/FreeNavUa-0.23.31.apk
  rc=$?
  echo "next update install exit=$rc"
  if [ $rc -ne 0 ]; then
    echo "FAIL: 0.23.31 did not install over 0.23.30"
    fail=1
  fi
  expect_code 67
  app_starts "screen-after-next-update-$name.png"
}

run_case old-apk/FreeNavUa-0.23.28.apk 0.23.28 64
run_case old-apk/FreeNavUa-0.23.29.apk 0.23.29 65

echo "===== result: fail=$fail ====="
exit $fail
