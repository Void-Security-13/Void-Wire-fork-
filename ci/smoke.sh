#!/bin/sh
# Installs the APK on the emulator, opens it twice and fails on any crash.
# -g grants the permissions up front: an open permission dialog would otherwise
# come back after force-stop instead of the app, which looks like a crash.
adb install -g "$1" || exit 1
adb logcat -c
for round in 1 2; do
  adb shell am start -W -n com.voidwire.app/com.wireguard.android.activity.MainActivity
  sleep 25
  if adb logcat -d | grep -q 'FATAL EXCEPTION' || ! adb shell pidof com.voidwire.app >/dev/null; then
    echo "::error::The app crashed on start"
    adb logcat -d | grep -A40 'FATAL EXCEPTION' | head -80
    exit 1
  fi
  adb shell am force-stop com.voidwire.app
done
